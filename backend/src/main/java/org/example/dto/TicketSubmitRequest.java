package org.example.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 提交工单请求。
 *
 * 长度上限说明：
 * - title 对应数据库 VARCHAR(200)，超长原本会在 insert 时抛 SQL 异常（500），
 *   提前校验可返回明确的 400；
 * - description 对应 TEXT，限制 10000 字同时避免超长文本被整体送入 LLM 造成 token 成本失控。
 */
@Data
public class TicketSubmitRequest {

    @NotBlank(message = "标题不能为空")
    @Size(max = 200, message = "标题长度不能超过 200 字")
    private String title;

    @NotBlank(message = "故障描述不能为空")
    @Size(max = 10000, message = "故障描述长度不能超过 10000 字")
    private String description;

    /** 优先级：LOW/MEDIUM/HIGH/URGENT，默认 MEDIUM */
    private String priority;

    /**
     * 用户自选故障类型（可选）：network / hardware / software / account / other。
     * 先落库便于排队期间展示；LLM 失败时作为优先兜底。前端未选择时传空串或不传。
     */
    @Pattern(regexp = "|network|hardware|software|account|other",
            message = "故障类型非法，可选 network/hardware/software/account/other")
    private String faultType;
}
