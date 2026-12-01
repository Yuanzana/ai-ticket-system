package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 向量同步任务（表 vector_task）—— 事务性 Outbox。
 *
 * 为什么用 MySQL 而不是消息队列：
 * 知识落库与「待向量化」任务写入可以在同一事务内完成，彻底避免双写丢失；
 * 任务表天然支持重启恢复、重试计数与对账，复杂度远低于引入 MQ。
 *
 * op：UPSERT（新增/更新内容）/ DELETE（清理已删知识的向量）
 */
@Data
@TableName("vector_task")
public class VectorTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long knowledgeId;

    /** UPSERT / DELETE */
    private String op;

    /** 任务创建时的内容摘要，用于判断是否已过期 */
    private String contentHash;

    /** 已尝试次数 */
    private Integer attempts;

    /** 下次可执行时间（指数退避） */
    private LocalDateTime nextRunAt;

    /** 最近一次失败原因 */
    private String lastError;

    private LocalDateTime createTime;
}
