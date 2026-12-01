package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.example.common.BusinessException;
import org.example.common.HashUtil;
import org.example.common.UserContext;
import org.example.dto.KnowledgeRequest;
import org.example.dto.KnowledgeResponse;
import org.example.entity.Knowledge;
import org.example.mapper.KnowledgeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 知识库业务（管理员）：增删改查 + 向量化任务投递（事务性 Outbox）。
 *
 * 一致性策略：
 * 1. 写接口只做「落库 + 写 vector_task」，两步在同一事务内，任一失败整体回滚；
 *    接口立即返回，vectorId 为空表示「向量化中」，由 VectorTaskWorker（每 5 秒）完成后回填；
 * 2. 不在请求线程里同步等 Agent：20000 字内容的编码 + HTTP 最长可达 60s，
 *    不应让管理员的保存请求阻塞在那里；
 * 3. content_hash 表示「已成功向量化的内容摘要」，只在 Worker 成功时写入；
 *    对账据此判断向量是否落后于当前内容（见 KnowledgeReconcileService）。
 */
@Service
public class KnowledgeService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeService.class);

    private static final String OP_UPSERT = "UPSERT";
    private static final String OP_DELETE = "DELETE";

    @Autowired
    private KnowledgeMapper knowledgeMapper;

    @Autowired
    private UserContext userContext;

    @Autowired
    private VectorTaskService vectorTaskService;

    /** 新增知识：落库 + 入队，同一事务；返回时 vectorId 为空表示向量化中 */
    @Transactional
    public KnowledgeResponse create(KnowledgeRequest req) {
        Knowledge k = new Knowledge();
        k.setTitle(req.getTitle());
        k.setContent(req.getContent());
        k.setCategory(req.getCategory());
        k.setCreatedBy(userContext.getCurrentUserId());
        k.setCreateTime(LocalDateTime.now());
        k.setUpdateTime(LocalDateTime.now());
        knowledgeMapper.insert(k);

        String hash = contentHash(req.getTitle(), req.getContent());
        vectorTaskService.enqueue(k.getId(), OP_UPSERT, hash);
        return toResponse(k);
    }

    public Page<KnowledgeResponse> list(long page, long size) {
        long safePage = Math.max(page, 1L);
        // 上限与工单列表对齐（100），避免两处分页口径不一致
        long safeSize = Math.min(Math.max(size, 1L), 100L);
        Page<Knowledge> result = knowledgeMapper.selectPage(new Page<>(safePage, safeSize),
                Wrappers.<Knowledge>lambdaQuery().orderByDesc(Knowledge::getCreateTime));
        Page<KnowledgeResponse> rp = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        List<KnowledgeResponse> records = result.getRecords().stream().map(this::toResponse).collect(Collectors.toList());
        rp.setRecords(records);
        return rp;
    }

    public KnowledgeResponse detail(Long id) {
        Knowledge k = knowledgeMapper.selectById(id);
        if (k == null) {
            throw BusinessException.notFound("知识不存在");
        }
        return toResponse(k);
    }

    /** 更新知识：内容变化后入队重新向量化；content_hash 保持为「上次成功向量化的摘要」 */
    @Transactional
    public KnowledgeResponse update(Long id, KnowledgeRequest req) {
        Knowledge k = knowledgeMapper.selectById(id);
        if (k == null) {
            throw BusinessException.notFound("知识不存在");
        }
        k.setTitle(req.getTitle());
        k.setContent(req.getContent());
        k.setCategory(req.getCategory());
        k.setUpdateTime(LocalDateTime.now());
        knowledgeMapper.updateById(k);

        String hash = contentHash(req.getTitle(), req.getContent());
        vectorTaskService.enqueue(k.getId(), OP_UPSERT, hash);
        return toResponse(k);
    }

    /** 删除知识：落库删除 + 向量清理任务同一事务；向量由 Worker 在数秒内清理 */
    @Transactional
    public void delete(Long id) {
        int rows = knowledgeMapper.deleteById(id);
        if (rows == 0) {
            throw BusinessException.notFound("知识不存在");
        }
        vectorTaskService.enqueue(id, OP_DELETE, null);
        log.info("知识 {} 已删除，向量清理任务已入队", id);
    }

    private String contentHash(String title, String content) {
        // 与 VectorTaskWorker 共用同一处实现：两边算法一旦不一致，对账会永远判定「向量落后」
        return HashUtil.knowledgeContentHash(title, content);
    }

    private KnowledgeResponse toResponse(Knowledge k) {
        KnowledgeResponse resp = new KnowledgeResponse();
        BeanUtils.copyProperties(k, resp);
        return resp;
    }
}
