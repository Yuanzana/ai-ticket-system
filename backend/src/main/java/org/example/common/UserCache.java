package org.example.common;

import org.example.common.cache.CacheService;
import org.example.entity.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 用户实体的两级缓存：进程内 L1（60s）+ Redis L2（300s）。
 *
 * 目的：Sa-Token 的 {@code @SaCheckRole} 每次鉴权都会回调 StpInterface 查一次 user 表，
 * {@code /user/me} 也会再查一次；热点接口因此产生大量重复主键查询。
 *
 * 降级：Redis 不可用时自动退化为纯本地缓存；用户资料/角色变更后调用 evict 同时清理两级。
 */
@Component
public class UserCache {

    private static final long LOCAL_TTL_MS = 60_000L;
    private static final Duration REDIS_TTL = Duration.ofMinutes(5);
    private static final int MAX_ENTRIES = 2_000;
    private static final String KEY_PREFIX = "ticket:user:";

    private final Map<Long, Entry> local = new ConcurrentHashMap<>();

    @Autowired
    private CacheService cacheService;

    /** 读取用户：L1 → L2 → 回源数据库；loader 返回 null 时不缓存，防穿透。 */
    public User get(Long userId, Function<Long, User> loader) {
        if (userId == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        Entry entry = local.get(userId);
        if (entry != null && entry.expireAt() > now) {
            return entry.user();
        }

        User cached = cacheService.get(KEY_PREFIX + userId, User.class);
        if (cached != null) {
            putLocal(userId, cached, now);
            return cached;
        }

        User user = loader.apply(userId);
        if (user != null) {
            cacheService.set(KEY_PREFIX + userId, user, REDIS_TTL);
            putLocal(userId, user, now);
        } else {
            local.remove(userId);
        }
        return user;
    }

    /** 用户资料/角色变更后调用，同时清理两级缓存。 */
    public void evict(Long userId) {
        if (userId == null) {
            return;
        }
        local.remove(userId);
        cacheService.delete(KEY_PREFIX + userId);
    }

    public void clear() {
        local.clear();
    }

    private void putLocal(Long userId, User user, long now) {
        if (local.size() >= MAX_ENTRIES) {
            local.entrySet().removeIf(e -> e.getValue().expireAt() <= now);
            if (local.size() >= MAX_ENTRIES) {
                local.clear();
            }
        }
        local.put(userId, new Entry(user, now + LOCAL_TTL_MS));
    }

    private record Entry(User user, long expireAt) {
    }
}
