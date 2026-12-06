package org.example.common;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.example.service.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 审计切面（第二阶段）：把 @AuditLog 方法的调用落成 audit_log。
 *
 * 设计约束：
 * - 审计失败绝不影响业务：落库异常只记日志；
 * - 参数只存摘要（JSON 截断 2000 字符），**敏感字段一律脱敏**（见 {@link #summarize}）；
 * - MultipartFile / Servlet 对象不进摘要，避免把二进制塞进数据库。
 */
@Aspect
@Component
public class AuditAspect {

    private static final Logger log = LoggerFactory.getLogger(AuditAspect.class);

    /** 脱敏占位值 */
    static final String MASK = "***";

    /**
     * 敏感键名（小写精确匹配）。命中即把值替换成 {@link #MASK}。
     *
     * 为什么必须有：登录接口标了 {@code @AuditLog}，而 {@code LoginRequest} 带 password 字段，
     * Jackson 会照常把它序列化进 audit_log.detail —— 每一次登录尝试（含失败）的**明文口令**
     * 就此落库，并可通过「审计日志」页的「参数摘要」列直接读取。
     * 类注释里「不存密码等敏感字段」的约定此前从未真正实现。
     */
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "pwd", "oldpassword", "newpassword", "rawpassword",
            "secret", "clientsecret", "token", "usertoken", "accesstoken", "refreshtoken", "idtoken",
            "authorization", "apikey", "api_key", "accesskey", "access_key",
            "credential", "credentials", "privatekey", "private_key", "jwt", "jwtsecret");

    /** 键名包含这些片段也视为敏感（兜底：宁可多遮一个字段，不可漏一个） */
    private static final List<String> SENSITIVE_SUBSTRINGS = List.of("password", "secret", "token", "credential");

    @Autowired
    private AuditService auditService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private org.example.common.UserCache userCache;

    @Autowired
    private org.example.mapper.UserMapper userMapper;

    @Autowired
    private org.example.common.ClientIpResolver clientIpResolver;

    @Around("@annotation(audit)")
    public Object around(ProceedingJoinPoint pjp, AuditLog audit) throws Throwable {
        Object result = null;
        boolean success = true;
        try {
            result = pjp.proceed();
            return result;
        } catch (Throwable t) {
            success = false;
            throw t;
        } finally {
            try {
                Object[] args = pjp.getArgs();
                String targetId = null;
                if (audit.idFromResult() && result != null) {
                    targetId = extractId(result);
                } else if (audit.idArg() >= 0 && audit.idArg() < args.length && args[audit.idArg()] != null) {
                    targetId = String.valueOf(args[audit.idArg()]);
                }
                auditService.record(currentUserId(), currentUserName(), audit.action(),
                        audit.targetType(), targetId, success, clientIp(),
                        audit.params() ? summarize(args) : null);
            } catch (Exception e) {
                log.warn("审计落库失败 action={}：{}", audit.action(), e.getMessage());
            }
        }
    }

    private Long currentUserId() {
        Object id = StpUtil.getLoginIdDefaultNull();
        if (id == null) {
            return null;
        }
        try {
            return Long.parseLong(id.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 审计里记账号而不是纯数字 ID：排查时可直接搜索用户名。走 UserCache，不额外打库。 */
    private String currentUserName() {
        Long uid = currentUserId();
        if (uid == null) {
            return "anonymous";
        }
        try {
            org.example.entity.User u = userCache.get(uid, userMapper::selectById);
            return u != null && u.getUsername() != null ? u.getUsername() : String.valueOf(uid);
        } catch (Exception e) {
            return String.valueOf(uid);
        }
    }

    /**
     * 真实客户端 IP。
     *
     * 旧实现直接取 X-Forwarded-For 的最左一段 —— 该头由客户端自由设置，
     * 任何人都能把审计里的来源 IP 伪造成任意地址，取证价值归零。
     * 现委托给 {@link ClientIpResolver}：只有直连对端是可信代理时才采信 XFF，
     * 且取「最右的非可信地址」，绕开 Nginx 直连 8080 的请求一律用 remoteAddr。
     */
    private String clientIp() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        return clientIpResolver.resolve(attrs.getRequest());
    }

    /** 从返回值里取 id：兼容 TicketResponse / KnowledgeResponse / Long / Map。 */
    private String extractId(Object result) {
        try {
            var node = objectMapper.valueToTree(result);
            if (node.has("id")) {
                return node.get("id").asText();
            }
            if (node.isNumber() || node.isTextual()) {
                return node.asText();
            }
        } catch (Exception ignored) {
            // 取不到就留空，不影响审计本身
        }
        return null;
    }

    /**
     * 参数摘要：先序列化成 JSON 树，再递归把敏感键名的值替换成 {@link #MASK}。
     *
     * 包级可见（而非 private）以便 {@code AuditAspectTest} 直接断言脱敏行为 ——
     * 这条链路一旦回退成「不脱敏」，就是明文口令重新落库，必须有测试守着。
     *
     * 已知边界：脱敏靠**键名**识别。如果某个接口把敏感值作为裸参数传入（没有键名），
     * 这里识别不出来，必须在注解上设 {@code @AuditLog(params = false)}。
     */
    String summarize(Object[] args) {
        try {
            Object[] safe = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                Object a = args[i];
                if (a instanceof MultipartFile f) {
                    safe[i] = "file:" + f.getOriginalFilename() + "(" + f.getSize() + "B)";
                } else if (a instanceof HttpServletRequest) {
                    safe[i] = "request";
                } else {
                    safe[i] = a;
                }
            }
            JsonNode tree = objectMapper.valueToTree(safe);
            maskSensitive(tree);
            return objectMapper.writeValueAsString(tree);
        } catch (Exception e) {
            // 摘要失败只影响审计详情，不影响业务；但不能退化成「把原始参数打出来」
            log.warn("审计参数摘要生成失败，detail 留空：{}", e.getMessage());
            return null;
        }
    }

    /** 递归遍历 JSON 树，把敏感键名的值替换成 {@link #MASK}。 */
    private static void maskSensitive(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;
            List<String> names = new ArrayList<>();
            obj.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                if (isSensitiveKey(name)) {
                    obj.put(name, MASK);
                } else {
                    maskSensitive(obj.get(name));
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                maskSensitive(child);
            }
        }
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEYS.contains(lower)) {
            return true;
        }
        for (String fragment : SENSITIVE_SUBSTRINGS) {
            if (lower.contains(fragment)) {
                return true;
            }
        }
        return false;
    }
}
