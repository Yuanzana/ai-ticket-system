package org.example.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.validation.Valid;
import org.example.common.AuditLog;
import org.example.common.Result;
import org.example.dto.KnowledgeRequest;
import org.example.dto.KnowledgeResponse;
import org.example.dto.ReconcileResult;
import org.example.service.KnowledgeReconcileService;
import org.example.service.KnowledgeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * 知识库接口：查询需登录，增/改/删需管理员角色。
 */
@RestController
@RequestMapping("/knowledge")
public class KnowledgeController {

    @Autowired
    private KnowledgeService knowledgeService;

    @Autowired
    private KnowledgeReconcileService reconcileService;

    @PostMapping
    @SaCheckRole("admin")
    @AuditLog(action = "knowledge.create", targetType = "knowledge", idFromResult = true)
    public Result<KnowledgeResponse> create(@RequestBody @Valid KnowledgeRequest req) {
        return Result.success(knowledgeService.create(req));
    }

    @GetMapping("/list")
    public Result<Page<KnowledgeResponse>> list(@RequestParam(defaultValue = "1") long page,
                                                @RequestParam(defaultValue = "10") long size) {
        return Result.success(knowledgeService.list(page, size));
    }

    /**
     * 列表兼容别名：前端按课程契约调 GET /knowledge，期望数组或 {list}。
     * 知识库体量小，一次返回前 500 条，前端不分页。
     */
    @GetMapping
    public Result<Map<String, Object>> listCompat() {
        Page<KnowledgeResponse> p = knowledgeService.list(1, 500);
        Map<String, Object> data = new HashMap<>();
        data.put("list", p.getRecords());
        data.put("total", p.getTotal());
        return Result.success(data);
    }

    /**
     * 手动触发向量对账：扫描 DB 中缺失/过期的向量并生成补偿任务。
     * 每日 02:00 也会自动执行一次。
     */
    @PostMapping("/reconcile")
    @SaCheckRole("admin")
    @AuditLog(action = "knowledge.reconcile", targetType = "knowledge")
    public Result<ReconcileResult> reconcile() {
        return Result.success(reconcileService.reconcile());
    }

    @GetMapping("/{id}")
    public Result<KnowledgeResponse> detail(@PathVariable Long id) {
        return Result.success(knowledgeService.detail(id));
    }

    @PutMapping("/{id}")
    @SaCheckRole("admin")
    @AuditLog(action = "knowledge.update", targetType = "knowledge", idArg = 0)
    public Result<KnowledgeResponse> update(@PathVariable Long id, @RequestBody @Valid KnowledgeRequest req) {
        return Result.success(knowledgeService.update(id, req));
    }

    @DeleteMapping("/{id}")
    @SaCheckRole("admin")
    @AuditLog(action = "knowledge.delete", targetType = "knowledge", idArg = 0)
    public Result<Void> delete(@PathVariable Long id) {
        knowledgeService.delete(id);
        return Result.success();
    }
}