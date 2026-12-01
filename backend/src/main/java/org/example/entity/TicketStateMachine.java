package org.example.entity;

import java.util.Map;
import java.util.Set;

/**
 * 工单状态机：约束可流转路径，阻止任意字符串与非法跳变。
 *
 * 设计原则：允许运维实际会发生的回退/重开，只拦截明显不合理的跳变
 * （如已关闭工单直接回到待处理，会绕过处理过程）。
 */
public final class TicketStateMachine {

    public static final String PENDING = "PENDING";
    public static final String PROCESSING = "PROCESSING";
    public static final String RESOLVED = "RESOLVED";
    public static final String CLOSED = "CLOSED";

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            PENDING, Set.of(PROCESSING, RESOLVED, CLOSED),
            PROCESSING, Set.of(PENDING, RESOLVED, CLOSED),
            RESOLVED, Set.of(PROCESSING, CLOSED),
            CLOSED, Set.of(PROCESSING)
    );

    private TicketStateMachine() {
    }

    public static boolean isValidStatus(String status) {
        return status != null && ALLOWED.containsKey(status);
    }

    /** 相同状态视为无流转，直接允许（幂等保存）。 */
    public static boolean canTransit(String from, String to) {
        if (from == null || from.equals(to)) {
            return true;
        }
        Set<String> targets = ALLOWED.get(from);
        return targets != null && targets.contains(to);
    }

    public static Set<String> allStatuses() {
        return ALLOWED.keySet();
    }
}
