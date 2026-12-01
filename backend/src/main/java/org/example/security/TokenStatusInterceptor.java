package org.example.security;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.example.common.Result;
import org.example.common.TokenStore;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 令牌状态拦截器：在 Sa-Token 完成验签之后执行，负责「验签之外」的主动失效判断。
 *
 * - 黑名单：用户登出/改密/封禁后，旧 JWT 在自然过期前立即不可用；
 * - 单端登录：开启后同一账号仅最后一次登录的令牌有效。
 *
 * 只处理 Controller 方法，静态资源与错误页直接放行。
 */
@Component
public class TokenStatusInterceptor implements HandlerInterceptor {

    private final TokenStore tokenStore;
    private final ObjectMapper objectMapper;

    public TokenStatusInterceptor(TokenStore tokenStore, ObjectMapper objectMapper) {
        this.tokenStore = tokenStore;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        String token = StpUtil.getTokenValue();
        if (token == null || token.isBlank()) {
            // 未携带令牌的请求交给 Sa-Token 的登录校验去拒绝
            return true;
        }
        String tokenHash = TokenStore.hash(token);

        if (tokenStore.isBlacklisted(tokenHash)) {
            return reject(response, "登录状态已失效，请重新登录");
        }
        if (tokenStore.isSingleLoginEnabled()) {
            Object loginId = StpUtil.getLoginIdDefaultNull();
            if (loginId != null && !tokenStore.isCurrentSession(Long.parseLong(loginId.toString()), tokenHash)) {
                return reject(response, "账号已在其他设备登录");
            }
        }
        return true;
    }

    private boolean reject(HttpServletResponse response, String message) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(Result.error(401, message)));
        return false;
    }
}
