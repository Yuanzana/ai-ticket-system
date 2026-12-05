package org.example.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 站内通知展示对象。 */
@Data
public class NotificationResponse {

    private Long id;

    private Long ticketId;

    private String type;

    private String title;

    private String content;

    private Integer readFlag;

    private LocalDateTime createTime;
}
