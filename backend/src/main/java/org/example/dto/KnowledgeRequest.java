package org.example.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 知识库新增/编辑请求（管理员）。
 */
@Data
public class KnowledgeRequest {

    @NotBlank(message = "标题不能为空")
    @Size(max = 200, message = "标题长度不能超过 200 字")
    private String title;

    @NotBlank(message = "内容不能为空")
    @Size(max = 20000, message = "内容长度不能超过 20000 字")
    private String content;

    private String category;
}
