package org.example.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.example.client.AgentClient;
import org.example.common.BusinessException;
import org.example.common.RateLimiter;
import org.example.common.UserContext;
import org.example.common.cache.CacheService;
import org.example.dto.TicketResponse;
import org.example.entity.Ticket;
import org.example.mapper.TicketLogMapper;
import org.example.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI 分析失败重试相关的单元测试（不启动 Spring、不连库）。
 *
 * 覆盖两个此前的缺陷：
 * 1. RETRY 回调不幂等——Stream 至少一次投递会让同一条 RETRY 被重复处理，
 *    attempt 重复计数、提前置 FAILED、并多投递一次分析任务；
 * 2. AI 失败后没有任何手动重试入口，而失败文案承诺了「可稍后重新分析」。
 */
class TicketServiceRetryTest {

    private TicketMapper ticketMapper;
    private AnalyzeTaskPublisher publisher;
    private CacheService cacheService;
    private UserContext userContext;
    private RateLimiter rateLimiter;
    private TicketService service;

    /**
     * LambdaUpdateWrapper 依赖 MyBatis-Plus 的 TableInfo 缓存（正常由 mapper 扫描初始化）。
     * 这里不启动 Spring，手工初始化一次，否则 set(Ticket::getXxx) 会抛
     * "can not find lambda cache for this entity"。
     */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Ticket.class);
    }

    @BeforeEach
    void setUp() {
        ticketMapper = mock(TicketMapper.class);
        publisher = mock(AnalyzeTaskPublisher.class);
        cacheService = mock(CacheService.class);
        userContext = mock(UserContext.class);
        rateLimiter = mock(RateLimiter.class);
        when(rateLimiter.allow(anyString(), anyInt(), any())).thenReturn(true);

        service = new TicketService();
        ReflectionTestUtils.setField(service, "ticketMapper", ticketMapper);
        ReflectionTestUtils.setField(service, "ticketLogMapper", mock(TicketLogMapper.class));
        ReflectionTestUtils.setField(service, "agentClient", mock(AgentClient.class));
        ReflectionTestUtils.setField(service, "analyzeTaskPublisher", publisher);
        ReflectionTestUtils.setField(service, "cacheService", cacheService);
        ReflectionTestUtils.setField(service, "userContext", userContext);
        ReflectionTestUtils.setField(service, "rateLimiter", rateLimiter);
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(service, "meterRegistry", new SimpleMeterRegistry());
        ReflectionTestUtils.setField(service, "maxAttempt", 3);
        ReflectionTestUtils.setField(service, "asyncEnabled", true);
        ReflectionTestUtils.setField(service, "dataScope", "own");
    }

    /** 重复的 RETRY 回调（库里 attempt 已被推进）不应再次计数、也不应再投递任务。 */
    @Test
    void duplicateRetryCallbackIsIgnored() {
        when(ticketMapper.update(any(), any())).thenReturn(0);

        service.scheduleRetry(1L, "LLM 超时", 0);

        verify(ticketMapper, never()).selectById(any());
        verify(publisher, never()).publish(any(), any(), any(), any(), anyInt());
    }

    /** 未达上限：退回 QUEUED 并重新投递，attempt 取库里递增后的值。 */
    @Test
    void retryBelowMaxRequeuesTask() {
        when(ticketMapper.update(any(), any())).thenReturn(1);
        when(ticketMapper.selectById(1L)).thenReturn(ticket(1L, "RUNNING", 1, 9L));
        when(publisher.publish(eq(1L), anyString(), anyString(), any(), eq(1))).thenReturn(true);

        service.scheduleRetry(1L, "LLM 超时", 0);

        verify(publisher).publish(eq(1L), anyString(), anyString(), any(), eq(1));
    }

    /** 达到上限：直接置 FAILED，不再投递。 */
    @Test
    void retryAtMaxMarksFailed() {
        when(ticketMapper.update(any(), any())).thenReturn(1);
        when(ticketMapper.selectById(1L)).thenReturn(ticket(1L, "QUEUED", 3, 9L));

        service.scheduleRetry(1L, "LLM 超时", 2);

        // 第一次 update 递增 attempt，第二次落 FAILED；期间不应再投递
        verify(ticketMapper, org.mockito.Mockito.times(2)).update(isNull(), any());
        verify(publisher, never()).publish(any(), any(), any(), any(), anyInt());
    }

    /** 只有分析失败 / 已跳过的工单能重新分析，其余状态返回 409。 */
    @Test
    void retryAnalysisRejectsNonFailedTicket() {
        when(userContext.getCurrentUserId()).thenReturn(9L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        when(ticketMapper.selectById(2L)).thenReturn(ticket(2L, "DONE", 0, 9L));

        assertThatThrownBy(() -> service.retryAnalysis(2L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只有分析失败或已跳过的工单");

        verify(publisher, never()).publish(any(), any(), any(), any(), anyInt());
    }

    /** 数据范围配成 all 时也不能替他人工单重投：仍需本人或管理员。 */
    @Test
    void retryAnalysisRejectsOtherUsersTicket() {
        when(userContext.getCurrentUserId()).thenReturn(9L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        when(ticketMapper.selectById(3L)).thenReturn(ticket(3L, "FAILED", 3, 7L));

        assertThatThrownBy(() -> service.retryAnalysis(3L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权操作该工单");
    }

    /** 正常路径：重置 attempt 后重新投递，并返回最新详情。 */
    @Test
    @SuppressWarnings("unchecked")
    void retryAnalysisResetsAttemptAndRepublishes() {
        Ticket t = ticket(4L, "FAILED", 3, 9L);
        when(userContext.getCurrentUserId()).thenReturn(9L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        when(ticketMapper.selectById(4L)).thenReturn(t);
        when(ticketMapper.update(any(), any())).thenReturn(1);
        when(publisher.publish(eq(4L), anyString(), anyString(), any(), eq(0))).thenReturn(true);
        when(cacheService.get(anyString(), eq(TicketResponse.class))).thenReturn(null);

        TicketResponse resp = service.retryAnalysis(4L);

        verify(ticketMapper).update(isNull(), any(Wrapper.class));
        verify(publisher).publish(eq(4L), anyString(), anyString(), any(), eq(0));
        assertThat(resp).isNotNull();
        assertThat(resp.getId()).isEqualTo(4L);
    }

    private static Ticket ticket(Long id, String aiStatus, Integer attempt, Long submitterId) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setTitle("打印机无法连接");
        t.setDescription("办公室打印机离线");
        t.setStatus("PENDING");
        t.setAiStatus(aiStatus);
        t.setAiAttempt(attempt);
        t.setSubmitterId(submitterId);
        t.setFaultType("hardware");
        return t;
    }
}
