package org.example.common;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 客户端真实 IP 解析（可信代理感知）。
 *
 * 为什么需要它：审计日志与登录限流都要用 IP，但直接取 {@code X-Forwarded-For} 的**最左**一段
 * 是经典错误 —— 该头由客户端自由设置，任何人都能伪造，审计取证价值与限流维度都会失效。
 *
 * 正确做法：
 * 1. 只有当直连对端（{@code request.getRemoteAddr()}）本身是可信代理时，才采信 XFF；
 * 2. 从 XFF 的**最右**一段往左找，第一个不属于可信代理的地址才是真实客户端
 *    （Nginx 用 {@code $proxy_add_x_forwarded_for} 追加，它自己看到的那一段在最右）。
 * 3. 直连对端不是可信代理（说明请求绕过了 Nginx 直连 8080），一律用 remoteAddr。
 *
 * 可信代理列表由 {@code app.security.trusted-proxies} 配置，默认只信任本机回环。
 */
@Component
public class ClientIpResolver {

    private final Set<String> trustedProxies;

    public ClientIpResolver(
            @Value("${app.security.trusted-proxies:127.0.0.1,::1,0:0:0:0:0:0:0:1}") String trustedProxies) {
        this.trustedProxies = Arrays.stream(trustedProxies.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 解析真实客户端 IP；无法判断时返回直连对端地址。 */
    public String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String remote = request.getRemoteAddr();
        String xff = request.getHeader("X-Forwarded-For");
        if (xff == null || xff.isBlank() || !trustedProxies.contains(remote)) {
            return remote;
        }
        String[] chain = xff.split(",");
        for (int i = chain.length - 1; i >= 0; i--) {
            String candidate = chain[i].trim();
            if (!candidate.isEmpty() && !trustedProxies.contains(candidate)) {
                return candidate;
            }
        }
        // 整条链都是可信代理：退化为直连对端
        return remote;
    }
}
