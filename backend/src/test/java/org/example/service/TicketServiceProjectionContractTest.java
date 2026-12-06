package org.example.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.example.common.UserContext;
import org.example.common.cache.CacheService;
import org.example.dto.TicketListItem;
import org.example.entity.Ticket;
import org.example.mapper.TicketLogMapper;
import org.example.mapper.TicketMapper;
import org.example.mapper.UserMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 列表 / 检索 / 导出的「字段裁剪」契约测试。
 *
 * 背景：list() / search() / exportCsv() 都用 MyBatis-Plus 的 select(...) 显式裁剪列，
 * 而返回的 DTO（TicketListItem）与 CSV 表头是另一处独立声明。两边没有任何编译期约束，
 * 于是出现过「DTO 有 slaBreached 字段、前端在用、select 列表却漏了」的情况 ——
 * 结果是列表页的 SLA「已超时」红标永远不显示，且没有任何测试能发现。
 *
 * 这里把「DTO 字段 ⊆ select 列表」与「CSV 表头 ⊆ select 列表」锁成断言：
 * 以后再往 DTO 加字段而忘了加 select，会在单测阶段直接失败。
 */
class TicketServiceProjectionContractTest {

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Ticket.class);
    }

    private TicketMapper ticketMapper;
    private TicketService service;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(TicketMapper.class);
        UserContext userContext = mock(UserContext.class);
        when(userContext.getCurrentUserId()).thenReturn(1L);
        // admin：scopeOwn() 为 false，不追加数据范围条件，聚焦投影列表本身
        when(userContext.getCurrentRole()).thenReturn("admin");

        service = new TicketService();
        ReflectionTestUtils.setField(service, "ticketMapper", ticketMapper);
        ReflectionTestUtils.setField(service, "ticketLogMapper", mock(TicketLogMapper.class));
        ReflectionTestUtils.setField(service, "userMapper", mock(UserMapper.class));
        ReflectionTestUtils.setField(service, "cacheService", mock(CacheService.class));
        ReflectionTestUtils.setField(service, "userContext", userContext);
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(service, "meterRegistry", new SimpleMeterRegistry());
        ReflectionTestUtils.setField(service, "dataScope", "own");
        ReflectionTestUtils.setField(service, "asyncEnabled", true);
    }

    /** TicketListItem 的每个字段都必须出现在 list() 的 select 列表里。 */
    @Test
    void listSelectCoversEveryTicketListItemField() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(new Page<>(1, 10, 0));

        service.list(1, 10, null, null, null);

        String sqlSelect = captureSelectOfSelectPage();
        assertCoversProperties("list()", sqlSelect, dtoPropertyNames(TicketListItem.class));
    }

    /** search() 与 list() 返回同一个 DTO，投影必须一致。 */
    @Test
    void searchSelectCoversEveryTicketListItemField() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(new Page<>(1, 10, 0));

        service.search("打印机", 1, 10);

        String sqlSelect = captureSelectOfSelectPage();
        assertCoversProperties("search()", sqlSelect, dtoPropertyNames(TicketListItem.class));
    }

    /** CSV 表头声明的每一列都必须真的被查出来，否则导出的文件会缺列。 */
    @Test
    void exportCsvSelectCoversEveryHeaderColumn() {
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        service.exportCsv(null, null, null);

        String sqlSelect = captureSelectOfSelectList();
        Set<String> headerColumns = Arrays.stream(csvHeader().split(","))
                .map(String::trim)
                // 表头带 UTF-8 BOM（\uFEFF），让 Excel 打开中文不乱码；解析时要剥掉
                .map(s -> s.replace("\uFEFF", ""))
                .filter(s -> !s.isEmpty())
                // 表头是驼峰（faultType），数据库列是下划线（fault_type）
                .map(TicketServiceProjectionContractTest::camelToSnake)
                .collect(Collectors.toSet());
        assertCoversColumns("exportCsv()", sqlSelect, headerColumns);
    }

    /**
     * SLA「已超时」红标的端到端回归。
     *
     * 背景：list() 的 select 列表曾漏掉 slaBreached，导致 TicketListItem.slaBreached 恒为 null，
     * 前端 TicketList.vue 的 {@code v-if="row.slaBreached === 1"} 恒为 false ——
     * 列表页的「已超时」红标从来没有显示过（DTO 字段注释承诺的能力未兑现）。
     * 上面的契约测试只保证「列被查出来」，这里进一步保证「值真的传到了 DTO」。
     */
    @Test
    void listCarriesSlaBreachedToDto() {
        Ticket overdue = new Ticket();
        overdue.setId(7L);
        overdue.setTitle("打印机离线");
        overdue.setStatus("PENDING");
        overdue.setSlaBreached(1);
        overdue.setAiStatus("DONE");
        overdue.setSubmitterId(1L);
        overdue.setCreateTime(java.time.LocalDateTime.now());
        Page<Ticket> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(overdue));
        when(ticketMapper.selectPage(any(), any())).thenReturn(page);

        Page<TicketListItem> result = service.list(1, 10, null, null, null);

        assertThat(result.getRecords()).hasSize(1);
        assertThat(result.getRecords().get(0).getSlaBreached())
                .as("前端用 row.slaBreached === 1 判断是否显示「已超时」红标")
                .isEqualTo(1);
    }

    // ---------- 断言与工具 ----------

    /** DTO 字段（属性名）→ 数据库列 → 断言该列在 select 列表里。 */
    private void assertCoversProperties(String where, String sqlSelect, Set<String> propertyNames) {
        Map<String, String> propertyToColumn = propertyToColumn();
        for (String prop : propertyNames) {
            String column = propertyToColumn.get(prop);
            assertThat(column)
                    .as("Ticket 实体上找不到属性 %s（DTO 字段是否拼错？）", prop)
                    .isNotNull();
            assertContainsColumn(where, sqlSelect, prop, column);
        }
    }

    /** 直接按数据库列名断言（CSV 表头场景）。 */
    private void assertCoversColumns(String where, String sqlSelect, Set<String> columns) {
        for (String column : columns) {
            assertContainsColumn(where, sqlSelect, column, column);
        }
    }

    private void assertContainsColumn(String where, String sqlSelect, String label, String column) {
        assertThat(sqlSelect)
                .as("%s 的 select 列表不能为空", where)
                .isNotBlank();
        assertThat(sqlSelect.toLowerCase(Locale.ROOT))
                .as("%s 的 select 列表漏了 %s（数据库列 %s）。"
                                + "字段被裁剪掉后前端/导出拿到的永远是 null，相关展示会静默失效。",
                        where, label, column)
                .contains(column.toLowerCase(Locale.ROOT));
    }

    private String captureSelectOfSelectPage() {
        ArgumentCaptor<Wrapper<Ticket>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ticketMapper).selectPage(any(), captor.capture());
        return sqlSelectOf(captor.getValue());
    }

    private String captureSelectOfSelectList() {
        ArgumentCaptor<Wrapper<Ticket>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ticketMapper).selectList(captor.capture());
        return sqlSelectOf(captor.getValue());
    }

    private static String sqlSelectOf(Wrapper<Ticket> wrapper) {
        assertThat(wrapper)
                .as("期望 LambdaQueryWrapper（带 select 裁剪），实际是 %s", wrapper.getClass())
                .isInstanceOf(AbstractWrapper.class);
        return ((AbstractWrapper<?, ?, ?>) wrapper).getSqlSelect();
    }

    /** DTO 上声明的全部字段名（不含合成字段）。 */
    private static Set<String> dtoPropertyNames(Class<?> dto) {
        return Arrays.stream(dto.getDeclaredFields())
                .map(Field::getName)
                .filter(n -> !n.startsWith("this$"))
                .collect(Collectors.toSet());
    }

    /** Ticket 实体属性名 -> 数据库列名（含主键：主键不在 getFieldList() 里，需单独取）。 */
    private static Map<String, String> propertyToColumn() {
        TableInfo info = TableInfoHelper.getTableInfo(Ticket.class);
        assertThat(info).as("Ticket 的 TableInfo 未初始化").isNotNull();
        Map<String, String> map = info.getFieldList().stream()
                .collect(Collectors.toMap(TableFieldInfo::getProperty, TableFieldInfo::getColumn));
        if (info.getKeyProperty() != null && info.getKeyColumn() != null) {
            map.put(info.getKeyProperty(), info.getKeyColumn());
        }
        return map;
    }

    /** 反射读取 TicketService 的私有表头方法，避免把表头字符串在测试里再抄一遍。 */
    private static String csvHeader() {
        try {
            var m = TicketService.class.getDeclaredMethod("header");
            m.setAccessible(true);
            return (String) m.invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取 TicketService.header() 失败", e);
        }
    }

    private static String camelToSnake(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (char c : s.toCharArray()) {
            if (Character.isUpperCase(c)) {
                sb.append('_').append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
