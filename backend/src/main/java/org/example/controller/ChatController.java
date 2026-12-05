package org.example.controller;

import jakarta.validation.Valid;
import org.example.common.AuditLog;
import org.example.common.Result;
import org.example.dto.ChatRequest;
import org.example.dto.ChatResponse;
import org.example.service.ChatService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AI 对话接口：转发到 Agent 工具调用链。需登录。
 *
 * 多轮记忆：对话历史按 sessionId 存在 Agent 独占 Redis 中；刷新 / 切换会话时前端调 GET /chat/history 恢复，
 * GET /chat/sessions 取最近 N 个会话，DELETE /chat/history 删除某个会话。
 */
@RestController
@RequestMapping("/chat")
public class ChatController {

    @Autowired
    private ChatService chatService;

    @PostMapping
    @AuditLog(action = "chat.send", targetType = "chat")
    public Result<ChatResponse> chat(@RequestBody @Valid ChatRequest req) {
        return Result.success(chatService.chat(req));
    }

    /** 会话列表：{userId, sessions:[{sessionId,title,updatedAt,messageCount}], maxSessions}，最近使用在前 */
    @GetMapping("/sessions")
    public Result<Map<String, Object>> sessions() {
        return Result.success(chatService.sessions());
    }

    /** 会话历史：{sessionId, messages:[{role,content}], maxRounds} */
    @GetMapping("/history")
    public Result<Map<String, Object>> history(@RequestParam String sessionId) {
        return Result.success(chatService.history(sessionId));
    }

    /** 删除会话（记忆 + 列表项）：{sessionId, success} */
    @DeleteMapping("/history")
    @AuditLog(action = "chat.clear", targetType = "chat")
    public Result<Map<String, Object>> clearHistory(@RequestParam String sessionId) {
        return Result.success(chatService.clearHistory(sessionId));
    }
}
