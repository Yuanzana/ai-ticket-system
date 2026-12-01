package org.example.service;

import cn.dev33.satoken.stp.StpUtil;
import org.example.client.AgentClient;
import org.example.common.BusinessException;
import org.example.common.RateLimiter;
import org.example.common.UserContext;
import org.example.dto.ChatRequest;
import org.example.dto.ChatResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 对话业务：转发到 Agent 工具调用链，Agent 不可用时降级提示。
 *
 * 权限：把当前用户的 JWT 原文透传给 Agent，Agent 内的工具（查工单 / 改工单）用该令牌回调后端，
 * 权限随用户本人——员工查不到他人工单，也改不了无权修改的字段。
 */
@Service
public class ChatService {

    @Autowired
    private AgentClient agentClient;

    @Autowired
    private UserContext userContext;

    @Autowired
    private RateLimiter rateLimiter;

    public ChatResponse chat(ChatRequest req) {
        Long uid = userContext.getCurrentUserId();
        if (!rateLimiter.allow("ticket:rl:chat:" + uid, 20, Duration.ofHours(1))) {
            throw new BusinessException(429, "AI 对话请求过于频繁，请稍后再试");
        }
        String userToken = StpUtil.getTokenValue();
        // 只传令牌：Agent 会用同一令牌回查 /user/me 确认身份与角色，不采信任何调用方自报的字段
        Map<String, Object> resp = agentClient.chat(req.getMessage(), req.getTicketId(), req.getSessionId(),
                userToken, uid);
        ChatResponse cr = new ChatResponse();
        if (resp == null) {
            // AgentClient 返回 null 同时代表「连不上」和「读超时」：别断言成"服务未启动"，
            // 否则明明是慢调用，用户和运维都会按"进程挂了"去排查。
            cr.setReply("AI 助手暂时不可用或响应超时，请稍后再试。");
            return cr;
        }
        cr.setReply((String) resp.get("reply"));
        cr.setFaultType((String) resp.get("faultType"));
        cr.setToolCalls(extractToolCalls(resp));
        return cr;
    }

    /**
     * 会话列表：记忆按 sessionId 存在 Agent 独占 Redis 中，后端不直连该实例，经 Agent 读取。
     * 返回 {userId, sessions:[{sessionId,title,updatedAt,messageCount}], maxSessions}，最近使用在前；
     * Agent 不可用时返回空列表，不报错。
     */
    public Map<String, Object> sessions() {
        Long uid = userContext.getCurrentUserId();
        Map<String, Object> resp = agentClient.chatSessions(uid);
        if (resp == null) {
            Map<String, Object> empty = new HashMap<>();
            empty.put("userId", uid);
            empty.put("sessions", List.of());
            return empty;
        }
        return resp;
    }

    /**
     * 会话历史：记忆按 sessionId 存在 Agent 独占 Redis 中，后端不直连该实例，经 Agent 读取。
     * 同时传当前用户 ID 做归属校验：不是本人的会话返回空。Agent 不可用时返回空历史（前端照常显示欢迎语），不报错。
     */
    public Map<String, Object> history(String sessionId) {
        String sid = sessionId == null ? "" : sessionId.trim();
        if (sid.isEmpty() || sid.length() > 128) {
            throw new BusinessException(400, "sessionId 不能为空且不超过 128 字符");
        }
        Map<String, Object> resp = agentClient.chatHistory(sid, userContext.getCurrentUserId());
        if (resp == null) {
            Map<String, Object> empty = new HashMap<>();
            empty.put("sessionId", sid);
            empty.put("messages", List.of());
            return empty;
        }
        return resp;
    }

    /** 删除会话（记忆 + 列表项）；Agent 不可用时静默，记忆会在 TTL 后自然过期。 */
    public Map<String, Object> clearHistory(String sessionId) {
        String sid = sessionId == null ? "" : sessionId.trim();
        if (sid.isEmpty() || sid.length() > 128) {
            throw new BusinessException(400, "sessionId 不能为空且不超过 128 字符");
        }
        Map<String, Object> result = new HashMap<>();
        result.put("sessionId", sid);
        result.put("success", agentClient.clearChatHistory(sid, userContext.getCurrentUserId()));
        return result;
    }

    /** 透传 Agent 的工具调用链（含 needs_confirm / action 等字段）；类型异常时返回空列表。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractToolCalls(Map<String, Object> resp) {
        Object raw = resp.get("toolCalls");
        if (raw instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return List.of();
    }
}
