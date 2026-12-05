package org.example.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * Alertmanager Webhook 载荷（只取用到的字段）。
 *
 * 文档：https://prometheus.io/docs/alerting/latest/configuration/#webhook_config
 * 之所以自己定义 DTO 而不是收 Map：字段名固定后，Alertmanager 升级带来的结构变化会在反序列化阶段暴露，
 * 而不是悄悄变成「建单内容为空」。
 */
@Data
public class AlertWebhookRequest {

    /** firing / resolved */
    private String status;

    private List<Alert> alerts;

    @Data
    public static class Alert {

        /** firing / resolved */
        private String status;

        private Map<String, String> labels;

        private Map<String, String> annotations;

        /** Alertmanager 生成的告警指纹，用作建单幂等键 */
        private String fingerprint;

        private String startsAt;
    }
}
