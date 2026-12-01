package org.example.common;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.slf4j.MDC;

import java.io.IOException;
import java.util.UUID;

/**
 * TraceId 过滤器：为每个请求生成或透传 X-Trace-Id，写入 MDC 与响应头。
 *
 * 日志模式里用 %X{traceId} 输出；AgentClient 调 Agent 时把同一个 ID 放进请求头，
 * Agent / Worker 日志也带同一个 ID，三端日志可以用一个字符串串起来。
 */
public class TraceIdFilter implements Filter {

    public static final String HEADER = "X-Trace-Id";
    public static final String MDC_KEY = "traceId";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        try {
            String traceId = null;
            if (request instanceof jakarta.servlet.http.HttpServletRequest http) {
                traceId = http.getHeader(HEADER);
            }
            if (traceId == null || traceId.isBlank() || traceId.length() > 64) {
                traceId = UUID.randomUUID().toString().replace("-", "");
            }
            MDC.put(MDC_KEY, traceId);
            if (response instanceof jakarta.servlet.http.HttpServletResponse httpResponse) {
                httpResponse.setHeader(HEADER, traceId);
            }
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
