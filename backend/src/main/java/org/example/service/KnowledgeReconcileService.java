package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.common.HashUtil;
import org.example.common.RedisLockService;
import org.example.dto.ReconcileResult;
import org.example.entity.Knowledge;
import org.example.entity.VectorTask;
import org.example.mapper.KnowledgeMapper;
import org.example.mapper.VectorTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识向量对账：找出「DB 有、Milvus 缺失或过期」的条目并生成补偿任务。
 *
 * 判定条件：
 * - vector_id 为空（从未成功向量化）
 * - vector_synced_at 为空（历史数据）
 * - content_hash 为空（历史数据）
 * - content_hash <> SHA2(title '\n' content)：content_hash 只在向量「成功」时写入，
 *   内容改了但向量还没同步成功时两者必然不等。
 *   （旧条件 vector_synced_at < update_time 依赖 JVM 与 DB 时钟一致及 DATETIME 秒级舍入，
 *    时钟略有偏差就会把刚同步的知识判成过期，导致每日全量重做。）
 *
 * 每日 02:00 自动执行；管理员也可通过 POST /knowledge/reconcile 手动触发。
 */
@Service
public class KnowledgeReconcileService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeReconcileService.class);

    private static final String LOCK_KEY = "ticket:job:reconcile";

    /** 与 HashUtil.sha256(title + "\n" + content) 等价的 SQL 表达式（CHAR(10) = 换行，避免转义差异） */
    private static final String CURRENT_HASH_SQL =
            "LOWER(SHA2(CONCAT(IFNULL(title, ''), CHAR(10), IFNULL(content, '')), 256))";

    @Autowired
    private KnowledgeMapper knowledgeMapper;

    @Autowired
    private VectorTaskMapper taskMapper;

    @Autowired
    private VectorTaskService vectorTaskService;

    @Autowired
    private RedisLockService lockService;

    @Value("${app.vectorize.retry-max:5}")
    private int retryMax;

    @Scheduled(cron = "0 0 2 * * ?")
    public void scheduledReconcile() {
        String token = lockService.tryLock(LOCK_KEY, Duration.ofMinutes(5));
        if (token == null) {
            return;
        }
        try {
            ReconcileResult result = doReconcile();
            log.info("知识向量对账完成 {}", result);
        } finally {
            lockService.unlock(LOCK_KEY, token);
        }
    }

    /** 手动触发入口（管理员） */
    public ReconcileResult reconcile() {
        return doReconcile();
    }

    private ReconcileResult doReconcile() {
        List<Knowledge> stale = knowledgeMapper.selectList(Wrappers.<Knowledge>lambdaQuery()
                .and(w -> w.isNull(Knowledge::getVectorId)
                        .or().isNull(Knowledge::getVectorSyncedAt)
                        .or().isNull(Knowledge::getContentHash)
                        .or().apply("content_hash <> " + CURRENT_HASH_SQL))
                .last("LIMIT 200"));

        int created = 0;
        for (Knowledge k : stale) {
            String hash = HashUtil.sha256((k.getTitle() == null ? "" : k.getTitle()) + "\n"
                    + (k.getContent() == null ? "" : k.getContent()));
            if (vectorTaskService.enqueue(k.getId(), "UPSERT", hash)) {
                created++;
            }
        }

        long pending = taskMapper.selectCount(null);
        long failed = taskMapper.selectCount(Wrappers.<VectorTask>lambdaQuery()
                .ge(VectorTask::getAttempts, retryMax));

        ReconcileResult result = new ReconcileResult();
        result.setStaleFound(stale.size());
        result.setTasksCreated(created);
        result.setPendingTasks(pending);
        result.setFailedTasks(failed);
        result.setExecutedAt(LocalDateTime.now());
        return result;
    }
}
