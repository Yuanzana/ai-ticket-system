package org.example.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单列表项 DTO（不含大字段）。
 *
 * 列表页与 Agent 的 list_tickets 只需要这几个字段；
 * description / ai_suggestion / similar_tickets / resolution 均为 TEXT，
 * 放进列表会让单页响应膨胀数十倍，因此查询时即裁剪。
 */
@Data
public class TicketListItem {

    private Long id;
    private String title;
    private String faultType;
    private String status;
    private String priority;

    /** 是否已超时（列表里直接给红标，不用点进详情才知道） */
    private Integer slaBreached;
    private String aiStatus;
    private Long submitterId;
    private LocalDateTime createTime;
}
