package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.example.common.UserContext;
import org.example.common.cache.CacheService;
import org.example.dto.TicketResponse;
import org.example.entity.Ticket;
import org.example.mapper.TicketLogMapper;
import org.example.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 相似工单的可见性过滤（data-scope=own）。
 *
 * 背景：Milvus 的相似检索是全局的，AI 会把**别人**的工单写进 similarTickets；
 * 员工在详情页因此能看到其他员工的工单标题与描述。这里锁住读取侧过滤行为：
 * 员工只剩自己的工单，管理员不受影响。
 */
class TicketServiceVisibilityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private TicketMapper ticketMapper;
    private CacheService cacheService;
    private UserContext userContext;
    private TicketService service;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(TicketMapper.class);
        cacheService = mock(CacheService.class);
        userContext = mock(UserContext.class);

        service = new TicketService();
        ReflectionTestUtils.setField(service, "ticketMapper", ticketMapper);
        ReflectionTestUtils.setField(service, "ticketLogMapper", mock(TicketLogMapper.class));
        ReflectionTestUtils.setField(service, "cacheService", cacheService);
        ReflectionTestUtils.setField(service, "userContext", userContext);
        ReflectionTestUtils.setField(service, "objectMapper", JSON);
        ReflectionTestUtils.setField(service, "meterRegistry", new SimpleMeterRegistry());
        ReflectionTestUtils.setField(service, "dataScope", "own");
        ReflectionTestUtils.setField(service, "asyncEnabled", true);
    }

    @Test
    void employeeOnlySeesOwnTicketsInSimilarList() throws Exception {
        when(userContext.getCurrentUserId()).thenReturn(1L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        when(cacheService.get(any(), eq(TicketResponse.class))).thenReturn(null);
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, similarJson(11L, 12L)));
        when(ticketMapper.selectBatchIds(any())).thenReturn(List.of(
                ticket(11L, 1L, null),
                ticket(12L, 2L, null)   // 别人的工单，必须被过滤掉
        ));

        TicketResponse resp = service.detail(10L);

        JsonNode kept = JSON.readTree(resp.getSimilarTickets());
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).path("id").asLong()).isEqualTo(11L);
    }

    @Test
    void adminSeesAllSimilarTickets() throws Exception {
        when(userContext.getCurrentUserId()).thenReturn(9L);
        when(userContext.getCurrentRole()).thenReturn("admin");
        when(cacheService.get(any(), eq(TicketResponse.class))).thenReturn(null);
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, similarJson(11L, 12L)));

        TicketResponse resp = service.detail(10L);

        assertThat(JSON.readTree(resp.getSimilarTickets())).hasSize(2);
    }

    private static String similarJson(Long... ids) throws Exception {
        var arr = JSON.createArrayNode();
        for (Long id : ids) {
            var item = arr.addObject();
            item.put("id", id);
            item.put("title", "工单 " + id);
            item.put("content", "历史现象");
            item.put("score", 0.82);
        }
        return JSON.writeValueAsString(arr);
    }

    private static Ticket ticket(Long id, Long submitterId, String similar) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setTitle("打印机离线");
        t.setDescription("办公室打印机无法打印");
        t.setStatus("PENDING");
        t.setAiStatus("DONE");
        t.setAiAttempt(0);
        t.setSubmitterId(submitterId);
        t.setVersion(0);
        t.setSimilarTickets(similar);
        return t;
    }
}
