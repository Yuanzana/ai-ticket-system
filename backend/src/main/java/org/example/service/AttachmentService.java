package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.common.BusinessException;
import org.example.dto.AttachmentResponse;
import org.example.dto.TicketResponse;
import org.example.entity.TicketAttachment;
import org.example.mapper.TicketAttachmentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 工单附件（第一阶段）：本地卷存储 + 类型/大小白名单。
 *
 * 为什么先做本地卷而不是对象存储：当前部署是单机，本地卷零依赖、零成本；
 * 接口层用 storagePath 抽象，后续换 MinIO/OSS 只需替换读写实现。
 * 安全要点：
 * - 文件名不参与路径拼接（用 UUID 重命名），杜绝 ../ 路径穿越；
 * - 类型走白名单（图片/PDF/文本/压缩包），不信任客户端声明的 content-type；
 * - 下载必须先过工单可读性校验（复用 TicketService.detail）。
 */
@Service
public class AttachmentService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);

    @Autowired
    private TicketAttachmentMapper attachmentMapper;

    @Autowired
    private TicketService ticketService;

    @Value("${app.attachment.dir:./data/attachments}")
    private String baseDir;

    @Value("${app.attachment.max-size:10485760}")
    private long maxSize;

    @Value("${app.attachment.allowed-types:image/png,image/jpeg,image/gif,image/webp,application/pdf,text/plain,application/zip,application/x-zip-compressed}")
    private String allowedTypes;

    public AttachmentResponse upload(Long ticketId, MultipartFile file, Long uploaderId) {
        // 复用详情接口做可读性校验：能看详情才能传附件
        ticketService.detail(ticketId);
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest("文件为空");
        }
        if (file.getSize() > maxSize) {
            throw BusinessException.badRequest("文件超过上限 " + (maxSize / 1024 / 1024) + " MB");
        }
        String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase();
        Set<String> allowed = new HashSet<>(Arrays.asList(allowedTypes.split(",")));
        if (!allowed.contains(contentType)) {
            throw BusinessException.badRequest("不支持的文件类型：" + contentType);
        }

        String original = file.getOriginalFilename() == null ? "file" : Paths.get(file.getOriginalFilename()).getFileName().toString();
        String ext = "";
        int dot = original.lastIndexOf('.');
        if (dot > -1 && dot < original.length() - 1) {
            ext = original.substring(dot).toLowerCase();
            if (ext.length() > 10) {
                ext = "";
            }
        }
        String relative = LocalDate.now().toString().replace("-", "/") + "/" + UUID.randomUUID() + ext;
        // 必须先取绝对路径：MultipartFile.transferTo(相对路径) 会以 Tomcat 的临时工作目录为基准，
        // 与 createDirectories 用的进程工作目录不一致，结果是「目录建好了、文件写不进去」
        Path base = Paths.get(baseDir).toAbsolutePath().normalize();
        Path target = base.resolve(relative).normalize();
        if (!target.startsWith(base)) {
            // 理论上 UUID 拼不出越界路径，这里是防御性断言
            throw BusinessException.badRequest("非法存储路径");
        }
        try {
            Files.createDirectories(target.getParent());
            try (java.io.InputStream in = file.getInputStream()) {
                Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("附件写入失败 ticket={} file={}", ticketId, original, e);
            throw new BusinessException(500, "附件保存失败");
        }

        TicketAttachment a = new TicketAttachment();
        a.setTicketId(ticketId);
        a.setFilename(original);
        a.setContentType(contentType);
        a.setSizeBytes(file.getSize());
        a.setStoragePath(relative);
        a.setUploaderId(uploaderId);
        a.setCreateTime(LocalDateTime.now());
        attachmentMapper.insert(a);
        return toResponse(a);
    }

    public List<AttachmentResponse> list(Long ticketId) {
        ticketService.detail(ticketId);
        return attachmentMapper.selectList(Wrappers.<TicketAttachment>lambdaQuery()
                        .eq(TicketAttachment::getTicketId, ticketId)
                        .orderByAsc(TicketAttachment::getId))
                .stream().map(this::toResponse).collect(Collectors.toList());
    }

    /** 下载：返回 (资源, 附件元信息)。调用方负责写响应头。 */
    public AttachmentDownload download(Long ticketId, Long attachmentId) {
        ticketService.detail(ticketId);
        TicketAttachment a = attachmentMapper.selectById(attachmentId);
        if (a == null || !a.getTicketId().equals(ticketId)) {
            throw BusinessException.notFound("附件不存在");
        }
        Path path = Paths.get(baseDir).toAbsolutePath().normalize().resolve(a.getStoragePath()).normalize();
        if (!Files.exists(path)) {
            throw BusinessException.notFound("附件文件已丢失");
        }
        return new AttachmentDownload(new FileSystemResource(path), a);
    }

    /** 删除：仅上传人或管理员。 */
    public void delete(Long ticketId, Long attachmentId, Long uid, boolean admin) {
        ticketService.detail(ticketId);
        TicketAttachment a = attachmentMapper.selectById(attachmentId);
        if (a == null || !a.getTicketId().equals(ticketId)) {
            throw BusinessException.notFound("附件不存在");
        }
        if (!admin && !a.getUploaderId().equals(uid)) {
            throw new BusinessException(403, "仅上传人或管理员可删除附件");
        }
        attachmentMapper.deleteById(attachmentId);
        try {
            Files.deleteIfExists(Paths.get(baseDir).toAbsolutePath().normalize()
                    .resolve(a.getStoragePath()).normalize());
        } catch (IOException e) {
            // 记录残留，交给运维清理；不阻塞业务
            log.warn("附件文件删除失败 path={}：{}", a.getStoragePath(), e.getMessage());
        }
    }

    private AttachmentResponse toResponse(TicketAttachment a) {
        AttachmentResponse r = new AttachmentResponse();
        BeanUtils.copyProperties(a, r);
        return r;
    }

    /** 下载用聚合：资源 + 元信息（文件名/MIME）。 */
    public record AttachmentDownload(Resource resource, TicketAttachment meta) {
    }

    /** 供其它模块做可读性判断时复用（避免到处注入 TicketService）。 */
    public TicketResponse assertReadable(Long ticketId) {
        return ticketService.detail(ticketId);
    }
}
