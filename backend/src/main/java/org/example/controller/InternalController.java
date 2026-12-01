package org.example.controller;

import org.example.common.Result;
import org.example.dto.AiResultRequest;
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

    /**
     * Agent Worker 回调：RUNNING / DONE / FAILED / SKIPPED 直接回填；RETRY 由后端做重试编排。
     */
    @PostMapping("/ticket/{id}/ai-result")
    public Result<Void> aiResult(@PathVariable Long id, @RequestBody AiResultRequest req) {
        ticketService.applyAiResult(id, req);
        return Result.success();
    }
}
