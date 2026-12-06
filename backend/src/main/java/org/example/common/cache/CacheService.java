package org.example.common.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis 访问门面。
 *
 * 设计要点：
 * 1. 统一使用 StringRedisTemplate + JSON 序列化（禁止 JDK 序列化，跨语言可读）；
 * 2. 所有操作捕获异常并返回降级值 —— Redis 是加速器而不是单点，
 *    缓存/限流/锁任一失效都不能阻断业务主流程；
 * 3. 通过 app.redis.enabled 可一键关闭，便于灰度与回滚。
 *
 * Key 规范：ticket:{domain}:{entity}:{id}
 */
@Component
public class CacheService {

    private static final Logger log = LoggerFactory.getLogger(CacheService.class);

    /** 空值占位，用于防缓存穿透 */
    public static final String NULL_VALUE = "__NULL__";

    /** Stream 投递计数：每 100 次做一次近似裁剪 */
    private final AtomicLong streamAddCounter = new AtomicLong();

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    @Value("${app.redis.enabled:true}")
    private boolean enabled;

    public CacheService(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String get(String key) {
        if (!enabled || key == null) {
            return null;
        }
        try {
            return redis.opsForValue().get(key);
        } catch (Exception e) {
            log.debug("Redis 读取失败 key={}：{}", key, e.getMessage());
            return null;
        }
    }

    public <T> T get(String key, Class<T> type) {
        String raw = get(key);
        if (raw == null || raw.isBlank() || NULL_VALUE.equals(raw)) {
            return null;
        }
        try {
            return objectMapper.readValue(raw, type);
        } catch (Exception e) {
            log.debug("缓存反序列化失败 key={}：{}", key, e.getMessage());
            return null;
        }
    }

    public void set(String key, String value, Duration ttl) {
        if (!enabled || key == null) {
            return;
        }
        try {
            redis.opsForValue().set(key, value, ttl);
        } catch (Exception e) {
            log.debug("Redis 写入失败 key={}：{}", key, e.getMessage());
        }
    }

    public void set(String key, Object value, Duration ttl) {
        try {
            set(key, objectMapper.writeValueAsString(value), ttl);
        } catch (Exception e) {
            log.debug("缓存序列化失败 key={}：{}", key, e.getMessage());
        }
    }

    /** 写入空值占位，短 TTL，防止同一不存在的主键反复穿透到数据库 */
    public void setNull(String key, Duration ttl) {
        set(key, NULL_VALUE, ttl);
    }

    public void delete(String key) {
        if (key == null) {
            return;
        }
        // 进程内占位表同步清理：否则降级期间释放的幂等锁会残留到 TTL 结束，阻塞合法重试
        localOccupied.remove(key);
        if (!enabled) {
            return;
        }
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.debug("Redis 删除失败 key={}：{}", key, e.getMessage());
        }
    }

    public boolean exists(String key) {
        if (!enabled || key == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redis.hasKey(key));
        } catch (Exception e) {
            return false;
        }
    }

    /** 自增并保证首次写入时设置 TTL。失败返回 -1（调用方需按降级处理）。 */
    public long increment(String key, Duration ttl) {
        if (!enabled || key == null) {
            return -1L;
        }
        try {
            Long value = redis.opsForValue().increment(key);
            if (value != null && value == 1L && ttl != null) {
                redis.expire(key, ttl);
            }
            return value == null ? -1L : value;
        } catch (Exception e) {
            log.debug("Redis 自增失败 key={}：{}", key, e.getMessage());
            return -1L;
        }
    }

    /** SET NX。Redis 不可用时退回进程内实现：同 JVM 内仍然互斥，跨实例失效。 */
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        if (!enabled || key == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, value, ttl));
        } catch (Exception e) {
            log.debug("Redis SETNX 失败 key={}，降级为进程内实现：{}", key, e.getMessage());
            return localSetIfAbsent(key, ttl);
        }
    }

    // ---------- setIfAbsent 的进程内降级 ----------
    // 旧实现 Redis 异常时直接返回 true（视为获取成功），幂等提交锁与防重复占位形同虚设：
    // 同一次双击在 Redis 故障期间会创建两张工单。这里用进程内表兜底，单实例部署下语义完整。

    private static final int LOCAL_MAX_KEYS = 20_000;

    /** 进程内占位表：key -> 过期时间戳（毫秒） */
    private final Map<String, Long> localOccupied = new ConcurrentHashMap<>();

    private boolean localSetIfAbsent(String key, Duration ttl) {
        long now = System.currentTimeMillis();
        long expiresAt = now + Math.max(1L, ttl == null ? 600_000L : ttl.toMillis());
        if (localOccupied.size() >= LOCAL_MAX_KEYS) {
            localOccupied.entrySet().removeIf(en -> en.getValue() <= now);
            if (localOccupied.size() >= LOCAL_MAX_KEYS) {
                localOccupied.clear();
            }
        }
        // compute 保证原子：仅当不存在或已过期时才占位
        boolean[] acquired = {false};
        localOccupied.compute(key, (k, cur) -> {
            if (cur == null || cur <= now) {
                acquired[0] = true;
                return expiresAt;
            }
            return cur;
        });
        return acquired[0];
    }

    /** 剩余 TTL（秒）。不存在返回 -2，无 TTL 返回 -1，异常返回 -3。 */
    public long ttlSeconds(String key) {
        if (!enabled || key == null) {
            return -3L;
        }
        try {
            Long ttl = redis.getExpire(key);
            return ttl == null ? -3L : ttl;
        } catch (Exception e) {
            return -3L;
        }
    }

    /**
     * 向 Redis Stream 追加消息（AI 分析任务队列）。
     * 失败返回 null，由调用方决定回退到同步链路。
     * 近似裁剪保留最近 1 万条：每 100 次投递裁剪一次，而不是每次投递多一次 RTT。
     */
    public String streamAdd(String stream, Map<String, String> fields) {
        if (!enabled) {
            return null;
        }
        try {
            RecordId id = redis.opsForStream().add(StreamRecords.newRecord().in(stream).ofMap(fields));
            if (streamAddCounter.incrementAndGet() % 100L == 0L) {
                try {
                    redis.opsForStream().trim(stream, 10_000, true);
                } catch (Exception ignore) {
                    // 裁剪失败不影响投递
                }
            }
            return id == null ? null : id.getValue();
        } catch (Exception e) {
            log.warn("写入 Redis Stream 失败 stream={}", stream, e);
            return null;
        }
    }
}
