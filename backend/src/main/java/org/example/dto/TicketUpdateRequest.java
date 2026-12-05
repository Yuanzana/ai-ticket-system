package org.example.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 工单更新请求（状态流转 / 指派 / 修正故障类型 / 填写处理结果）。
 */
@Data
public class TicketUpdateRequest {

    /** 状态：PENDING/PROCESSING/RESOLVED/CLOSED（非法值直接 400，不再靠 service 里再判一次） */
    @Pattern(regexp = "|PENDING|PROCESSING|RESOLVED|CLOSED", message = "非法工单状态")
    private String status;

    /** 优先级：LOW/MEDIUM/HIGH/URGENT（仅管理员可改，改动会重算 SLA） */
    @Pattern(regexp = "|LOW|MEDIUM|HIGH|URGENT", message = "非法优先级")
    private String priority;

    /** 处理人 ID */
    private Long assigneeId;

    /** 故障类型 */
    @Pattern(regexp = "|network|hardware|software|account|other", message = "非法故障类型")
    private String faultType;

    /** 处理结果（管理员结单时填写）；限长 500，与落库列宽一致，避免超长直接 500 */
    @Size(max = 500, message = "处理结果不能超过 500 字")
    private String resolution;

    /**
     * 客户端读取到的版本号（可选）。
     * 传入时按该版本做乐观锁校验：版本已被他人推进则返回 409，避免覆盖他人修改；
     * 不传时使用服务端刚读取到的最新版本（保持旧客户端行为）。
     */
    private Integer version;
}
