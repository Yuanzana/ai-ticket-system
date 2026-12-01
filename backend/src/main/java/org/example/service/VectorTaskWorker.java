package org.example.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.client.AgentClient;
import org.example.common.HashUtil;
import org.example.common.RedisLockService;
import org.example.entity.Knowledge;
import org.example.entity.VectorTask;
import org.example.mapper.KnowledgeMapper;
import org.example.mapper.VectorTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 向量同步任务执行器（Outbox 消费者）。
 *
 * 每 5 秒拉取到期任务；失败按指数退避重试（5s → 10s → 20s …，上限 5 分钟），
 * 超过 retry-max 后停靠 1 天并由对账接口统计为 failed，等待人工介入。
 *
 * 多实例安全：通过 Redis 锁保证同一时刻只有一个实例执行。
 */
@Component
public class VectorTaskWorker {

    private static final Logger log = LoggerFactory.getLogger(VectorTaskWorker.class);

    private static final String LOCK_KEY = "ticket:job:vector";

    @Autowired
    private VectorTaskMapper taskMapper;

    @Autowired
    private KnowledgeMapper knowledgeMapper;

    @Autowired
    private AgentClient agentClient;

    @Autowired
    private RedisLockService lockService;

    @Value("${app.vectorize.enabled:true}")
    private boolean enabled;

    @Value("${app.vectorize.retry-max:5}")
    private int retryMax;

    /**
     * 延迟 15 秒首次执行：Flyway 在应用启动阶段完成迁移，留出余量；
     * 定时任务早于迁移执行会因「表不存在」报错。
     */
    @Scheduled(fixedDelayString = "${app.vectorize.poll-interval-ms:5000}",
            initialDelayString = "${app.vectorize.initial-delay-ms:15000}")
    public void poll() {
        if (!enabled) {
            return;
        }
        String token = lockService.tryLock(LOCK_KEY, Duration.ofSeconds(30));
        if (token == null) {
            return;
        }
        try {
            processBatch();
        } catch (Exception e) {
            // 数据库/表暂不可用时只告警，等待下一轮
            log.warn("向量任务轮询失败，等待下一轮：{}", e.getMessage());
        } finally {
            lockService.unlock(LOCK_KEY, token);
        }
    }

    private void processBatch() {
        List<VectorTask> tasks = taskMapper.selectList(Wrappers.<VectorTask>lambdaQuery()
                .le(VectorTask::getNextRunAt, LocalDateTime.now())
                .orderByAsc(VectorTask::getId)
                .last("LIMIT 10"));
        for (VectorTask task : tasks) {
            process(task);
        }
    }

    /**
     * 抢占式领取：把 next_run_at 推到 2 分钟后，影响行数为 1 才算领到。
     * 多实例即使 Redis 锁降级也不会同时处理同一条任务；失败时 scheduleRetry 会把
     * next_run_at 改成退避时间，成功则直接删除。
     */
    private boolean claim(VectorTask task) {
        int rows = taskMapper.update(null, Wrappers.<VectorTask>lambdaUpdate()
                .eq(VectorTask::getId, task.getId())
                .le(VectorTask::getNextRunAt, LocalDateTime.now())
                .set(VectorTask::getNextRunAt, LocalDateTime.now().plusMinutes(2)));
        return rows == 1;
    }

    private void process(VectorTask task) {
        if (!claim(task)) {
            return;
        }
        try {
            if ("DELETE".equals(task.getOp())) {
                boolean ok = agentClient.deleteKnowledgeVector(task.getKnowledgeId());
                if (!ok) {
                    throw new IllegalStateException("Agent/Milvus 不可用");
                }
            } else {
                Knowledge k = knowledgeMapper.selectById(task.getKnowledgeId());
                if (k == null) {
                    // 知识已被删除，UPSERT 任务失去意义
                    taskMapper.deleteById(task.getId());
                    return;
                }
                String vectorId = agentClient.vectorize(k.getId(), k.getTitle(), k.getContent());
                if (vectorId == null) {
                    throw new IllegalStateException("向量化失败（Agent/Milvus 不可用）");
                }
                // 与 KnowledgeService 共用同一处指纹实现
                String hash = HashUtil.knowledgeContentHash(k.getTitle(), k.getContent());
                LambdaUpdateWrapper<Knowledge> wrapper = Wrappers.<Knowledge>lambdaUpdate()
                        .eq(Knowledge::getId, k.getId())
                        .set(Knowledge::getVectorId, vectorId)
                        .set(Knowledge::getContentHash, hash)
                        .set(Knowledge::getVectorSyncedAt, LocalDateTime.now());
                knowledgeMapper.update(null, wrapper);
            }
            taskMapper.deleteById(task.getId());
            log.info("向量任务完成 task={} knowledge={} op={}",
                    task.getId(), task.getKnowledgeId(), task.getOp());
        } catch (Exception e) {
            scheduleRetry(task, e);
        }
    }

    private void scheduleRetry(VectorTask task, Exception e) {
        int attempts = (task.getAttempts() == null ? 0 : task.getAttempts()) + 1;
        long delaySeconds = Math.min(300L, (long) Math.pow(2, attempts) * 5);
        LocalDateTime nextRun = attempts >= retryMax
                ? LocalDateTime.now().plusDays(1)
                : LocalDateTime.now().plusSeconds(delaySeconds);

        taskMapper.update(null, Wrappers.<VectorTask>lambdaUpdate()
                .eq(VectorTask::getId, task.getId())
                .set(VectorTask::getAttempts, attempts)
                .set(VectorTask::getNextRunAt, nextRun)
                .set(VectorTask::getLastError, truncate(e.getMessage(), 500)));

        log.warn("向量任务失败 task={} knowledge={} attempts={} 下次执行={}：{}",
                task.getId(), task.getKnowledgeId(), attempts, nextRun, e.getMessage());
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
