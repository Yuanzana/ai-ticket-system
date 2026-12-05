package org.example.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单对外响应 DTO（Entity 不出 Controller）。
 */
@Data
public class TicketResponse {

    private Long id;
    private String title;
    private String description;
    private String faultType;
    private String status;
    private String priority;

    /** 解决时限（第一阶段 SLA） */
    private java.time.LocalDateTime slaDueAt;

    /** 是否已超时 */
    private Integer slaBreached;

    /** MANUAL / ALERT */
    private String source;
    private Long submitterId;
    private Long assigneeId;
    private String aiSuggestion;

    /** 相似历史工单（JSON 字符串；已剔除知识条目） */
    private String similarTickets;

    /**
     * 知识库参考（JSON 字符串）。
     * 由 similarTickets 按 extra.category=knowledge 拆分得到。
     */
    private String similarKnowledge;

    /** 处理结果 */
    private String resolution;

    /** AI 分析状态：NONE/QUEUED/RUNNING/DONE/FAILED */
    private String aiStatus;

    /** AI 分析失败原因 */
    private String aiError;

    /** AI 分析完成时间 */
    private LocalDateTime aiFinishedAt;

    /** 乐观锁版本（前端可用于显式冲突提示） */
    private Integer version;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
