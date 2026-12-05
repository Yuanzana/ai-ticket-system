package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单附件（第一阶段）。
 *
 * 文件本体落本地卷（app.attachment.dir），库里只存元信息与相对路径：
 * 数据库与文件分离，备份时需要同时备份两者（见 README 运维章节）。
 */
@Data
@TableName("ticket_attachment")
public class TicketAttachment {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long ticketId;

    /** 用户上传时的原始文件名（展示用，下载时回填 Content-Disposition） */
    private String filename;

    private String contentType;

    private Long sizeBytes;

    /** 相对 app.attachment.dir 的路径，形如 2026/12/<uuid>.png */
    private String storagePath;

    private Long uploaderId;

    private LocalDateTime createTime;
}
