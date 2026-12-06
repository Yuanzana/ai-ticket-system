package org.example.client;

import org.example.common.TraceIdFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 调用 Agent(FastAPI :8000) 的 HTTP 客户端。
 *
 * Agent 是独立服务，本机可能未启动；所有方法都做容错：
 * 调用失败返回 null，由上层决定降级逻辑，保证业务后端可独立运行。
 *
 * 认证：Agent 只接受携带 X-Internal-Token 的请求（服务间凭据，与用户 JWT 无关）。
 * 熔断：Agent 连续失败后快速失败，避免每个请求都等满读超时、占死工作线程；
 *       4xx（参数错误/令牌错误）是调用方问题而非 Agent 故障，不计入熔断。
 * 链路：每个请求透传 X-Trace-Id，Agent 侧日志与后端日志可按同一 ID 串联。
 */
@Component
public class AgentClient {

    private static final Logger log = LoggerFactory.getLogger(AgentClient.class);

    /** 超过该耗时视为慢调用，单独告警（正常分析 2-6s） */
    private static final long SLOW_CALL_MILLIS = 5_000L;

    @Value("${agent.base-url:http://localhost:8000}")
    private String baseUrl;

    @Value("${app.internal-token:}")
    private String internalToken;

    @Autowired
    private RestTemplate restTemplate;

    /**
     * 对话链路专用客户端（读超时 120s）：工具链是多步循环，最多 chat_max_steps 次 LLM，
     * 用 analyze 的 60s 超时会把正常的慢回答误判成「Agent 未启动」。
     */
    @Autowired
    @Qualifier("agentChatRestTemplate")
    private RestTemplate chatRestTemplate;

    @Autowired
    private AgentCircuitBreaker circuitBreaker;

    /** 工单分析：故障类型识别 + 建议 + 相似检索；faultType 为用户自选类型（可空，仅兜底用） */
    public Map<String, Object> analyzeTicket(Long ticketId, String title, String description, String faultType) {
        Map<String, Object> body = new HashMap<>();
        body.put("ticketId", ticketId);
        body.put("title", title);
        body.put("description", description);
        if (faultType != null && !faultType.isBlank()) {
            body.put("faultType", faultType);
        }
        return post("/agent/analyze", body);
    }

    /**
     * AI 对话：转发到 Agent 工具调用链。
     * userToken 为当前用户的 JWT 原文：Agent 的工具回调用它调用后端，权限随用户本人，
     * 不再由 Agent 冒充管理员。用户 ID 与角色由 Agent 用同一个令牌回查 /user/me 得到，
     * 这里不再下发 userRole——避免「调用方声明角色」的信任面。
     */
    public Map<String, Object> chat(String message, Long ticketId, String sessionId, String userToken,
                                    Long userId) {
        Map<String, Object> body = new HashMap<>();
        body.put("message", message);
        body.put("ticketId", ticketId);
        if (sessionId != null && !sessionId.isBlank()) {
            body.put("sessionId", sessionId);
        }
        body.put("userToken", userToken);
        body.put("userId", userId);
        return exchange(chatRestTemplate, HttpMethod.POST, "/agent/chat", body, true);
    }

    /**
     * 会话列表：{userId, sessions:[{sessionId,title,updatedAt,messageCount}], maxSessions}，最近使用在前。
     * 记忆存在 Agent 独占 Redis 中，后端不直连该实例；Agent 不可用返回 null（前端按无会话处理）。
     */
    public Map<String, Object> chatSessions(Long userId) {
        if (userId == null) {
            return null;
        }
        return exchange(restTemplate, HttpMethod.GET, "/agent/chat/sessions?userId=" + userId, null, false);
    }

    /**
     * 会话历史：记忆存在 Agent 独占 Redis 中，后端不直连该实例，统一经 Agent 读取。
     * 返回 {sessionId, messages:[{role,content}], maxRounds}；Agent 不可用返回 null（前端按无历史处理）。
     * userId 用于 Agent 侧校验会话归属：不是本人的会话返回空。
     */
    public Map<String, Object> chatHistory(String sessionId, Long userId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        return exchange(restTemplate, HttpMethod.GET, "/agent/chat/history?sessionId=" +
                URLEncoder.encode(sessionId, StandardCharsets.UTF_8) + "&userId=" + userId, null, false);
    }

    /** 删除会话（记忆 + 列表项），失败只记日志。 */
    public boolean clearChatHistory(String sessionId, Long userId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        Map<String, Object> resp = exchange(restTemplate, HttpMethod.DELETE, "/agent/chat/history?sessionId=" +
                URLEncoder.encode(sessionId, StandardCharsets.UTF_8) + "&userId=" + userId, null, false);
        return resp != null && Boolean.TRUE.equals(resp.get("success"));
    }

    /** 知识向量化：返回 Milvus 向量 ID，失败返回 null */
    public String vectorize(Long knowledgeId, String title, String content) {
        Map<String, Object> body = new HashMap<>();
        body.put("knowledgeId", knowledgeId);
        body.put("title", title);
        body.put("content", content);
        Map<String, Object> resp = post("/agent/vectorize", body);
        return resp == null ? null : asString(resp.get("vectorId"));
    }

    /**
     * 删除知识向量：知识删除后同步清理 Milvus，防止已删知识仍被 AI 检索引用。
     * 返回 false 时由调用方写入补偿任务重试。
     */
    public boolean deleteKnowledgeVector(Long knowledgeId) {
        Map<String, Object> body = new HashMap<>();
        body.put("knowledgeId", knowledgeId);
        Map<String, Object> resp = post("/agent/knowledge/delete", body);
        return resp != null && Boolean.TRUE.equals(resp.get("success"));
    }

    /**
     * 工单状态/故障类型变更后同步 Milvus 中的标量字段（重新编码后 upsert），
     * 否则「相似历史工单」卡片会一直显示入库时的 PENDING。
     */
    public boolean syncTicket(Long ticketId, String title, String description, String status, String faultType) {
        Map<String, Object> body = new HashMap<>();
        body.put("ticketId", ticketId);
        body.put("title", title);
        // Agent 侧 schema 为 str（不接受 null）：AI 尚未回填类型时 faultType 为 null，须转成空串
        body.put("description", description == null ? "" : description);
        body.put("status", status == null ? "" : status);
        body.put("faultType", faultType == null ? "" : faultType);
        Map<String, Object> resp = post("/agent/ticket/sync", body);
        return resp != null && Boolean.TRUE.equals(resp.get("success"));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Map<String, Object> post(String path, Map<String, Object> body) {
        return exchange(restTemplate, HttpMethod.POST, path, body, true);
    }

    /**
     * 统一请求入口。countFailure=false 时即使 Agent 不可达也不计入熔断，
     * 用于历史查询这类「可有可无」的读操作，避免刷几次历史把熔断器打开、拖累真正的对话。
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private Map<String, Object> exchange(RestTemplate template, HttpMethod method, String path,
                                         Map<String, Object> body, boolean countFailure) {
        if (!circuitBreaker.allowRequest(countFailure)) {
            log.debug("Agent 熔断打开中，跳过调用 {}", path);
            return null;
        }
        long start = System.currentTimeMillis();
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Internal-Token", internalToken);
            String traceId = MDC.get(TraceIdFilter.MDC_KEY);
            if (traceId != null) {
                headers.set(TraceIdFilter.HEADER, traceId);
            }
            ResponseEntity<Map> resp = template.exchange(
                    baseUrl + path, method, new HttpEntity<>(body, headers), Map.class);
            circuitBreaker.recordSuccess(countFailure);

            long cost = System.currentTimeMillis() - start;
            if (cost >= SLOW_CALL_MILLIS) {
                log.warn("Agent 慢调用 path={} cost={}ms", path, cost);
            } else {
                log.debug("Agent 调用成功 path={} cost={}ms", path, cost);
            }
            return resp.getBody();
        } catch (HttpClientErrorException e) {
            // 4xx：请求本身有问题（参数非法 / 内部令牌不匹配），不是 Agent 故障，不计入熔断
            log.warn("Agent 拒绝请求 path={} status={} body={}",
                    path, e.getStatusCode().value(), truncate(e.getResponseBodyAsString(), 300));
            if (countFailure) {
                circuitBreaker.recordRejected();
            }
            return null;
        } catch (Exception e) {
            if (countFailure) {
                circuitBreaker.recordFailure();
            }
            log.warn("Agent 调用失败 path={} cost={}ms error={}",
                    path, System.currentTimeMillis() - start, e.toString());
            // Agent 未启动 / 超时 / 异常 → 容错降级
            return null;
        }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
