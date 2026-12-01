package org.example.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 口令哈希与「历史明文兼容」的回归测试。
 * 覆盖升级路径的关键约束：老账号必须仍能登录，新数据必须不可逆且带随机盐。
 */
class PasswordHasherTest {

    @Test
    void hashShouldBeVerifiableAndSalted() {
        String first = PasswordHasher.hash("123456");
        String second = PasswordHasher.hash("123456");

        assertTrue(PasswordHasher.isHashed(first));
        assertNotEquals(first, second, "同一口令两次哈希应因随机盐而不同");
        assertTrue(PasswordHasher.matches("123456", first));
        assertFalse(PasswordHasher.matches("wrong-password", first));
    }

    @Test
    void shouldMatchLegacyPlaintext() {
        assertFalse(PasswordHasher.isHashed("123456"));
        assertTrue(PasswordHasher.matches("123456", "123456"), "历史明文口令必须仍可登录");
        assertFalse(PasswordHasher.matches("123456", "admin123"));
    }

    @Test
    void shouldRejectMalformedOrNullStoredValue() {
        assertFalse(PasswordHasher.matches("123456", "pbkdf2$broken"));
        assertFalse(PasswordHasher.matches("123456", "pbkdf2$120000$notbase64$notbase64"));
        assertFalse(PasswordHasher.matches(null, "123456"));
        assertFalse(PasswordHasher.matches("123456", null));
    }
}
