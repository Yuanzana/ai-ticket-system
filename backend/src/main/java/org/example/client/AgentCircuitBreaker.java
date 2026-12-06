package org.example.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

    /**
     * 半开探测结果的等待上限：超过它就认为探测请求「失联」，释放探测名额允许再试一次。
     * 必须大于最长读超时（对话 120s），否则一个正常的慢探测会被误判为失联并放行下一个，
     * 反而把并发重新放进来。
     */
    private static final long PROBE_TIMEOUT_MILLIS = 130_000L;

    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private volatile long openUntil = 0L;

    /** 半开期是否已有探测请求在途（CAS 抢占，保证只放行一个） */
    private final AtomicBoolean probeInFlight = new AtomicBoolean(false);

    /** 当前探测请求的发出时间，用于判断探测是否失联 */
    private final AtomicLong probeStartedAt = new AtomicLong(0L);

    /** 是否允许本次调用（熔断打开期间返回 false）。会占用半开探测名额。 */
    public boolean allowRequest() {
        return allowRequest(true);
    }

    /**
     * 是否允许本次调用。
     *
     * @param countFailure 该调用失败时是否计入熔断。旁路只读请求（如查对话历史）传 false：
     *                     它们既不该把熔断器打开，也不该占用半开期唯一的探测名额
     *                     —— 否则一次历史查询会把真正的探测请求挡在门外。
     */
    public boolean allowRequest(boolean countFailure) {
        long until = openUntil;
        if (until == 0L) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now < until) {
            return false;
        }
        if (!countFailure) {
            return true;
        }
        // 半开：只放行一个探测请求。
        // 旧实现窗口一过就放行全部请求 —— Agent 持续不可用时，N 个并发请求会同时等满
        // 60s/120s 读超时，把 Tomcat 工作线程占满，正是这个熔断器本来要防的级联故障。
        if (probeInFlight.get()) {
            long started = probeStartedAt.get();
            if (started > 0L && now - started < PROBE_TIMEOUT_MILLIS) {
                return false;
            }
            // 探测失联：释放名额，允许再试一次
            probeInFlight.set(false);
        }
        if (!probeInFlight.compareAndSet(false, true)) {
            return false;
        }
        probeStartedAt.set(now);
        return true;
    }

    public void recordSuccess() {
        recordSuccess(true);
    }

    /**
     * 记录成功。旁路请求（countFailure=false）不能改变熔断状态，
     * 否则一次历史查询成功就会绕过半开探测、提前放行全部对话请求。
     */
    public void recordSuccess(boolean countFailure) {
        if (!countFailure) {
            return;
        }
        if (consecutiveFailures.getAndSet(0) >= FAILURE_THRESHOLD) {
            log.info("Agent 探测成功，熔断已闭合");
        }
        openUntil = 0L;
        probeInFlight.set(false);
        probeStartedAt.set(0L);
    }

    /** 4xx 表示调用方问题：不计失败，但必须释放半开探测名额。 */
    public void recordRejected() {
        probeInFlight.set(false);
        probeStartedAt.set(0L);
    }

    public void recordFailure() {
        probeInFlight.set(false);
        probeStartedAt.set(0L);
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
