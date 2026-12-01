package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 运维知识库实体（表 knowledge）。仅在 Service/Mapper 层流转。
 */
@Data
@TableName("knowledge")
public class Knowledge {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 标题 */
    private String title;

    /** 知识内容 */
    private String content;

    /** 分类 */
    private String category;

    /** Milvus 向量 ID（向量化成功后回填） */
    private String vectorId;

    /** 内容摘要：用于对账时判断向量是否与当前内容一致 */
    private String contentHash;

    /** 最后一次向量同步成功时间 */
    private LocalDateTime vectorSyncedAt;

    /** 创建人 ID */
    private Long createdBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
