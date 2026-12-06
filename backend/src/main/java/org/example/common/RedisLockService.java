package org.example.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Redis 的轻量分布式锁（SET NX PX + Lua 校验持有者释放）。
 *
 * 适用场景：知识库 DB/Milvus 双写、定时任务单实例、幂等提交。
 * 约束：锁内禁止调用 LLM 或长耗时 HTTP；等待时间应远小于锁 TTL。
 *
 * 降级策略（Redis 异常时）：
 * - 旧实现直接返回「降级令牌」视为加锁成功，等于完全没有互斥 —— 同一进程内的并发
 *   （定时任务重入、双击提交）也保护不住。
 * - 现在退回进程内锁：同一 JVM 内仍然互斥，跨实例互斥失效（当前部署是单实例，语义完整）。
 *   降级会打 WARN，运维应把它当作「Redis 故障」告警处理，而不是静默放行。
 * - 多实例部署时 Redis 必须可用：此时降级锁只能保护单实例内的并发。
 *
 * 令牌约定：
 * - 普通令牌：UUID（Redis 锁）
 * - {@code __local__:} 前缀：进程内降级锁，unlock 时释放本地条目
 * - {@link #DEGRADED_TOKEN}：Redis 被显式关闭（app.redis.enabled=false），无锁可释放
 */
@Component
public class RedisLockService {

    private static final Logger log = LoggerFactory.getLogger(RedisLockService.class);

    /** Redis 被显式关闭时的降级令牌：未真正加锁，也不持有本地锁 */
    public static final String DEGRADED_TOKEN = "__no_redis__";

    /** 进程内降级锁的令牌前缀 */
    private static final String LOCAL_PREFIX = "__local__:";

    /** 进程内锁表上限：超出时清理过期项，仍超出则整体清空 */
    private static final int LOCAL_MAX_KEYS = 5_000;

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    /** 进程内降级锁：key -> (令牌, 过期时间戳毫秒) */
    private final Map<String, LocalLock> localLocks = new ConcurrentHashMap<>();

    private volatile long lastDegradeWarnAt = 0L;

    @Value("${app.redis.enabled:true}")
    private boolean enabled;

    public RedisLockService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 尝试加锁；返回 null 表示锁被他人持有，否则返回持有者令牌。 */
    public String tryLock(String key, Duration ttl) {
        if (!enabled) {
            return DEGRADED_TOKEN;
        }
        String token = UUID.randomUUID().toString();
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(key, token, ttl);
            if (Boolean.TRUE.equals(ok)) {
                return token;
            }
            return null;
        } catch (Exception e) {
            degradeWarn(key, e);
            return localTryLock(key, token, ttl);
        }
    }

    public void unlock(String key, String token) {
        if (token == null || DEGRADED_TOKEN.equals(token)) {
            return;
        }
        if (token.startsWith(LOCAL_PREFIX)) {
            localUnlock(key, token);
            return;
        }
        try {
            redis.execute(UNLOCK_SCRIPT, List.of(key), token);
        } catch (Exception e) {
            log.debug("Redis 解锁失败 key={}，等待 TTL 自动释放：{}", key, e.getMessage());
        }
    }

    // ---------- 进程内降级锁 ----------

    private String localTryLock(String key, String token, Duration ttl) {
        long now = System.currentTimeMillis();
        long expiresAt = now + Math.max(1L, ttl == null ? 30_000L : ttl.toMillis());
        if (localLocks.size() >= LOCAL_MAX_KEYS) {
            localLocks.entrySet().removeIf(en -> en.getValue().expiresAt <= now);
            if (localLocks.size() >= LOCAL_MAX_KEYS) {
                localLocks.clear();
            }
        }
        String localToken = LOCAL_PREFIX + token;
        // compute 保证原子：仅当不存在或已过期时才写入，同 JVM 内互斥
        LocalLock candidate = new LocalLock(localToken, expiresAt);
        LocalLock winner = localLocks.compute(key, (k, cur) ->
                (cur == null || cur.expiresAt <= now) ? candidate : cur);
        return winner == candidate ? localToken : null;
    }

    private void localUnlock(String key, String token) {
        localLocks.computeIfPresent(key, (k, cur) -> cur.token.equals(token) ? null : cur);
    }

    private void degradeWarn(String key, Exception e) {
        long now = System.currentTimeMillis();
        if (now - lastDegradeWarnAt < 30_000L) {
            return;
        }
        lastDegradeWarnAt = now;
        log.warn("Redis 加锁失败 key={}，降级为进程内锁（跨实例互斥失效，请尽快恢复 Redis）：{}",
                key, e.toString());
    }

    private record LocalLock(String token, long expiresAt) {
    }
}
