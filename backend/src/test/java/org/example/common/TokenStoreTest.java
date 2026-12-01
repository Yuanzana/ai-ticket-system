package org.example.common;

import org.example.common.cache.CacheService;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 令牌吊销的降级行为：黑名单是安全控制，不能像业务缓存一样「Redis 挂了就放过」。
 * 这里用 mock 的 CacheService 模拟 Redis 不可用（exists 恒为 false）。
 */
class TokenStoreTest {

    @Test
    void logoutStillBlocksTokenWhenRedisIsDown() {
        CacheService cache = mock(CacheService.class);
        // CacheService 在 Redis 异常时内部吞掉异常并返回 false，等价于「查不到黑名单」
        when(cache.exists(anyString())).thenReturn(false);
        TokenStore store = new TokenStore(cache);

        assertThat(store.isBlacklisted("hash-1")).isFalse();
        store.logout(1L, "hash-1", Duration.ofHours(1));
        assertThat(store.isBlacklisted("hash-1")).isTrue();
    }

    @Test
    void localRevocationExpiresWithTokenTtl() throws Exception {
        TokenStore store = new TokenStore(mock(CacheService.class));

        store.logout(null, "hash-2", Duration.ofMillis(10));
        assertThat(store.isBlacklisted("hash-2")).isTrue();

        Thread.sleep(80);
        assertThat(store.isLocallyRevoked("hash-2")).isFalse();
    }

    @Test
    void hashIsStableAndNotReversible() {
        String a = TokenStore.hash("token-value");
        String b = TokenStore.hash("token-value");
        assertThat(a).isEqualTo(b).hasSize(64);
        assertThat(a).isNotEqualTo(TokenStore.hash("token-value2"));
        assertThat(a).doesNotContain("token-value");
    }
}
