package org.example.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 基于 Redis 的轻量分布式锁（SET NX PX + Lua 校验持有者释放）。
 *
 * 适用场景：知识库 DB/Milvus 双写、定时任务单实例、幂等提交。
 * 约束：锁内禁止调用 LLM 或长耗时 HTTP；等待时间应远小于锁 TTL。
 *
 * Redis 不可用时返回降级令牌并视为加锁成功 —— 当前部署是单实例，
 * 不能因为中间件故障而让业务停摆；多实例部署时 Redis 必须可用。
 */
@Component
public class RedisLockService {

    private static final Logger log = LoggerFactory.getLogger(RedisLockService.class);

    /** 降级令牌：未真正加锁（单实例场景安全） */
    public static final String DEGRADED_TOKEN = "__no_redis__";

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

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
            log.warn("Redis 加锁失败 key={}，按单实例降级放行：{}", key, e.getMessage());
            return DEGRADED_TOKEN;
        }
    }

    public void unlock(String key, String token) {
        if (token == null || DEGRADED_TOKEN.equals(token)) {
            return;
        }
        try {
            redis.execute(UNLOCK_SCRIPT, List.of(key), token);
        } catch (Exception e) {
            log.debug("Redis 解锁失败 key={}，等待 TTL 自动释放：{}", key, e.getMessage());
        }
    }
}
