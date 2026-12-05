package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 操作审计（第二阶段）。
 *
 * 与第一阶段的 ticket_log 分工：ticket_log 记「工单状态怎么变的」（业务留痕），
 * audit_log 记「谁在什么时候对什么做了什么」（安全留痕），两者互不替代。
 */
@Data
@TableName("audit_log")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long actorId;

    private String actorName;

    private String action;

    private String targetType;

    private String targetId;

    /** SUCCESS / FAIL */
    private String result;

    private String ip;

    private String detail;

    private LocalDateTime createTime;
}
