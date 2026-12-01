package org.example.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识库对外响应 DTO。
 */
@Data
public class KnowledgeResponse {

    private Long id;
    private String title;
    private String content;
    private String category;
    private String vectorId;
    private Long createdBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}