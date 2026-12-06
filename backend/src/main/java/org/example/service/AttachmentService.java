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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
 * - 类型走白名单（图片/PDF/文本/压缩包），**并且**用魔数校验真实内容：
 *   MultipartFile.getContentType() 是客户端自己填的，声明 image/png 的 .exe 也能落盘，
 *   所以必须再核对文件头字节与扩展名；
 * - 下载必须先过工单可读性校验（复用 TicketService.detail），并强制 attachment 附件下载 + nosniff。
 */
@Service
public class AttachmentService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);

    /** 文件头嗅探长度：足够覆盖所有白名单类型的魔数与文本判空 */
    private static final int SNIFF_BYTES = 8192;

    /** 各类型允许的扩展名（缺扩展名时放行，存储名退化为纯 UUID，同样安全） */
    private static final Map<String, Set<String>> ALLOWED_EXT = Map.of(
            "image/png", Set.of(".png"),
            "image/jpeg", Set.of(".jpg", ".jpeg"),
            "image/gif", Set.of(".gif"),
            "image/webp", Set.of(".webp"),
            "application/pdf", Set.of(".pdf"),
            "text/plain", Set.of(".txt", ".log", ".md", ".csv", ".json", ".xml",
                    ".yaml", ".yml", ".ini", ".conf", ".text"),
            "application/zip", Set.of(".zip"),
            "application/x-zip-compressed", Set.of(".zip"));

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
        // 扩展名必须与声明类型匹配：否则「声明 image/png 的 evil.exe」会落盘成 <uuid>.exe
        if (!ext.isEmpty() && !ALLOWED_EXT.getOrDefault(contentType, Set.of()).contains(ext)) {
            throw BusinessException.badRequest("文件扩展名 " + ext + " 与声明的类型 " + contentType + " 不匹配");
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
        try (java.io.InputStream in = file.getInputStream()) {
            // 先读文件头做魔数校验，通过后再落盘：避免「先写后校验」留下可被下载的伪装文件
            byte[] head = in.readNBytes(SNIFF_BYTES);
            if (!magicMatches(contentType, head)) {
                throw BusinessException.badRequest("文件内容与声明的类型不符：" + contentType);
            }
            Files.createDirectories(target.getParent());
            try (java.io.OutputStream out = Files.newOutputStream(target)) {
                out.write(head);
                in.transferTo(out);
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
        try {
            attachmentMapper.insert(a);
        } catch (RuntimeException e) {
            // DB 落库失败时清理已写入的文件，避免形成无法下载的孤儿附件。
            try {
                Files.deleteIfExists(target);
            } catch (IOException cleanupError) {
                e.addSuppressed(cleanupError);
                log.warn("附件 DB 落库失败后文件清理失败 path={}：{}", relative, cleanupError.getMessage());
            }
            throw e;
        }
        return toResponse(a);
    }

    /**
     * 文件头魔数校验：客户端声明的 content-type 不可信，必须核对真实字节。
     * 白名单外的类型一律拒绝（调用方已先做过 content-type 白名单过滤，这里是第二道）。
     */
    private static boolean magicMatches(String contentType, byte[] head) {
        if (head == null || head.length == 0) {
            return false;
        }
        switch (contentType) {
            case "image/png":
                return startsWith(head, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
            case "image/jpeg":
                return startsWith(head, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
            case "image/gif":
                return startsWith(head, ascii("GIF8"));
            case "image/webp":
                // RIFF....WEBP：前 4 字节与第 8~11 字节都要核对
                return head.length >= 12 && startsWith(head, ascii("RIFF"))
                        && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P';
            case "application/pdf":
                return startsWith(head, ascii("%PDF-"));
            case "application/zip":
            case "application/x-zip-compressed":
                // PK\x03\x04 / PK\x05\x06 / PK\x07\x08，统一看前两字节
                return (head[0] & 0xFF) == 0x50 && (head[1] & 0xFF) == 0x4B;
            case "text/plain":
                // 文本没有魔数：要求文件头不含 NUL 字节，排除「把二进制伪装成 text/plain」
                for (byte b : head) {
                    if (b == 0) {
                        return false;
                    }
                }
                return true;
            default:
                return false;
        }
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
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
