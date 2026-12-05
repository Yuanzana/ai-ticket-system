package org.example.controller;

import org.example.common.Result;
import org.example.dto.AiResultRequest;
import org.example.dto.AlertWebhookRequest;
import org.example.service.AlertIngestService;
import org.example.service.TicketService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部回调接口：仅供 Agent Worker 使用。
 *
 * 鉴权：不走用户 JWT，由 InternalTokenInterceptor 校验服务间内部令牌（X-Internal-Token），
 * 与用户账号体系完全隔离——Agent 不再需要持有用户体系的签名密钥。
 */
@RestController
@RequestMapping("/internal")
public class InternalController {

    @Autowired
    private TicketService ticketService;

    @Autowired
    private AlertIngestService alertIngestService;

    /**
     * Agent Worker 回调：RUNNING / DONE / FAILED / SKIPPED 直接回填；RETRY 由后端做重试编排。
     */
    @PostMapping("/ticket/{id}/ai-result")
    public Result<Void> aiResult(@PathVariable Long id, @RequestBody AiResultRequest req) {
        ticketService.applyAiResult(id, req);
        return Result.success();
    }

    /**
     * Alertmanager Webhook：告警自动建单（第一阶段）。
     * 幂等靠告警指纹，重复推送不会刷单；返回 created/skipped 便于验收断言。
     */
    @PostMapping("/alerts")
    public Result<java.util.Map<String, Integer>> alerts(@RequestBody AlertWebhookRequest req) {
        return Result.success(alertIngestService.ingest(req));
    }
}
