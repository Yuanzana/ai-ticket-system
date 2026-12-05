package org.example.service;

import org.example.common.BusinessException;
import org.example.dto.TicketUpdateRequest;

/**
 * 工单更新的字段级权限策略（纯函数，便于单元测试）。
 *
 * 规则：
 * - 管理员：可改状态 / 处理人 / 故障类型 / 处理结果，但状态流转仍受状态机约束；
 * - 提交人（普通员工）：只能对「已解决」的工单确认关闭（RESOLVED → CLOSED），
 *   不能改处理人 / 故障类型 / 处理结果，也不能把工单退回或直接关闭；
 * - 其他人：不可操作（由调用方的 checkReadable 先行拦截）。
 */
public final class TicketUpdatePolicy {

    private TicketUpdatePolicy() {
    }

    public static boolean isAdmin(String role) {
        return "admin".equalsIgnoreCase(role);
    }

    /**
     * @param role        当前用户角色
     * @param isSubmitter 当前用户是否为工单提交人
     * @param fromStatus  工单当前状态
     * @param req         更新请求
     */
    public static void check(String role, boolean isSubmitter, String fromStatus, TicketUpdateRequest req) {
        if (isAdmin(role)) {
            return;
        }
        if (!isSubmitter) {
            throw new BusinessException(403, "无权操作该工单");
        }
        boolean touchesAdminField = req.getAssigneeId() != null
                || notBlank(req.getFaultType())
                || notBlank(req.getResolution())
                || notBlank(req.getPriority());
        if (touchesAdminField) {
            throw new BusinessException(403, "仅管理员可修改处理人 / 故障类型 / 处理结果 / 优先级");
        }
        String target = req.getStatus();
        if (target != null && !target.equals(fromStatus)) {
            boolean confirmClose = "RESOLVED".equals(fromStatus) && "CLOSED".equals(target);
            if (!confirmClose) {
                throw new BusinessException(403, "提交人仅可对「已解决」的工单确认关闭，其他状态变更请联系管理员");
            }
        }
    }

    static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
