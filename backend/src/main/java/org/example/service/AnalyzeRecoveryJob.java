package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.common.RedisLockService;
import org.example.entity.Ticket;
import org.example.mapper.TicketMapper;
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
 * AI 分析任务补偿：处理 Worker 未启动 / 崩溃 / 回调失败导致的长期悬挂工单。
 *
 * 每 60 秒扫描一次：
 * - QUEUED 且超过 stuck-seconds 未被消费 → 重新投递；
 * - RUNNING 且超过 running-stuck-seconds 未完成（Worker 失联）→ 退回 QUEUED 重新投递；
 * - 重试次数（ai_attempt，唯一事实源）达到 max-attempt → 置为 FAILED，避免任务永远悬挂。
 *
 * 与 Worker 的分工：Worker 只负责执行与回调（DONE / FAILED / RETRY），
 * 重试计数与重新投递全部由后端完成，避免两套 attempt 互相不同步。
 */
@Component
public class AnalyzeRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(AnalyzeRecoveryJob.class);

    private static final String LOCK_KEY = "ticket:job:analyze-recovery";

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private AnalyzeTaskPublisher publisher;

    @Autowired
    private RedisLockService lockService;

    @Value("${app.analyze.async-enabled:true}")
    private boolean asyncEnabled;

    @Value("${app.analyze.stuck-seconds:120}")
    private long stuckSeconds;

    @Value("${app.analyze.running-stuck-seconds:300}")
    private long runningStuckSeconds;


    /** 延迟 20 秒首次执行，避开启动期 Flyway 迁移 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 20_000L)
    public void recover() {
        if (!asyncEnabled) {
            return;
        }
        String token = lockService.tryLock(LOCK_KEY, Duration.ofSeconds(30));
        if (token == null) {
            return;
        }
        try {
            recoverStuckTickets();
        } catch (Exception e) {
            log.warn("AI 分析补偿任务执行失败，等待下一轮：{}", e.getMessage());
        } finally {
            lockService.unlock(LOCK_KEY, token);
        }
    }

    /**
     * 只做「补投」，不做「判死」：排队超时代表没人消费，不代表分析失败。
     *
     * 之前这里会给 QUEUED 超时的工单 ai_attempt+1，累计 3 次直接置 FAILED；
     * 而 AI 回填只接受 QUEUED/RUNNING，于是 Worker 停机超过 3 个扫描周期后，
     * 该窗口内提交的工单会被判「分析多次失败」，晚到的真实结果反而被丢弃。
     * 现在：不碰 ai_attempt、不写 FAILED，只刷新 update_time 并重新投递；
     * 真正的失败只由 Worker 回调 RETRY 触发（TicketService.scheduleRetry 负责计数与上限）。
     */
    private void recoverStuckTickets() {
        LocalDateTime now = LocalDateTime.now();
        List<Ticket> stuck = ticketMapper.selectList(Wrappers.<Ticket>lambdaQuery()
                .select(Ticket::getId, Ticket::getTitle, Ticket::getDescription, Ticket::getFaultType,
                        Ticket::getAiStatus, Ticket::getAiAttempt)
                .and(w -> w
                        .and(q -> q.eq(Ticket::getAiStatus, "QUEUED")
                                .lt(Ticket::getUpdateTime, now.minusSeconds(stuckSeconds)))
                        .or(r -> r.eq(Ticket::getAiStatus, "RUNNING")
                                .lt(Ticket::getUpdateTime, now.minusSeconds(runningStuckSeconds))))
                .orderByAsc(Ticket::getUpdateTime)
                .last("LIMIT 20"));
        if (stuck.isEmpty()) {
            return;
        }
        for (Ticket t : stuck) {
            int attempt = (t.getAiAttempt() == null ? 0 : t.getAiAttempt());
            // 条件更新：只有仍在该状态才补投，避免与 Worker 的 RUNNING/DONE 回调抢写
            int rows = ticketMapper.update(null, Wrappers.<Ticket>lambdaUpdate()
                    .eq(Ticket::getId, t.getId())
                    .in(Ticket::getAiStatus, "QUEUED", "RUNNING")
                    .set(Ticket::getAiStatus, "QUEUED")
                    .set(Ticket::getAiError, null)
                    .set(Ticket::getUpdateTime, LocalDateTime.now()));
            if (rows == 0) {
                continue;
            }
            boolean published = publisher.publish(t.getId(), t.getTitle(), t.getDescription(),
                    t.getFaultType(), attempt);
            log.info("工单 {} 排队/分析超时，重新投递（attempt 保持 {}，不计数）queued={}",
                    t.getId(), attempt, published);
        }
    }
}
