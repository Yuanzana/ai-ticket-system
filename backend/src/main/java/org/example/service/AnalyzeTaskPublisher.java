package org.example.service;

import org.example.common.cache.CacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * AI 分析任务投递器（Redis Stream）。
 *
 * 消息字段：ticketId / title / description / faultType / attempt。
 * faultType 是用户在表单里自选的类型（可空），LLM 失败时作为优先兜底。
 * 投递失败返回 false，由调用方决定回退到同步分析或保持 QUEUED 交补偿任务。
 */
@Component
public class AnalyzeTaskPublisher {

    public static final String STREAM = "ticket:analyze";

    private static final Logger log = LoggerFactory.getLogger(AnalyzeTaskPublisher.class);

    private final CacheService cacheService;

    public AnalyzeTaskPublisher(CacheService cacheService) {
        this.cacheService = cacheService;
    }

    public boolean publish(Long ticketId, String title, String description, String faultType, int attempt) {
        Map<String, String> fields = new HashMap<>();
        fields.put("ticketId", String.valueOf(ticketId));
        fields.put("title", title == null ? "" : title);
        fields.put("description", description == null ? "" : description);
        fields.put("faultType", faultType == null ? "" : faultType);
        fields.put("attempt", String.valueOf(attempt));

        String messageId = cacheService.streamAdd(STREAM, fields);
        if (messageId == null) {
            log.warn("AI 分析任务投递失败 ticket={}，attempt={}", ticketId, attempt);
            return false;
        }
        log.debug("AI 分析任务已投递 ticket={} attempt={} msg={}", ticketId, attempt, messageId);
        return true;
    }
}
