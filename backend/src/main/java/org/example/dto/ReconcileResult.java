package org.example.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识向量对账结果。
 */
@Data
public class ReconcileResult {

    /** 发现的差异条数（缺失/过期） */
    private int staleFound;

    /** 本次新建的补偿任务数 */
    private int tasksCreated;

    /** 当前待处理任务数 */
    private long pendingTasks;

    /** 超过重试上限的任务数（需要人工介入） */
    private long failedTasks;

    private LocalDateTime executedAt;
}
