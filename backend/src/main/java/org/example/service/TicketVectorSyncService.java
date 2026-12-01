package org.example.service;

import org.example.client.AgentClient;
import org.example.entity.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * 工单状态变更后，异步同步 Milvus 中该工单的标量字段（status / fault_type）。
 *
 * 背景：工单在 AI 分析完成时以 status=PENDING 入向量库，之后状态流转不会同步，
 * 导致「相似历史工单」卡片永远显示「待处理」。Milvus 2.x 不支持只改标量不传向量，
 * 因此这里重新编码一次并 upsert（约 50ms CPU + 一次 HTTP），放在异步线程里不阻塞请求。
 * 失败只记日志：向量库状态落后不影响业务，下次状态变更会再同步。
 */
@Service
public class TicketVectorSyncService {

    private static final Logger log = LoggerFactory.getLogger(TicketVectorSyncService.class);

    private final AgentClient agentClient;

    public TicketVectorSyncService(AgentClient agentClient) {
        this.agentClient = agentClient;
    }

    @Async
    public void syncAsync(Ticket t) {
        if (t == null || t.getId() == null) {
            return;
        }
        try {
            boolean ok = agentClient.syncTicket(t.getId(), t.getTitle(), t.getDescription(),
                    t.getStatus(), t.getFaultType());
            if (!ok) {
                log.debug("工单 {} 向量标量同步未成功（Agent 可能不可用），不影响业务", t.getId());
            }
        } catch (Exception e) {
            log.warn("工单 {} 向量标量同步异常：{}", t.getId(), e.toString());
        }
    }
}
