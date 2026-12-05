package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.entity.Ticket;
import org.example.entity.User;
import org.example.mapper.TicketMapper;
import org.example.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * SLA（第一阶段）：按优先级给出解决时限，超时后标记并通知。
 *
 * 口径说明：
 * - 只做「解决时限」不做「响应时限」：响应时限需要记录首次处理动作，
 *   而当前流转只有状态机，缺少可靠的「首次响应」事件，第一阶段不引入新状态。
 * - 超时只标记 + 通知，不自动改状态、不自动指派：超时是管理信号，
 *   自动化升级（改优先级/转派）留到后续阶段，避免误动作。
 * - 扫描用条件更新（sla_breached = 0）保证幂等：多实例同时扫到也只有一个生效。
 */
@Service
public class SlaService {

    private static final Logger log = LoggerFactory.getLogger(SlaService.class);

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private NotificationService notificationService;

    @Value("${app.sla.urgent-minutes:240}")
    private int urgentMinutes;

    @Value("${app.sla.high-minutes:720}")
    private int highMinutes;

    @Value("${app.sla.medium-minutes:1440}")
    private int mediumMinutes;

    @Value("${app.sla.low-minutes:2880}")
    private int lowMinutes;

    /** 按优先级返回解决时限（分钟）。未知优先级按 MEDIUM 兜底。 */
    public int resolveMinutes(String priority) {
        if (priority == null) {
            return mediumMinutes;
        }
        return switch (priority.toUpperCase()) {
            case "URGENT" -> urgentMinutes;
            case "HIGH" -> highMinutes;
            case "LOW" -> lowMinutes;
            default -> mediumMinutes;
        };
    }

    /** 从 from 起算的解决时限。 */
    public LocalDateTime computeDue(LocalDateTime from, String priority) {
        return from.plusMinutes(resolveMinutes(priority));
    }

    /** 每分钟扫描一次超时工单：标记 + 通知提交人与管理员。 */
    @Scheduled(fixedDelayString = "${app.sla.scan-interval-ms:60000}",
            initialDelayString = "${app.sla.initial-delay-ms:30000}")
    public void scanBreaches() {
        LocalDateTime now = LocalDateTime.now();
        List<Ticket> overdue = ticketMapper.selectList(Wrappers.<Ticket>lambdaQuery()
                .select(Ticket::getId, Ticket::getTitle, Ticket::getSubmitterId, Ticket::getPriority)
                .eq(Ticket::getSlaBreached, 0)
                .isNotNull(Ticket::getSlaDueAt)
                .lt(Ticket::getSlaDueAt, now)
                .notIn(Ticket::getStatus, "RESOLVED", "CLOSED")
                .last("LIMIT 50"));
        if (overdue.isEmpty()) {
            return;
        }
        for (Ticket t : overdue) {
            int rows = ticketMapper.update(null, Wrappers.<Ticket>lambdaUpdate()
                    .eq(Ticket::getId, t.getId())
                    .eq(Ticket::getSlaBreached, 0)
                    .set(Ticket::getSlaBreached, 1));
            if (rows == 0) {
                continue;
            }
            String title = "工单 #" + t.getId() + " 已超过解决时限";
            String content = "「" + t.getTitle() + "」优先级 " + t.getPriority() + "，已超出 SLA，请尽快处理。";
            // 提交人本身可能就是管理员：用 Set 去重，否则同一个人会收到两条一模一样的通知
            java.util.Set<Long> targets = new java.util.LinkedHashSet<>();
            targets.add(t.getSubmitterId());
            targets.addAll(adminIds());
            notificationService.notifyAll(new java.util.ArrayList<>(targets), t.getId(),
                    "SLA_BREACHED", title, content);
            log.warn("工单 {} SLA 超时（priority={}）", t.getId(), t.getPriority());
        }
    }

    private List<Long> adminIds() {
        return userMapper.selectList(Wrappers.<User>lambdaQuery()
                        .select(User::getId)
                        .eq(User::getRole, "admin"))
                .stream()
                .map(User::getId)
                .collect(Collectors.toList());
    }
}
