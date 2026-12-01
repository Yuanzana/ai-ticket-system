package org.example.dto;

import lombok.Data;

/**
 * Agent Worker 回填 AI 分析结果的内部请求。
 */
@Data
public class AiResultRequest {

    /** RUNNING / DONE / FAILED */
    private String status;

    private String faultType;

    private String suggestion;

    /** 相似工单/知识混合 JSON 字符串（与 Agent 契约一致） */
    private String similar;

    /** 失败原因（仅 FAILED 时使用） */
    private String error;

    private Integer attempt;
}
