package org.example.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.example.common.BusinessException;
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

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 相似工单的可见性过滤（data-scope）。
 *
 * 背景：Milvus 的相似检索是全局的，AI 会把**别人**的工单写进 similarTickets；
 * 员工在详情页因此能看到其他员工的工单标题与描述。这里锁住读取侧过滤行为：
 * 员工只剩自己（own）或本部门（dept）范围内的工单，管理员不受影响。
 *
 * 覆盖两个曾经的缺口：
 * 1. dept 模式下 maskSimilar 曾因 scopeOwn() 返回 false 而直接放行未过滤结果（跨部门泄露）；
 * 2. 归属判断曾用 selectBatchIds 拉回全部 TEXT 大字段，现改为只投影 id + submitter_id。
 */
class TicketServiceVisibilityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * maskSimilar 改用 LambdaQueryWrapper 投影列，依赖 MyBatis-Plus 的 TableInfo 缓存
     * （正常由 mapper 扫描初始化）。这里不启动 Spring，手工初始化一次，否则
     * select(Ticket::getId, ...) 会抛 "can not find lambda cache for this entity"，
     * 而该异常会被 maskSimilar 的兜底分支吞掉、静默返回空数组。
     */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Ticket.class);
    }

    private TicketMapper ticketMapper;
    private CacheService cacheService;
    private UserContext userContext;
    private RbacService rbacService;
    private TicketService service;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(TicketMapper.class);
        cacheService = mock(CacheService.class);
        userContext = mock(UserContext.class);
        rbacService = mock(RbacService.class);

        service = new TicketService();
        ReflectionTestUtils.setField(service, "ticketMapper", ticketMapper);
        ReflectionTestUtils.setField(service, "ticketLogMapper", mock(TicketLogMapper.class));
        ReflectionTestUtils.setField(service, "cacheService", cacheService);
        ReflectionTestUtils.setField(service, "userContext", userContext);
        ReflectionTestUtils.setField(service, "rbacService", rbacService);
        ReflectionTestUtils.setField(service, "objectMapper", JSON);
        ReflectionTestUtils.setField(service, "meterRegistry", new SimpleMeterRegistry());
        ReflectionTestUtils.setField(service, "dataScope", "own");
        ReflectionTestUtils.setField(service, "asyncEnabled", true);

        when(cacheService.get(any(), eq(TicketResponse.class))).thenReturn(null);
    }

    @Test
    void employeeOnlySeesOwnTicketsInSimilarList() throws Exception {
        when(userContext.getCurrentUserId()).thenReturn(1L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, similarJson(11L, 12L)));
        // 只投影 id + submitter_id 的查询（不再是 selectBatchIds）
        when(ticketMapper.selectList(any())).thenReturn(List.of(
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
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, similarJson(11L, 12L)));

        TicketResponse resp = service.detail(10L);

        assertThat(JSON.readTree(resp.getSimilarTickets())).hasSize(2);
    }

    @Test
    void deptScopeFiltersOutOtherDepartments() throws Exception {
        ReflectionTestUtils.setField(service, "dataScope", "dept");
        when(userContext.getCurrentUserId()).thenReturn(1L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        // 部门范围只含用户 1
        when(rbacService.deptScopeUserIds(1L)).thenReturn(Set.of(1L));
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, similarJson(11L, 12L)));
        when(ticketMapper.selectList(any())).thenReturn(List.of(
                ticket(11L, 1L, null),    // 本部门，保留
                ticket(12L, 2L, null)    // 其他部门，必须过滤
        ));

        TicketResponse resp = service.detail(10L);

        JsonNode kept = JSON.readTree(resp.getSimilarTickets());
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).path("id").asLong()).isEqualTo(11L);
    }

    @Test
    void malformedSimilarEntryCannotBypassVisibilityFilter() throws Exception {
        when(userContext.getCurrentUserId()).thenReturn(1L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        String raw = "[{\"id\":11,\"title\":\"本人工单\"},{\"title\":\"无ID的敏感内容\"}]";
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, raw));
        when(ticketMapper.selectList(any())).thenReturn(List.of(ticket(11L, 1L, null)));

        TicketResponse resp = service.detail(10L);

        JsonNode kept = JSON.readTree(resp.getSimilarTickets());
        assertThat(kept).hasSize(1);
        assertThat(kept.get(0).path("id").asLong()).isEqualTo(11L);
        assertThat(resp.getSimilarTickets()).doesNotContain("敏感内容");
    }

    @Test
    void deptScopeWithNoDepartmentCannotReadAnyTicket() throws Exception {
        ReflectionTestUtils.setField(service, "dataScope", "dept");
        when(userContext.getCurrentUserId()).thenReturn(1L);
        when(userContext.getCurrentRole()).thenReturn("employee");
        // 未分配部门：范围为空，与 list() 返回空页一致 —— 详情也应直接拒绝，而不是先放行再过滤
        when(rbacService.deptScopeUserIds(1L)).thenReturn(Set.of());
        when(ticketMapper.selectById(10L)).thenReturn(ticket(10L, 1L, similarJson(11L)));

        assertThatThrownBy(() -> service.detail(10L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权");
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
