package org.example.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * AI 对话响应。
 */
@Data
public class ChatResponse {

    /** Agent 回复内容 */
    private String reply;

    /** 识别出的故障类型（如有） */
    private String faultType;

    /**
     * 工具调用链（tool/args/result/success）。
     * Agent 早已返回该字段，此前后端 DTO 未声明导致前端工具链面板恒为空，此处补全透传。
     */
    private List<Map<String, Object>> toolCalls;
}
