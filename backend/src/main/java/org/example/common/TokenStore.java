package org.example.common;

import org.example.common.cache.CacheService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 令牌状态存储（JWT 黑名单 + 单端登录）。
 *
 * 为什么保留 JWT 无状态模式：水平扩展不需要共享会话；
 * 这里只把「需要主动失效」的最小状态放进 Redis：
 * - ticket:auth:black:{sha256(token)}  → 登出/改密/封禁后的令牌
 * - ticket:auth:user:{userId}          → 当前有效令牌（单端登录开启时使用）
 *
 * 令牌有效期与 sa-token.timeout 一致；黑名单条目最多存活一个令牌周期。
 *
 * 进程内吊销表（localRevoked）：黑名单是安全控制，不能像业务缓存那样「Redis 挂了就放过」。
 * 登出时同时记一份内存表，Redis 不可用时本进程仍能立刻拦住刚登出的令牌（当前部署为单实例，
 * 语义完整）；多实例部署且 Redis 故障期间，跨实例吊销会退化为「各实例只管自己登出的」，
 * 此时应改为 fail-closed（见 TokenStatusInterceptor 的注释）。
 */
@Component
public class TokenStore {

    private static final String BLACK_PREFIX = "ticket:auth:black:";
    private static final String USER_PREFIX = "ticket:auth:user:";

    /** 进程内吊销表上限：超出时先清过期项，仍超出则整体清空（有界优先于精确） */
    private static final int LOCAL_MAX_ENTRIES = 10_000;

    private final Map<String, Long> localRevoked = new ConcurrentHashMap<>();

    private final CacheService cache;

    @Value("${app.auth.single-login:false}")
    private boolean singleLogin;

    public TokenStore(CacheService cache) {
        this.cache = cache;
    }

    public boolean isSingleLoginEnabled() {
        return singleLogin;
    }

    /** 登录成功后登记当前令牌（单端登录时用于比对）。 */
    public void registerLogin(Long userId, String tokenHash, Duration ttl) {
        if (userId == null || tokenHash == null) {
            return;
        }
        cache.set(USER_PREFIX + userId, tokenHash, ttl);
    }

    /** 登出：删除当前令牌登记，并把令牌加入黑名单直到自然过期。 */
    public void logout(Long userId, String tokenHash, Duration ttl) {
        if (userId != null) {
            cache.delete(USER_PREFIX + userId);
        }
        if (tokenHash != null) {
            cache.set(BLACK_PREFIX + tokenHash, "1", ttl);
            // 同步记一份内存表：Redis 不可用时本进程仍能立刻拦住这个令牌
            rememberLocal(tokenHash, ttl);
        }
    }

    public boolean isBlacklisted(String tokenHash) {
        if (tokenHash == null) {
            return false;
        }
        // 先看内存表：Redis 故障时也能拦住本进程刚登出的令牌
        if (isLocallyRevoked(tokenHash)) {
            return true;
        }
        return cache.exists(BLACK_PREFIX + tokenHash);
    }

    /** 令牌是否在进程内吊销表里（且未过期）。 */
    public boolean isLocallyRevoked(String tokenHash) {
        if (tokenHash == null) {
            return false;
        }
        Long until = localRevoked.get(tokenHash);
        if (until == null) {
            return false;
        }
        if (until <= System.currentTimeMillis()) {
            localRevoked.remove(tokenHash);
            return false;
        }
        return true;
    }

    private void rememberLocal(String tokenHash, Duration ttl) {
        long now = System.currentTimeMillis();
        if (localRevoked.size() >= LOCAL_MAX_ENTRIES) {
            localRevoked.entrySet().removeIf(e -> e.getValue() <= now);
            if (localRevoked.size() >= LOCAL_MAX_ENTRIES) {
                localRevoked.clear();
            }
        }
        long ttlMillis = ttl == null ? Duration.ofHours(1).toMillis() : ttl.toMillis();
        localRevoked.put(tokenHash, now + Math.max(ttlMillis, 0L));
    }

    /**
     * 单端登录校验：没有登记记录时放行（Redis 未启用/记录过期/降级），
     * 有记录则必须与当前令牌一致。
     */
    public boolean isCurrentSession(Long userId, String tokenHash) {
        if (userId == null || tokenHash == null) {
            return false;
        }
        String current = cache.get(USER_PREFIX + userId);
        return current == null || current.equals(tokenHash);
    }

    /** SHA-256 十六进制摘要，作为令牌在 Redis 中的不可逆标识。 */
    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("令牌摘要计算失败", e);
        }
    }
}
