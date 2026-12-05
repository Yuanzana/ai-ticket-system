package org.example.service;

import org.example.dto.AlertWebhookRequest;
import org.example.entity.Ticket;
import org.example.entity.User;
import org.example.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/**
 * 告警 → 工单（第一阶段）。
 *
 * 接收 Alertmanager Webhook，按告警指纹幂等建单：
 * - firing 且没有未关闭的同指纹工单 → 新建（source=ALERT）；
 * - firing 但已有未关闭工单 → 跳过（告警抖动/重复推送不刷单）；
 * - resolved → 不建单（第一阶段不做「告警恢复自动关单」，避免误关人工工单）。
 */
@Service
public class AlertIngestService {

    private static final Logger log = LoggerFactory.getLogger(AlertIngestService.class);

    @Autowired
    private TicketService ticketService;

    @Autowired
    private UserMapper userMapper;

    /** 告警工单的提交人：系统账号 ID（默认 1，即种子管理员） */
    @Value("${app.alert.system-user-id:1}")
    private Long systemUserId;

    /** 返回 {created, skipped} 便于调用方与验收脚本断言。 */
    public Map<String, Integer> ingest(AlertWebhookRequest req) {
        int created = 0;
        int skipped = 0;
        if (req == null || req.getAlerts() == null || req.getAlerts().isEmpty()) {
            return result(0, 0);
        }
        for (AlertWebhookRequest.Alert alert : req.getAlerts()) {
            if (alert == null || !"firing".equalsIgnoreCase(alert.getStatus())) {
                skipped++;
                continue;
            }
            String key = fingerprintOf(alert);
            if (key == null) {
                skipped++;
                continue;
            }
            String title = firstNonBlank(
                    alert.getAnnotations() == null ? null : alert.getAnnotations().get("summary"),
                    alert.getLabels() == null ? null : alert.getLabels().get("alertname"),
                    "监控告警");
            String description = buildDescription(alert);
            String priority = mapPriority(alert.getLabels() == null ? null : alert.getLabels().get("severity"));
            try {
                Ticket t = ticketService.createFromAlert(title, description, priority, key, resolveSystemUser());
                if (t == null) {
                    skipped++;
                } else {
                    created++;
                    log.info("告警建单 ticket={} key={} priority={}", t.getId(), key, t.getPriority());
                }
            } catch (Exception e) {
                // 单条告警失败不影响其它告警；Alertmanager 会按 retry 策略重推
                log.error("告警建单失败 key={}：{}", key, e.getMessage());
                skipped++;
            }
        }
        return result(created, skipped);
    }

    /** 系统账号不存在时回退到任意管理员，避免外键层面失败（工单表没有外键，但语义上要成立）。 */
    private Long resolveSystemUser() {
        User u = userMapper.selectById(systemUserId);
        if (u != null) {
            return systemUserId;
        }
        User admin = userMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<User>()
                .eq("role", "admin").last("LIMIT 1"));
        return admin != null ? admin.getId() : systemUserId;
    }

    /** 指纹优先用 Alertmanager 提供的；没有则用 labels 拼一个稳定键。 */
    private String fingerprintOf(AlertWebhookRequest.Alert alert) {
        if (alert.getFingerprint() != null && !alert.getFingerprint().isBlank()) {
            return "alert:" + alert.getFingerprint();
        }
        if (alert.getLabels() == null || alert.getLabels().isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("alert:");
        alert.getLabels().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> sb.append(e.getKey()).append('=').append(e.getValue()).append(';'));
        return sb.toString();
    }

    private String buildDescription(AlertWebhookRequest.Alert alert) {
        StringBuilder sb = new StringBuilder();
        if (alert.getAnnotations() != null) {
            String desc = alert.getAnnotations().get("description");
            if (desc != null && !desc.isBlank()) {
                sb.append(desc).append("\n\n");
            }
        }
        sb.append("告警标签：\n");
        if (alert.getLabels() != null) {
            alert.getLabels().forEach((k, v) -> sb.append("- ").append(k).append(": ").append(v).append('\n'));
        }
        if (alert.getStartsAt() != null) {
            sb.append("\n开始时间：").append(alert.getStartsAt());
        }
        return sb.toString();
    }

    /** severity → 工单优先级：critical/紧急 → URGENT，warning → HIGH，其余 MEDIUM。 */
    private String mapPriority(String severity) {
        if (severity == null) {
            return "MEDIUM";
        }
        String s = severity.toLowerCase();
        if (s.contains("critical") || s.contains("fatal") || s.contains("page")) {
            return "URGENT";
        }
        if (s.contains("warn") || s.contains("error")) {
            return "HIGH";
        }
        return "MEDIUM";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "监控告警";
    }

    private static Map<String, Integer> result(int created, int skipped) {
        Map<String, Integer> m = new HashMap<>();
        m.put("created", created);
        m.put("skipped", skipped);
        return m;
    }
}
