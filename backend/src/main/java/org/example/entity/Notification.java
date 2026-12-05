package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内通知（第一阶段）。
 *
 * 只存「需要用户知道的事」：指派、状态变更、SLA 超时。
 * 推送渠道（企业微信 / 邮件 Webhook）由 NotificationService 异步旁路发送，失败不影响落库。
 */
@Data
@TableName("notification")
public class Notification {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 关联工单，可为空（如系统级通知） */
    private Long ticketId;

    /** ASSIGNED / STATUS_CHANGED / SLA_BREACHED */
    private String type;

    private String title;

    private String content;

    /** 0 未读 / 1 已读 */
    private Integer readFlag;

    private LocalDateTime createTime;
}
