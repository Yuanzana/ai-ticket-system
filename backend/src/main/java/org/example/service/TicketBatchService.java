package org.example.service;

import org.example.common.BusinessException;
import org.example.common.UserContext;
import org.example.dto.TicketUpdateRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工单批量操作（第二阶段，仅管理员）。
 *
 * 为什么单独成类：批量逐条复用 {@link TicketService#update}，而 update 标注了 {@code @Transactional}。
 * Spring 的事务通过 AOP 代理生效，如果批量方法写在 TicketService 内部并用 {@code this.update(...)} 自调用，
 * 调用不经过代理，事务注解会完全失效 —— 每条工单的「状态更新 + ticket_log 流水 + 缓存删除 + 通知」
 * 就不在同一个事务里，ticket_log 插入失败时状态已经提交，业务留痕断裂。
 *
 * 拆到独立 Bean 后，{@code ticketService.update(...)} 是跨 Bean 调用，会经过代理，
 * 每条工单各自成为一个事务：这正是「单条失败不影响其它条目」所需要的边界。
 *
 * 注意：本方法自身故意不加 {@code @Transactional} —— 否则任一条失败会回滚整批，
 * 与「逐条返回结果」的契约相悖。
 */
@Service
public class TicketBatchService {

    /** 单次批量上限：避免一个请求把整库改一遍 */
    private static final int MAX_BATCH = 200;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private UserContext userContext;

    /**
     * 逐条复用 update()，因此状态机、乐观锁、字段级权限、审计、通知与单条操作完全一致；
     * 单条失败不影响其它条目，逐条返回结果供前端提示。
     */
    public List<Map<String, Object>> batchUpdate(List<Long> ids, String status, Long assigneeId) {
        if (!TicketUpdatePolicy.isAdmin(userContext.getCurrentRole())) {
            throw new BusinessException(403, "仅管理员可批量操作");
        }
        if (ids == null || ids.isEmpty()) {
            throw BusinessException.badRequest("未选择工单");
        }
        if (ids.size() > MAX_BATCH) {
            throw BusinessException.badRequest("单次最多批量处理 " + MAX_BATCH + " 条");
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (Long id : ids) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", id);
            try {
                TicketUpdateRequest req = new TicketUpdateRequest();
                req.setStatus(status);
                req.setAssigneeId(assigneeId);
                // 跨 Bean 调用 → 走代理 → update 上的 @Transactional 生效，单条独立事务
                ticketService.update(id, req);
                row.put("success", true);
            } catch (BusinessException e) {
                row.put("success", false);
                row.put("message", e.getMessage());
            } catch (Exception e) {
                row.put("success", false);
                row.put("message", "处理失败");
            }
            results.add(row);
        }
        return results;
    }
}
