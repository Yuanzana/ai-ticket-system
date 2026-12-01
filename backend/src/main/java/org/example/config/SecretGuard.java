package org.example.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 启动期密钥体检：仓库里能读到的密钥等于没有密钥。
 *
 * 背景：仓库里出现过的密钥等于已泄露。application.yml 现在只保留无默认值的占位符
 * （缺失即启动失败），开发值收敛到 application-dev.yml。本类做第二道保险：
 * 只要运行期拿到的是「仓库里公开过的那几个值」，就按环境区别处理——
 * - dev / local profile：只告警（本机演示必须能跑）；
 * - 其他任何 profile（含未设置）：抛异常拒绝启动，避免「忘了配 profile」就带着公开密钥上线。
 *
 * 注意：{@link #DEV_JWT_SECRETS} 等常量需与 application-dev.yml 保持同步，否则体检会漏判。
 */
@Component
public class SecretGuard {

    private static final Logger log = LoggerFactory.getLogger(SecretGuard.class);

    /** key = 配置项名（日志用），value = 仓库里的开发默认值 */
    private static final Set<String> DEV_JWT_SECRETS =
            Set.of("REDACTED-ROTATED-SECRET");
    private static final Set<String> DEV_INTERNAL_TOKENS =
            Set.of("REDACTED-ROTATED-SECRET");
    private static final Set<String> DEV_DB_PASSWORDS =
            Set.of("change-me");
    private static final Set<String> DEV_REDIS_PASSWORDS =
            Set.of("REDACTED-ROTATED-SECRET");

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
        if (DEV_JWT_SECRETS.contains(trim(jwtSecret))) {
            weak.add("sa-token.jwt-secret-key（JWT_SECRET）");
        }
        if (DEV_INTERNAL_TOKENS.contains(trim(internalToken))) {
            weak.add("app.internal-token（INTERNAL_TOKEN）");
        }
        if (DEV_DB_PASSWORDS.contains(trim(dbPassword))) {
            weak.add("spring.datasource.password（DB_PASSWORD）");
        }
        if (DEV_REDIS_PASSWORDS.contains(trim(redisPassword))) {
            weak.add("spring.data.redis.password（REDIS_PASSWORD）");
        }
        if (weak.isEmpty()) {
            return;
        }
        String message = "以下配置仍在使用仓库里的开发默认值：" + String.join("、", weak)
                + "。生产环境必须通过环境变量注入，否则持有仓库的人可以伪造管理员令牌。";
        if (!isDev()) {
            throw new IllegalStateException(message + "（当前 profile 非 dev，拒绝启动；"
                    + "本机开发请加 --spring.profiles.active=dev，生产请用环境变量注入）");
        }
        log.warn("{}（dev profile，仅告警；部署前请务必覆盖）", message);
    }

    private boolean isDev() {
        if (profiles == null || profiles.isBlank()) {
            return false;
        }
        return Arrays.stream(profiles.split(","))
                .map(p -> p.trim().toLowerCase(Locale.ROOT))
                .anyMatch(p -> "dev".equals(p) || "local".equals(p));
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
