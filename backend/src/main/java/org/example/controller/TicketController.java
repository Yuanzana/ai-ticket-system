package org.example.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.validation.Valid;
import cn.dev33.satoken.annotation.SaCheckPermission;
import org.example.common.AuditLog;
import org.example.common.Result;
import org.example.dto.TicketListItem;
import org.example.dto.TicketResponse;
import org.example.dto.TicketSubmitRequest;
import org.example.dto.TicketUpdateRequest;
import org.example.service.TicketBatchService;
import org.example.service.TicketService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.time.LocalDate;

import java.util.HashMap;
import java.util.Map;

/**
 * 工单接口：提交 / 分页列表 / 详情 / AI 状态 / 状态流转。均需登录。
 */
@RestController
@RequestMapping("/ticket")
public class TicketController {

    @Autowired
    private TicketService ticketService;

    @Autowired
    private TicketBatchService ticketBatchService;

    /**
     * 提交工单。
     * Idempotency-Key 为可选请求头：重复提交相同 key 只会创建一张工单，
     * 前端在每次提交尝试中复用同一个 key 即可安全重试。
     */
    @PostMapping
    @AuditLog(action = "ticket.create", targetType = "ticket", idFromResult = true)
    public Result<TicketResponse> submit(@RequestBody @Valid TicketSubmitRequest req,
                                         @RequestHeader(value = "Idempotency-Key", required = false)
                                         String idempotencyKey) {
        return Result.success(ticketService.submit(req, idempotencyKey));
    }

    /**
     * @deprecated 旧契约（Page 结构），仅保留兼容；新代码统一使用 GET /ticket（{list, total} + 日期范围过滤）。
     */
    @Deprecated
    @GetMapping("/list")
    public Result<Page<TicketListItem>> list(@RequestParam(defaultValue = "1") long page,
                                             @RequestParam(defaultValue = "10") long size,
                                             @RequestParam(required = false) String status) {
        return Result.success(ticketService.list(page, size, status));
    }

    /**
     * 列表兼容别名：前端按课程契约调 GET /ticket，期望 {list, total}。
     * 与 /ticket/list 等价，额外支持 dateFrom / dateTo 创建时间范围过滤。
     */
    @GetMapping
    public Result<Map<String, Object>> listCompat(@RequestParam(defaultValue = "1") long page,
                                                  @RequestParam(defaultValue = "10") long size,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String dateFrom,
                                                  @RequestParam(required = false) String dateTo) {
        Page<TicketListItem> p = ticketService.list(page, size, status, dateFrom, dateTo);
        Map<String, Object> data = new HashMap<>();
        data.put("list", p.getRecords());
        data.put("total", p.getTotal());
        return Result.success(data);
    }

    /**
     * AI 分析进度轮询入口：异步模式下前端每 2s 拉取一次。
     * 只返回 {id, aiStatus, aiError}，到达终态（DONE/FAILED）后前端再调详情接口刷新完整内容，
     * 避免每次轮询都传输描述、建议与两段相似结果 JSON。
     */
    @GetMapping("/{id}/ai-status")
    public Result<Map<String, Object>> aiStatus(@PathVariable Long id) {
        return Result.success(ticketService.aiStatus(id));
    }

    /**
     * 手动重新分析：仅「分析失败 / 已跳过」的工单，提交人或管理员可触发。
     * 对应失败提示「可稍后重新分析」里承诺的能力；重置 ai_attempt 后重新投递。
     */
    @PostMapping("/{id}/ai-retry")
    @AuditLog(action = "ticket.ai_retry", targetType = "ticket", idArg = 0)
    public Result<TicketResponse> retryAi(@PathVariable Long id) {
        return Result.success(ticketService.retryAnalysis(id));
    }

    /** 全文检索（第二阶段）：按相关度返回，数据范围与列表一致。 */
    @GetMapping("/search")
    public Result<Map<String, Object>> search(@RequestParam String q,
                                             @RequestParam(defaultValue = "1") long page,
                                             @RequestParam(defaultValue = "10") long size) {
        Page<TicketListItem> p = ticketService.search(q, page, size);
        Map<String, Object> data = new HashMap<>();
        data.put("list", p.getRecords());
        data.put("total", p.getTotal());
        return Result.success(data);
    }

    /** 批量操作（第二阶段，仅管理员）：逐条返回结果，单条失败不影响其它条目。 */
    @SaCheckPermission("ticket:update")
    @AuditLog(action = "ticket.batch_update", targetType = "ticket")
    @PutMapping("/batch")
    public Result<List<Map<String, Object>>> batch(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Long> ids = ((List<Object>) body.get("ids")).stream()
                .map(o -> Long.valueOf(String.valueOf(o)))
                .collect(java.util.stream.Collectors.toList());
        String status = body.get("status") == null ? null : String.valueOf(body.get("status"));
        Long assigneeId = body.get("assigneeId") == null ? null : Long.valueOf(String.valueOf(body.get("assigneeId")));
        return Result.success(ticketBatchService.batchUpdate(ids, status, assigneeId));
    }

    /** 导出 CSV（第二阶段）：需要 ticket:export 权限；文件名带日期，便于归档。 */
    @SaCheckPermission("ticket:export")
    @AuditLog(action = "ticket.export", targetType = "ticket")
    @GetMapping("/export")
    public ResponseEntity<String> export(@RequestParam(required = false) String status,
                                        @RequestParam(required = false) String dateFrom,
                                        @RequestParam(required = false) String dateTo) {
        String csv = ticketService.exportCsv(status, dateFrom, dateTo);
        String filename = "tickets-" + LocalDate.now() + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/{id}")
    public Result<TicketResponse> detail(@PathVariable Long id) {
        return Result.success(ticketService.detail(id));
    }

    @PutMapping("/{id}")
    @AuditLog(action = "ticket.update", targetType = "ticket", idArg = 0)
    public Result<TicketResponse> update(@PathVariable Long id,
                                        @RequestBody @Valid TicketUpdateRequest req) {
        return Result.success(ticketService.update(id, req));
    }
}
