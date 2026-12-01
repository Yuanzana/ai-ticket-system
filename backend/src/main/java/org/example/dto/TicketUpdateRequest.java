package org.example.dto;

import lombok.Data;

/**
 * 工单更新请求（状态流转 / 指派 / 修正故障类型 / 填写处理结果）。
 */
@Data
public class TicketUpdateRequest {

    /** 状态：PENDING/PROCESSING/RESOLVED/CLOSED */
    private String status;

    /** 处理人 ID */
    private Long assigneeId;

    /** 故障类型 */
    private String faultType;

    /** 处理结果（管理员结单时填写） */
    private String resolution;

    /**
     * 客户端读取到的版本号（可选）。
     * 传入时按该版本做乐观锁校验：版本已被他人推进则返回 409，避免覆盖他人修改；
     * 不传时使用服务端刚读取到的最新版本（保持旧客户端行为）。
     */
    private Integer version;
}
