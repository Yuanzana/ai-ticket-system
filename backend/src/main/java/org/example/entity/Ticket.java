package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单实体（表 ticket）。仅在 Service/Mapper 层流转，对外用 TicketResponse。
 */
@Data
@TableName("ticket")
public class Ticket {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 标题 */
    private String title;

    /** 故障描述 */
    private String description;

    /** AI 识别的故障类型 */
    private String faultType;

    /** 状态：PENDING/PROCESSING/RESOLVED/CLOSED */
    private String status;

    /** 优先级：LOW/MEDIUM/HIGH/URGENT */
    private String priority;

    /** 提交人 ID */
    private Long submitterId;

    /** 处理人 ID */
    private Long assigneeId;

    /** AI 处理建议 */
    private String aiSuggestion;

    /** 相似工单/知识检索结果（JSON 文本，保留 Agent 原始输出） */
    private String similarTickets;

    /** 处理结果 */
    private String resolution;

    /** AI 分析状态：NONE/QUEUED/RUNNING/DONE/FAILED */
    private String aiStatus;

    /** AI 分析失败原因（对外只暴露概要） */
    private String aiError;

    /** AI 分析完成时间 */
    private LocalDateTime aiFinishedAt;

    /** AI 分析已尝试次数（用于补偿任务判断） */
    private Integer aiAttempt;

    /** 乐观锁版本号：并发更新时只有一个请求成功 */
    @Version
    private Integer version;

    /** 解决时限（第一阶段 SLA）；历史数据为空表示不参与计算 */
    private LocalDateTime slaDueAt;

    /** 是否已超时：0 否 / 1 是 */
    private Integer slaBreached;

    /** 来源：MANUAL 手工提交 / ALERT 告警自动建单 */
    private String source;

    /** 外部幂等键（告警指纹），用于告警去重 */
    private String externalKey;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
