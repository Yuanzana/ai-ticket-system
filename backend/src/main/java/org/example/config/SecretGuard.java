package org.example.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 启动期密钥体检：仓库里能读到的密钥等于没有密钥。
 *
 * 背景：仓库里出现过的密钥等于已泄露。application.yml 现在只保留无默认值的占位符
 * （缺失即启动失败），开发值收敛到不入库的 config/application-dev-local.yml。本类做第二道保险：
 * 只要运行期拿到的是「仓库里公开过的那几个值」，就按环境区别处理——
 * - dev / local profile：只告警（本机演示必须能跑）；
 * - 其他任何 profile（含未设置）：抛异常拒绝启动，避免「忘了配 profile」就带着公开密钥上线。
 *
 * 注意：{@link #DEV_JWT_SECRETS} 等常量用于识别历史公开值，不要删除后再启用这些值。
 */
@Component
public class SecretGuard {

    private static final Logger log = LoggerFactory.getLogger(SecretGuard.class);

    /**
     * key = 配置项名（日志用），value = 仓库历史里出现过的开发默认值的 SHA-256 摘要
     *
     * 说明：这里只保存摘要而非明文，避免本文件本身成为密钥泄露源（仓库转为公开后尤其重要）。
     * 校验时对运行期实际值取 SHA-256 再比对，识别能力与存明文时完全一致。
     */
    private static final Set<String> DEV_JWT_SECRETS =
            Set.of("43b8eaaedfbb757c1e91a8f215040abc33b915cae053705275c64e4ed510a469");
    private static final Set<String> DEV_INTERNAL_TOKENS =
            Set.of("996084ef9874dbdbd698a5a0d6eccdf65c3d604cf59b65039b08ef6acf947a8c");
    private static final Set<String> DEV_DB_PASSWORDS =
            Set.of("6bbe0eff09ab4148f518ba61cab090f911349f10b9de98d28e20d457378127ea");
    private static final Set<String> DEV_REDIS_PASSWORDS =
            Set.of("3220ea0d04d0e5244f8de2081007cee85e2b2fa3b10a3ce8cab10634666e473a");

    /**
     * 弱口令字典：原先的体检只能拦「与仓库公开值完全相同」的情况，
     * 换成 123456 / root / password 这类同样弱的口令就能轻松绕过。
     */
    private static final Set<String> WEAK_SECRETS = Set.of(
            "123456", "12345678", "123456789", "password", "passw0rd", "admin", "admin123",
            "root", "root123", "mysql", "redis", "test", "test123", "qwerty", "abc123",
            "111111", "000000", "change-me", "changeme", "secret", "default");

    /** 签名类密钥（JWT_SECRET / INTERNAL_TOKEN）的最小长度：低于它视为弱 */
    private static final int MIN_SIGNING_SECRET_LEN = 32;

    /** 口令类密钥（DB / Redis）的最小长度 */
    private static final int MIN_PASSWORD_LEN = 8;

    @Value("${spring.profiles.active:}")
    private String profiles;

    @Value("${sa-token.jwt-secret-key:}")
    private String jwtSecret;

    @Value("${app.internal-token:}")
    private String internalToken;

    @Value("${spring.datasource.password:}")
    private String dbPassword;

    @Value("${spring.data.redis.password:}")
    private String redisPassword;

    @PostConstruct
    public void check() {
        List<String> weak = new ArrayList<>();
        if (DEV_JWT_SECRETS.contains(sha256(jwtSecret))) {
            weak.add("sa-token.jwt-secret-key（JWT_SECRET，与仓库公开值相同）");
        } else if (isWeakSigningSecret(jwtSecret)) {
            weak.add("sa-token.jwt-secret-key（JWT_SECRET，弱密钥）");
        }
        if (DEV_INTERNAL_TOKENS.contains(sha256(internalToken))) {
            weak.add("app.internal-token（INTERNAL_TOKEN，与仓库公开值相同）");
        } else if (isWeakSigningSecret(internalToken)) {
            weak.add("app.internal-token（INTERNAL_TOKEN，弱密钥）");
        }
        if (DEV_DB_PASSWORDS.contains(sha256(dbPassword))) {
            weak.add("spring.datasource.password（DB_PASSWORD，与仓库公开值相同）");
        } else if (isWeakPassword(dbPassword)) {
            weak.add("spring.datasource.password（DB_PASSWORD，弱口令）");
        }
        if (DEV_REDIS_PASSWORDS.contains(sha256(redisPassword))) {
            weak.add("spring.data.redis.password（REDIS_PASSWORD，与仓库公开值相同）");
        } else if (isWeakPassword(redisPassword)) {
            weak.add("spring.data.redis.password（REDIS_PASSWORD，弱口令）");
        }
        if (weak.isEmpty()) {
            return;
        }
        String message = "以下配置使用了弱密钥或仓库里的开发默认值：" + String.join("、", weak)
                + "。生产环境必须通过环境变量注入足够强的随机值，否则持有仓库的人可以伪造管理员令牌。";
        if (!isDev()) {
            throw new IllegalStateException(message + "（当前 profile 非 dev，拒绝启动；"
                    + "本机开发请加 --spring.profiles.active=dev 并在 config/application-dev-local.yml 填值，"
                    + "生产请用环境变量注入）");
        }
        log.warn("{}（dev profile，仅告警；部署前请务必覆盖）", message);
    }

    /** 签名类密钥：过短或命中弱字典即视为弱。 */
    private static boolean isWeakSigningSecret(String value) {
        String v = trim(value);
        if (v.isEmpty()) {
            return true;
        }
        String lower = v.toLowerCase(Locale.ROOT);
        return v.length() < MIN_SIGNING_SECRET_LEN || WEAK_SECRETS.contains(lower) || lower.startsWith("change-me");
    }

    /** 口令类密钥：过短或命中弱字典即视为弱。 */
    private static boolean isWeakPassword(String value) {
        String v = trim(value);
        if (v.isEmpty()) {
            return true;
        }
        String lower = v.toLowerCase(Locale.ROOT);
        return v.length() < MIN_PASSWORD_LEN || WEAK_SECRETS.contains(lower) || lower.startsWith("change-me");
    }

    private boolean isDev() {
        if (profiles == null || profiles.isBlank()) {
            return false;
        }
        return Arrays.stream(profiles.split(","))
                .map(p -> p.trim().toLowerCase(Locale.ROOT))
                .anyMatch(p -> "dev".equals(p) || "local".equals(p));
    }

    /** 运行期密钥值取 SHA-256 十六进制摘要，用于与上面保存的摘要比对；空值返回空串。 */
    private static String sha256(String value) {
        String v = trim(value);
        if (v.isEmpty()) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，走到这里说明运行环境异常
            throw new IllegalStateException("SHA-256 不可用，无法完成密钥体检", e);
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
