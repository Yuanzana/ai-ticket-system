package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.example.entity.AuditLog;
import org.example.mapper.AuditLogMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** 操作审计落库与查询（第二阶段）。 */
@Service
public class AuditService {

    @Autowired
    private AuditLogMapper auditLogMapper;

    public void record(Long actorId, String actorName, String action, String targetType,
                       String targetId, boolean success, String ip, String detail) {
        AuditLog row = new AuditLog();
        row.setActorId(actorId);
        row.setActorName(actorName);
        row.setAction(action);
        row.setTargetType(targetType);
        row.setTargetId(targetId);
        row.setResult(success ? "SUCCESS" : "FAIL");
        row.setIp(ip);
        row.setDetail(detail == null ? null : (detail.length() > 2000 ? detail.substring(0, 2000) : detail));
        row.setCreateTime(LocalDateTime.now());
        auditLogMapper.insert(row);
    }

    /** 管理端查询：按操作人 / 动作 / 结果 / 时间范围过滤。 */
    public Page<AuditLog> query(String actor, String action, String result,
                                LocalDateTime from, LocalDateTime to, long page, long size) {
        long safePage = Math.max(page, 1L);
        long safeSize = Math.min(Math.max(size, 1L), 100L);
        return auditLogMapper.selectPage(new Page<>(safePage, safeSize),
                Wrappers.<AuditLog>lambdaQuery()
                        .like(actor != null && !actor.isBlank(), AuditLog::getActorName, actor)
                        .eq(action != null && !action.isBlank(), AuditLog::getAction, action)
                        .eq(result != null && !result.isBlank(), AuditLog::getResult, result)
                        .ge(from != null, AuditLog::getCreateTime, from)
                        .le(to != null, AuditLog::getCreateTime, to)
                        .orderByDesc(AuditLog::getId));
    }
}
