package org.example.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.LoginRequest;
import org.example.dto.PasswordChangeRequest;
import org.example.mapper.UserMapper;
import org.example.service.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 审计参数摘要的敏感字段脱敏。
 *
 * 背景（安全事件）：登录接口标注了 @AuditLog，AuditAspect 此前对方法参数原样 JSON 序列化，
 * LoginRequest 的 password 因此被写进 audit_log.detail —— 每次登录尝试（含失败）的明文口令
 * 都落库，并能在「审计日志」页直接读到。类注释里「不存密码等敏感字段」的约定从未实现。
 *
 * 这里锁住脱敏行为：一旦回退成「不脱敏」，就是明文口令重新落库，必须让单测失败。
 */
class AuditAspectTest {

    private AuditAspect aspect;

    @BeforeEach
    void setUp() {
        aspect = new AuditAspect();
        ReflectionTestUtils.setField(aspect, "auditService", org.mockito.Mockito.mock(AuditService.class));
        ReflectionTestUtils.setField(aspect, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(aspect, "userCache", org.mockito.Mockito.mock(UserCache.class));
        ReflectionTestUtils.setField(aspect, "userMapper", org.mockito.Mockito.mock(UserMapper.class));
        ReflectionTestUtils.setField(aspect, "clientIpResolver", org.mockito.Mockito.mock(ClientIpResolver.class));
    }

    /** 核心回归：登录请求的明文口令绝不能出现在审计摘要里。 */
    @Test
    void loginPasswordNeverReachesAuditDetail() {
        LoginRequest req = new LoginRequest("employee", "sup3r-s3cret-pass");

        String detail = aspect.summarize(new Object[]{req});

        assertThat(detail)
                .as("审计摘要里绝不能出现明文口令")
                .doesNotContain("sup3r-s3cret-pass");
        assertThat(detail).contains("\"password\":\"" + AuditAspect.MASK + "\"");
        // 用户名等非敏感字段仍要保留，否则审计失去排查价值
        assertThat(detail).contains("employee");
    }

    /** 改密请求（新老口令两个字段）同样必须脱敏。 */
    @Test
    void passwordChangeRequestIsMasked() {
        PasswordChangeRequest req = new PasswordChangeRequest();
        req.setOldPassword("old-pass-123");
        req.setNewPassword("new-pass-456");

        String detail = aspect.summarize(new Object[]{req});

        assertThat(detail).doesNotContain("old-pass-123", "new-pass-456");
        assertThat(detail).contains(AuditAspect.MASK);
    }

    /** 嵌套对象与数组里的敏感字段也要遮到（防止把口令包一层就绕过）。 */
    @Test
    void nestedAndArraySensitiveFieldsAreMasked() {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("title", "工单标题");
        inner.put("apiKey", "sk-should-not-leak");
        Map<String, Object> outer = new LinkedHashMap<>();
        outer.put("payload", inner);
        outer.put("tokens", List.of(Map.of("accessToken", "at-should-not-leak")));

        String detail = aspect.summarize(new Object[]{outer});

        assertThat(detail).doesNotContain("sk-should-not-leak", "at-should-not-leak");
        assertThat(detail).contains("工单标题");
    }

    /** 键名大小写不敏感：Password / PASSWORD / passWord 都要遮。 */
    @Test
    void maskingIsCaseInsensitive() {
        Map<String, Object> arg = new LinkedHashMap<>();
        arg.put("Password", "a1");
        arg.put("PASSWORD", "a2");
        arg.put("passWord", "a3");
        arg.put("userToken", "a4");

        String detail = aspect.summarize(new Object[]{arg});

        assertThat(detail).doesNotContain("a1", "a2", "a3", "a4");
    }

    /** 普通业务字段不能被误伤，审计摘要仍要可读。 */
    @Test
    void nonSensitiveFieldsSurvive() {
        Map<String, Object> arg = new LinkedHashMap<>();
        arg.put("id", 42);
        arg.put("title", "打印机离线");
        arg.put("status", "PENDING");

        String detail = aspect.summarize(new Object[]{arg});

        assertThat(detail).contains("42", "打印机离线", "PENDING");
        assertThat(detail).doesNotContain(AuditAspect.MASK);
    }

    /** 摘要是「尽力而为」：序列化失败时必须返回 null，绝不能退化成打印原始参数。 */
    @Test
    void summarizeReturnsNullOnSerializationFailure() {
        Object boom = new Object() {
            @SuppressWarnings("unused")
            public String getBoom() {
                throw new IllegalStateException("序列化必炸");
            }
        };

        assertThat(aspect.summarize(new Object[]{boom})).isNull();
    }
}
