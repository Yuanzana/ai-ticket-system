package org.example.common;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/**
 * 审计切面（第二阶段）：把 @AuditLog 方法的调用落成 audit_log。
 *
 * 设计约束：
 * - 审计失败绝不影响业务：落库异常只记日志；
 * - 参数只存摘要（JSON 截断 2000 字符），不存密码等敏感字段；
 * - MultipartFile / Servlet 对象不进摘要，避免把二进制塞进数据库。
 */
@Aspect
@Component
public class AuditAspect {

    private static final Logger log = LoggerFactory.getLogger(AuditAspect.class);

    @Autowired
    private AuditService auditService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private org.example.common.UserCache userCache;

    @Autowired
    private org.example.mapper.UserMapper userMapper;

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
                        audit.targetType(), targetId, success, clientIp(), summarize(args));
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

    private String clientIp() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        HttpServletRequest req = attrs.getRequest();
        String xff = req.getHeader("X-Forwarded-For");
        return xff != null && !xff.isBlank() ? xff.split(",")[0].trim() : req.getRemoteAddr();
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

    private String summarize(Object[] args) {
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
            return objectMapper.writeValueAsString(safe);
        } catch (Exception e) {
            return null;
        }
    }
}
