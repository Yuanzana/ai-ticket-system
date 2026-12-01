package org.example.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 固定窗口限流器（Lua 原子实现）。
 *
 * 场景：登录防爆破、工单提交防刷、AI 对话配额（保护最贵的 LLM 资源）。
 * 降级：Redis 异常时一律放行（fail-open），避免限流组件本身成为故障源。
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('incr', KEYS[1]) "
                    + "if c == 1 then redis.call('pexpire', KEYS[1], ARGV[1]) end "
                    + "return c",
            Long.class);

    private final StringRedisTemplate redis;

    @Value("${app.redis.enabled:true}")
    private boolean enabled;

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * @param key    限流维度键，如 ticket:rl:submit:1
     * @param limit  窗口内允许的最大次数
     * @param window 窗口长度
     * @return true 允许本次请求
     */
    public boolean allow(String key, int limit, Duration window) {
        if (!enabled) {
            return true;
        }
        try {
            Long count = redis.execute(SCRIPT, List.of(key), String.valueOf(window.toMillis()));
            return count == null || count <= limit;
        } catch (Exception e) {
            log.debug("限流检查失败 key={}，放行：{}", key, e.getMessage());
            return true;
        }
    }
}
