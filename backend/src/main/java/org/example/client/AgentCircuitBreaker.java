package org.example.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 极简熔断器（零依赖，单机）。
 *
 * 背景：Agent 是外部依赖，LLM 长尾时单次调用可能占满后端 Tomcat 工作线程，
 * 进而拖垮登录等与 AI 无关的接口（级联故障）。
 * 策略：连续失败 3 次后打开 30 秒，期间直接快速失败（上层走既有降级逻辑），
 * 30 秒后放行请求做半开探测，成功一次即闭合。
 *
 * 说明：这是单实例状态；多实例部署时应替换为 Resilience4j 或 Sentinel（见优化清单 F6）。
 */
@Component
public class AgentCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(AgentCircuitBreaker.class);

    private static final int FAILURE_THRESHOLD = 3;
    private static final long OPEN_MILLIS = 30_000L;

    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private volatile long openUntil = 0L;

    /** 是否允许本次调用（熔断打开期间返回 false）。 */
    public boolean allowRequest() {
        long until = openUntil;
        return until == 0L || System.currentTimeMillis() >= until;
    }

    public void recordSuccess() {
        if (consecutiveFailures.getAndSet(0) >= FAILURE_THRESHOLD) {
            log.info("Agent 探测成功，熔断已闭合");
        }
        openUntil = 0L;
    }

    public void recordFailure() {
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= FAILURE_THRESHOLD) {
            openUntil = System.currentTimeMillis() + OPEN_MILLIS;
            log.warn("Agent 连续失败 {} 次，熔断 {} 秒，期间所有 Agent 调用直接降级",
                    failures, OPEN_MILLIS / 1000);
        }
    }

    public boolean isOpen() {
        long until = openUntil;
        return until != 0L && System.currentTimeMillis() < until;
    }
}
