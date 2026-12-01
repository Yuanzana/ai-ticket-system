package org.example.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * AI 对话请求。
 */
@Data
public class ChatRequest {

    @NotBlank(message = "消息不能为空")
    @Size(max = 4000, message = "消息长度不能超过 4000 字")
    private String message;

    /** 可选：关联工单 ID，供 Agent 上下文使用 */
    private Long ticketId;

    /** 会话标识：对话记忆按它存在 Agent 独占 Redis（前端 sessionStorage 中的 current_sid） */
    @Size(max = 128, message = "sessionId 不能超过 128 字符")
    private String sessionId;
}
