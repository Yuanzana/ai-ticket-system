package org.example.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 状态机：合法流转、回退/重开与非法跳变。
 */
class TicketStateMachineTest {

    @Test
    void forwardPathIsAllowed() {
        assertTrue(TicketStateMachine.canTransit("PENDING", "PROCESSING"));
        assertTrue(TicketStateMachine.canTransit("PROCESSING", "RESOLVED"));
        assertTrue(TicketStateMachine.canTransit("RESOLVED", "CLOSED"));
    }

    @Test
    void reopenAndRollbackAreAllowed() {
        assertTrue(TicketStateMachine.canTransit("PROCESSING", "PENDING"));
        assertTrue(TicketStateMachine.canTransit("RESOLVED", "PROCESSING"));
        assertTrue(TicketStateMachine.canTransit("CLOSED", "PROCESSING"));
    }

    @Test
    void closedCannotJumpBackToPending() {
        assertFalse(TicketStateMachine.canTransit("CLOSED", "PENDING"));
    }

    @Test
    void sameStatusIsTreatedAsNoop() {
        assertTrue(TicketStateMachine.canTransit("PROCESSING", "PROCESSING"));
    }

    @Test
    void invalidStatusRejected() {
        assertFalse(TicketStateMachine.isValidStatus("DONE"));
        assertFalse(TicketStateMachine.isValidStatus(null));
        assertEquals(4, TicketStateMachine.allStatuses().size());
    }
}
