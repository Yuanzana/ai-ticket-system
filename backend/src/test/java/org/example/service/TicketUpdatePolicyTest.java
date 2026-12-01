package org.example.service;

import org.example.common.BusinessException;
import org.example.dto.TicketUpdateRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 字段级权限策略：员工只能对「已解决」的工单确认关闭，其余字段与流转仅管理员可改。
 */
class TicketUpdatePolicyTest {

    private static TicketUpdateRequest status(String status) {
        TicketUpdateRequest req = new TicketUpdateRequest();
        req.setStatus(status);
        return req;
    }

    @Test
    void adminCanChangeAnything() {
        TicketUpdateRequest req = new TicketUpdateRequest();
        req.setStatus("CLOSED");
        req.setAssigneeId(9L);
        req.setFaultType("network");
        req.setResolution("done");
        assertDoesNotThrow(() -> TicketUpdatePolicy.check("admin", false, "PENDING", req));
    }

    @Test
    void submitterCanConfirmCloseOnResolvedTicket() {
        assertDoesNotThrow(() -> TicketUpdatePolicy.check("employee", true, "RESOLVED", status("CLOSED")));
    }

    @Test
    void submitterCannotClosePendingTicket() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> TicketUpdatePolicy.check("employee", true, "PENDING", status("CLOSED")));
        assertEquals(403, ex.getCode());
    }

    @Test
    void submitterCannotReopenOrTouchAdminFields() {
        assertThrows(BusinessException.class,
                () -> TicketUpdatePolicy.check("employee", true, "RESOLVED", status("PROCESSING")));
        TicketUpdateRequest req = new TicketUpdateRequest();
        req.setResolution("我自己改了");
        assertThrows(BusinessException.class,
                () -> TicketUpdatePolicy.check("employee", true, "RESOLVED", req));
    }

    @Test
    void nonSubmitterIsRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> TicketUpdatePolicy.check("employee", false, "RESOLVED", status("CLOSED")));
        assertEquals(403, ex.getCode());
    }

    @Test
    void sameStatusIsNoop() {
        assertDoesNotThrow(() -> TicketUpdatePolicy.check("employee", true, "PENDING", status("PENDING")));
    }
}
