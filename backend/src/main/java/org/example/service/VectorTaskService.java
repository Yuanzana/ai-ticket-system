package org.example.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.entity.VectorTask;
import org.example.mapper.VectorTaskMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 向量同步任务入队（Outbox）。
 *
 * 幂等：
 * 1. 先查同一知识 + 同一操作 + 同一内容摘要是否已有待处理任务（快速路径）；
 * 2. 数据库层有唯一索引 uk_vector_task_kb_op_hash 兜底，并发下同时入队时后者抛
 *    DuplicateKeyException，视为「已存在」返回 false，避免依赖 select-then-insert 的原子性。
 */
@Service
public class VectorTaskService {

    private final VectorTaskMapper taskMapper;

    public VectorTaskService(VectorTaskMapper taskMapper) {
        this.taskMapper = taskMapper;
    }

    public boolean enqueue(Long knowledgeId, String op, String contentHash) {
        LambdaQueryWrapper<VectorTask> wrapper = Wrappers.<VectorTask>lambdaQuery()
                .eq(VectorTask::getKnowledgeId, knowledgeId)
                .eq(VectorTask::getOp, op);
        if (contentHash != null) {
            wrapper.eq(VectorTask::getContentHash, contentHash);
        }
        Long existing = taskMapper.selectCount(wrapper);
        if (existing != null && existing > 0) {
            return false;
        }
        VectorTask task = new VectorTask();
        task.setKnowledgeId(knowledgeId);
        task.setOp(op);
        task.setContentHash(contentHash);
        task.setAttempts(0);
        task.setNextRunAt(LocalDateTime.now());
        task.setCreateTime(LocalDateTime.now());
        try {
            taskMapper.insert(task);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }
}
