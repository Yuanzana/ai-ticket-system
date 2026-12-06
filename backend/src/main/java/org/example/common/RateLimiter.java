package org.example.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 滑动窗口限流器（Lua 原子实现）+ 进程内降级兜底。
 *
 * 场景：登录防爆破、工单提交防刷、AI 对话配额（保护最贵的 LLM 资源）。
 *
 * 为什么用滑动窗口而不是固定窗口：固定窗口在窗口交界处允许「窗口末尾 N 次 + 窗口开头 N 次」，
 * 即数秒内放行 2N 次，对登录防爆破与 LLM 成本闸门来说等于闸门半开。滑动窗口保证任意
 * 连续 window 时长内都不超过 limit。
 *
 * 为什么必须有进程内兜底：限流是安全与成本控制，不是「加速器」。
 * 旧实现 Redis 异常时一律放行（fail-open），Redis 一挂登录防爆破与 LLM 配额同时消失。
 * 现在 Redis 不可用时退回进程内计数 —— 单实例部署下保护完整；多实例时各实例独立计数，
 * 保护强度按实例数下降，但仍远好于完全放行。降级会打 WARN 便于告警。
 *
 * 三个方法：
 * - {@link #allow}：计数 + 判定（提交 / 对话 / 重试 / 登录 IP 维度）
 * - {@link #overLimit}：只判定不计数（登录「用户维度」预检，避免成功登录也消耗配额）
 * - {@link #hit}：只计数（登录失败后记账）
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    /** 进程内兜底表上限：超出时整体清空（有界优先于精确，参考 TokenStore.localRevoked） */
    private static final int LOCAL_MAX_KEYS = 20_000;

    /** 计数 + 判定：窗口内已达上限返回 0，否则记一次并返回 1 */
    private static final DefaultRedisScript<Long> ALLOW_SCRIPT = new DefaultRedisScript<>(
            "local now = tonumber(ARGV[1]) "
                    + "local window = tonumber(ARGV[2]) "
                    + "local limit = tonumber(ARGV[3]) "
                    + "redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window) "
                    + "if redis.call('ZCARD', KEYS[1]) >= limit then return 0 end "
                    + "local seq = redis.call('INCR', KEYS[2]) "
                    + "redis.call('PEXPIRE', KEYS[2], window) "
                    + "redis.call('ZADD', KEYS[1], now, tostring(now) .. ':' .. tostring(seq)) "
                    + "redis.call('PEXPIRE', KEYS[1], window) "
                    + "return 1",
            Long.class);

    /** 只判定：窗口内已达上限返回 1，否则返回 0（不写入） */
    private static final DefaultRedisScript<Long> PEEK_SCRIPT = new DefaultRedisScript<>(
            "local now = tonumber(ARGV[1]) "
                    + "local window = tonumber(ARGV[2]) "
                    + "local limit = tonumber(ARGV[3]) "
                    + "redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window) "
                    + "if redis.call('ZCARD', KEYS[1]) >= limit then return 1 end "
                    + "return 0",
            Long.class);

    /** 只计数：记一次并返回 1 */
    private static final DefaultRedisScript<Long> HIT_SCRIPT = new DefaultRedisScript<>(
            "local now = tonumber(ARGV[1]) "
                    + "local window = tonumber(ARGV[2]) "
                    + "redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window) "
                    + "local seq = redis.call('INCR', KEYS[2]) "
                    + "redis.call('PEXPIRE', KEYS[2], window) "
                    + "redis.call('ZADD', KEYS[1], now, tostring(now) .. ':' .. tostring(seq)) "
                    + "redis.call('PEXPIRE', KEYS[1], window) "
                    + "return 1",
            Long.class);

    private final StringRedisTemplate redis;

    /** 进程内兜底：key -> 带窗口长度的命中时间戳队列（毫秒） */
    private final Map<String, LocalWindow> localWindows = new ConcurrentHashMap<>();

    /** 降级告警节流：避免 Redis 故障期间每请求刷一条 WARN */
    private volatile long lastDegradeWarnAt = 0L;

    @Value("${app.redis.enabled:true}")
    private boolean enabled;

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 计数 + 判定：本次请求是否放行。
     *
     * @param key    限流维度键，如 ticket:rl:submit:1
     * @param limit  窗口内允许的最大次数
     * @param window 窗口长度
     * @return true 允许本次请求
     */
    public boolean allow(String key, int limit, Duration window) {
        if (!enabled) {
            return true;
        }
        long now = System.currentTimeMillis();
        long windowMillis = Math.max(1L, window.toMillis());
        try {
            Long ok = redis.execute(ALLOW_SCRIPT, List.of(key, key + ":seq"),
                    String.valueOf(now), String.valueOf(windowMillis), String.valueOf(limit));
            return ok == null || ok == 1L;
        } catch (Exception e) {
            degradeWarn("allow", key, e);
            return localAllow(key, limit, windowMillis, now);
        }
    }

    /**
     * 只判定不计数：窗口内是否已达上限。用于「成功时不该消耗配额」的场景（如登录的用户维度）。
     */
    public boolean overLimit(String key, int limit, Duration window) {
        if (!enabled) {
            return false;
        }
        long now = System.currentTimeMillis();
        long windowMillis = Math.max(1L, window.toMillis());
        try {
            Long over = redis.execute(PEEK_SCRIPT, List.of(key),
                    String.valueOf(now), String.valueOf(windowMillis), String.valueOf(limit));
            return over != null && over == 1L;
        } catch (Exception e) {
            degradeWarn("overLimit", key, e);
            return localCount(key, windowMillis, now) >= limit;
        }
    }

    /** 只计数：记一次命中。用于「失败后才记账」的场景（如登录密码错误）。 */
    public void hit(String key, Duration window) {
        if (!enabled) {
            return;
        }
        long now = System.currentTimeMillis();
        long windowMillis = Math.max(1L, window.toMillis());
        try {
            redis.execute(HIT_SCRIPT, List.of(key, key + ":seq"),
                    String.valueOf(now), String.valueOf(windowMillis));
        } catch (Exception e) {
            degradeWarn("hit", key, e);
            localRecord(key, windowMillis, now);
        }
    }

    // ---------- 进程内兜底 ----------

    private boolean localAllow(String key, int limit, long windowMillis, long now) {
        LocalWindow window = localWindow(key, windowMillis, now);
        if (window == null) {
            // 容量满时不能清空活跃窗口，否则所有限流同时失效；新键按拒绝处理。
            return false;
        }
        Deque<Long> q = window.hits();
        synchronized (q) {
            prune(q, window.windowMillis(), now);
            if (q.size() >= limit) {
                return false;
            }
            q.addLast(now);
            return true;
        }
    }

    private long localCount(String key, long windowMillis, long now) {
        LocalWindow window = localWindows.get(key);
        if (window == null) {
            // 已存在的键照常清理；容量仍满时拒绝未知键，避免攻击者通过新键绕过计数。
            cleanupExpired(now);
            return localWindows.size() >= LOCAL_MAX_KEYS ? Long.MAX_VALUE : 0L;
        }
        Deque<Long> q = window.hits();
        synchronized (q) {
            prune(q, window.windowMillis(), now);
            return q.size();
        }
    }

    private void localRecord(String key, long windowMillis, long now) {
        LocalWindow window = localWindow(key, windowMillis, now);
        if (window == null) {
            return;
        }
        Deque<Long> q = window.hits();
        synchronized (q) {
            prune(q, window.windowMillis(), now);
            q.addLast(now);
        }
    }

    private LocalWindow localWindow(String key, long windowMillis, long now) {
        LocalWindow existing = localWindows.get(key);
        if (existing != null) {
            return existing;
        }
        cleanupExpired(now);
        if (localWindows.size() >= LOCAL_MAX_KEYS) {
            return null;
        }
        return localWindows.computeIfAbsent(key,
                k -> new LocalWindow(new ArrayDeque<>(), windowMillis));
    }

    /** 只清理各自窗口内已过期的键，绝不清空仍有效的计数。 */
    private void cleanupExpired(long now) {
        if (localWindows.size() < LOCAL_MAX_KEYS) {
            return;
        }
        localWindows.entrySet().removeIf(entry -> {
            LocalWindow window = entry.getValue();
            Deque<Long> q = window.hits();
            synchronized (q) {
                prune(q, window.windowMillis(), now);
                return q.isEmpty();
            }
        });
    }

    private static void prune(Deque<Long> q, long windowMillis, long now) {
        long floor = now - windowMillis;
        while (!q.isEmpty() && q.peekFirst() <= floor) {
            q.pollFirst();
        }
    }

    private record LocalWindow(Deque<Long> hits, long windowMillis) {
    }

    private void degradeWarn(String op, String key, Exception e) {
        long now = System.currentTimeMillis();
        if (now - lastDegradeWarnAt < 30_000L) {
            return;
        }
        lastDegradeWarnAt = now;
        log.warn("限流 Redis 不可用，{} 降级为进程内计数（多实例部署下保护强度按实例数下降）：key={} error={}",
                op, key, e.toString());
    }
}
