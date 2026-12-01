package org.example.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

/**
 * Agent 可用性探测（Actuator /actuator/health 中的 agent 组件）。
 *
 * Agent 缺席是设计内的降级场景（工单照常提交），因此不可达时上报 UNKNOWN 而不是 DOWN，
 * 避免「Agent 没启动」把整个后端的健康状态拉成 DOWN 触发编排误重启。
 * 使用独立的 2 秒短超时客户端，防止 Agent 假死时拖住健康检查。
 */
@Component
public class AgentHealthIndicator implements HealthIndicator {

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public AgentHealthIndicator(@Value("${agent.base-url:http://localhost:8000}") String baseUrl) {
        this.baseUrl = baseUrl;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(2_000);
        this.restTemplate = new RestTemplate(factory);
    }

    @Override
    public Health health() {
        try {
            ResponseEntity<Map> resp = restTemplate.getForEntity(baseUrl + "/health", Map.class);
            if (resp.getStatusCode().is2xxSuccessful()) {
                return Health.up().withDetail("agent", resp.getBody()).build();
            }
            return Health.unknown().withDetail("agent", "http " + resp.getStatusCode().value()).build();
        } catch (Exception e) {
            return Health.unknown().withDetail("agent", "unreachable: " + e.getClass().getSimpleName()).build();
        }
    }
}
