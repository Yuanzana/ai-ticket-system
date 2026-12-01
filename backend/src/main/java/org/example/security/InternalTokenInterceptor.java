package org.example.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.example.common.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 服务间内部令牌校验：只作用于 /internal/**（Agent Worker 回调通道）。
 *
 * 为什么不再让 Agent 自签 admin JWT：
 * 那要求 Agent 持有用户体系的签名密钥，拿到密钥就能冒充任意用户（含 admin）。
 * 内部令牌与用户令牌是两套互不相通的凭据，泄露也只能调用内部回调接口。
 *
 * 令牌来源：app.internal-token（环境变量 INTERNAL_TOKEN），与 agent/.env 的 INTERNAL_TOKEN 一致。
 * 比较使用常量时间算法，避免按字节逐个比较的时序侧信道。
 */
@Component
public class InternalTokenInterceptor implements HandlerInterceptor {

    private final String expected;
    private final ObjectMapper objectMapper;

    public InternalTokenInterceptor(@Value("${app.internal-token:}") String expected,
                                    ObjectMapper objectMapper) {
        this.expected = expected == null ? "" : expected.trim();
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        if (expected.isEmpty()) {
            return reject(response, 503, "内部令牌未配置（INTERNAL_TOKEN）");
        }
        String got = request.getHeader("X-Internal-Token");
        if (got == null || !MessageDigest.isEqual(
                got.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8))) {
            return reject(response, 401, "内部令牌无效");
        }
        return true;
    }

    private boolean reject(HttpServletResponse response, int status, String message) throws Exception {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(Result.error(status, message)));
        return false;
    }
}
