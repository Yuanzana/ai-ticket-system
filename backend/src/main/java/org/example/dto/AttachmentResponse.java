package org.example.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 工单附件展示对象（不含存储路径，避免泄露服务器目录结构）。 */
@Data
public class AttachmentResponse {

    private Long id;

    private Long ticketId;

    private String filename;

    private String contentType;

    private Long sizeBytes;

    private Long uploaderId;

    private LocalDateTime createTime;
}
