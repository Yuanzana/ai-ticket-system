package org.example.controller;

import org.example.common.AuditLog;
import org.example.common.Result;
import org.example.common.UserContext;
import org.example.dto.AttachmentResponse;
import org.example.service.AttachmentService;
import org.example.service.TicketUpdatePolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 工单附件（第一阶段）。
 *
 * 权限：读（列表/下载）复用工单可读性校验；上传对可读用户开放；删除限上传人或管理员。
 */
@RestController
@RequestMapping("/ticket/{ticketId}/attachments")
public class AttachmentController {

    @Autowired
    private AttachmentService attachmentService;

    @Autowired
    private UserContext userContext;

    @PostMapping
    @AuditLog(action = "attachment.upload", targetType = "ticket", idArg = 0)
    public Result<AttachmentResponse> upload(@PathVariable Long ticketId,
                                            @RequestParam("file") MultipartFile file) {
        return Result.success(attachmentService.upload(ticketId, file, userContext.getCurrentUserId()));
    }

    @GetMapping
    public Result<List<AttachmentResponse>> list(@PathVariable Long ticketId) {
        return Result.success(attachmentService.list(ticketId));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable Long ticketId, @PathVariable Long id) {
        AttachmentService.AttachmentDownload d = attachmentService.download(ticketId, id);
        // 文件名可能含中文，必须用 filename* (RFC 5987)，否则浏览器乱码
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(d.meta().getFilename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                // 禁止浏览器嗅探内容类型：即使文件被伪装成图片，也不允许按 HTML/脚本解析
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(
                        d.meta().getContentType() == null ? "application/octet-stream" : d.meta().getContentType()))
                .body(d.resource());
    }

    @DeleteMapping("/{id}")
    @AuditLog(action = "attachment.delete", targetType = "ticket", idArg = 0)
    public Result<Void> delete(@PathVariable Long ticketId, @PathVariable Long id) {
        attachmentService.delete(ticketId, id, userContext.getCurrentUserId(),
                TicketUpdatePolicy.isAdmin(userContext.getCurrentRole()));
        return Result.success();
    }
}
