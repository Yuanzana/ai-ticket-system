package org.example.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.example.client.AgentClient;
import org.example.common.BusinessException;
import org.example.common.RateLimiter;
import org.example.common.UserContext;
import org.example.common.cache.CacheService;
import org.example.dto.AiResultRequest;
import org.example.dto.TicketListItem;
import org.example.dto.TicketResponse;
import org.example.dto.TicketSubmitRequest;
import org.example.dto.TicketUpdateRequest;
import org.example.entity.Ticket;
import org.example.entity.TicketLog;
import org.example.entity.TicketStateMachine;
import org.example.mapper.TicketLogMapper;
import org.example.mapper.TicketMapper;
import org.example.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 工单业务：提交（异步 AI 分析）、分页列表、详情、状态流转、AI 结果回填与重试。
 *
 * 并发与一致性约定：
 * - 管理员编辑：乐观锁（version）+ 只写请求中出现的字段（真正的增量更新）；
 * - AI 回填：状态条件更新（ai_status ∈ QUEUED/RUNNING 才生效），不动 version，
 *   与管理员编辑互不覆盖；重复回调幂等；
 * - 重试计数：只认 DB 列 ai_attempt，Worker 不再自行重投。
 */
@Service
public class TicketService {

    private static final Logger log = LoggerFactory.getLogger(TicketService.class);

    /** 列表单页上限：防止 size 传超大值一次拉全表 */
    private static final long MAX_PAGE_SIZE = 100L;

    /** 详情缓存：60s，更新与 AI 回填时主动删除 */
    private static final Duration DETAIL_TTL = Duration.ofSeconds(60);
    private static final String DETAIL_KEY = "ticket:detail:";

    /** 提交限流：10 次/分钟/用户 */
    private static final int SUBMIT_LIMIT = 10;
    private static final Duration SUBMIT_WINDOW = Duration.ofMinutes(1);

    private static final String QUEUED = "QUEUED";
    private static final String RUNNING = "RUNNING";
    private static final String DONE = "DONE";
    private static final String FAILED = "FAILED";

    /** 可落库的 AI 状态（RETRY 只是内部回调指令，不落库） */
    private static final Set<String> VALID_AI_STATUS = Set.of(RUNNING, DONE, FAILED, "SKIPPED");

    private static final Set<String> VALID_FAULT_TYPES = Set.of("network", "hardware", "software", "account", "other");

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private TicketLogMapper ticketLogMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private AgentClient agentClient;

    @Autowired
    private AnalyzeTaskPublisher analyzeTaskPublisher;

    @Autowired
    private TicketVectorSyncService vectorSyncService;

    @Autowired
    private UserContext userContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CacheService cacheService;

    @Autowired
    private RateLimiter rateLimiter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private SlaService slaService;

    @Autowired
    private RbacService rbacService;

    @Value("${app.auth.data-scope:own}")
    private String dataScope;

    @Value("${app.analyze.async-enabled:true}")
    private boolean asyncEnabled;

    @Value("${app.analyze.max-attempt:3}")
    private int maxAttempt;

    // 指标直接走 meterRegistry.counter(...)，不缓存 Counter 实例：
    // Micrometer 自身按 name + tags 复用 meter，取用是 O(1)；
    // 缓存单个实例反而会让 "status" 这类动态标签把不同取值混进同一个 meter。
    // （原先这里有两个从未赋值的 Counter 字段 + 一个 synchronized 包装，已删除。）

    /**
     * 提交工单。
     *
     * 异步模式（默认）：落库 → 投递 Redis Stream → 立即返回（aiStatus=QUEUED）；
     * 同步模式（回滚开关）：保持旧行为，等待 Agent 分析完成后返回。
     * 队列投递失败时自动回退同步分析，保证提交永远可用。
     *
     * 幂等：客户端可通过 Idempotency-Key 头声明请求唯一性。
     * - 已完成的相同 key 直接返回首次创建的工单（不重复落库）；
     * - 首次请求仍在处理中时返回 409，避免双击/重试造成重复工单。
     */
    public TicketResponse submit(TicketSubmitRequest req, String idempotencyKey) {
        Long uid = userContext.getCurrentUserId();
        if (!rateLimiter.allow("ticket:rl:submit:" + uid, SUBMIT_LIMIT, SUBMIT_WINDOW)) {
            throw new BusinessException(429, "提交过于频繁，请稍后再试");
        }
        String faultType = normalizeFaultType(req.getFaultType());

        String idemKey = null;
        boolean idemAcquired = false;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            idemKey = "ticket:idem:" + uid + ":" + idempotencyKey.trim();
            String existingId = cacheService.get(idemKey);
            if (existingId != null && !existingId.isBlank()) {
                log.info("幂等命中 key={} ticket={}", idempotencyKey, existingId);
                return detail(Long.parseLong(existingId));
            }
            if (!cacheService.setIfAbsent(idemKey + ":lock", "1", Duration.ofMinutes(10))) {
                throw new BusinessException(409, "相同请求正在处理中，请勿重复提交");
            }
            idemAcquired = true;
        }

        try {
            return doSubmit(req, uid, idemKey, faultType);
        } catch (RuntimeException e) {
            // 落库前失败则释放幂等占位，允许客户端重试
            if (idemAcquired) {
                cacheService.delete(idemKey + ":lock");
            }
            throw e;
        }
    }

    private TicketResponse doSubmit(TicketSubmitRequest req, Long uid, String idemKey, String faultType) {
        LocalDateTime now = LocalDateTime.now();
        Ticket t = new Ticket();
        t.setTitle(req.getTitle());
        t.setDescription(req.getDescription());
        t.setPriority(normalizePriority(req.getPriority()));
        // 第一阶段 SLA：按优先级给解决时限；来源标记为手工提交
        t.setSlaDueAt(slaService.computeDue(now, t.getPriority()));
        t.setSlaBreached(0);
        t.setSource("MANUAL");
        t.setStatus(TicketStateMachine.PENDING);
        t.setSubmitterId(uid);
        // 用户自选类型先落库：排队期间前端就能显示，AI 结果回来后再覆盖
        t.setFaultType(faultType);
        t.setAiStatus(asyncEnabled ? QUEUED : RUNNING);
        t.setAiAttempt(0);
        t.setCreateTime(now);
        t.setUpdateTime(now);
        ticketMapper.insert(t);
        meterRegistry.counter("ticket.submitted").increment();

        // 落库后立即登记幂等结果，窗口内重复请求返回同一工单
        if (idemKey != null) {
            cacheService.set(idemKey, String.valueOf(t.getId()), Duration.ofMinutes(10));
        }

        if (asyncEnabled) {
            boolean queued = analyzeTaskPublisher.publish(t.getId(), t.getTitle(), t.getDescription(), faultType, 0);
            if (!queued) {
                log.warn("工单 {} 入队失败，回退同步分析", t.getId());
                runSyncAnalysis(t, faultType);
            }
        } else {
            runSyncAnalysis(t, faultType);
        }
        return toResponse(t);
    }

    /** 同步分析链路（回滚开关 / 队列不可用时使用） */
    private void runSyncAnalysis(Ticket t, String faultTypeHint) {
        long start = System.currentTimeMillis();
        Map<String, Object> analysis = agentClient.analyzeTicket(t.getId(), t.getTitle(), t.getDescription(), faultTypeHint);
        t.setAiFinishedAt(LocalDateTime.now());
        if (analysis != null) {
            String type = asString(analysis.get("faultType"));
            if (type != null) {
                t.setFaultType(type);
            }
            t.setAiSuggestion(asString(analysis.get("suggestion")));
            Object similar = analysis.get("similar");
            t.setSimilarTickets(similar == null ? null : similar.toString());
            t.setAiStatus(DONE);
            t.setAiError(null);
        } else {
            t.setAiStatus(FAILED);
            t.setAiError("AI 服务暂不可用，工单已保留，可稍后重新分析");
        }
        // 版本号取实体上加载到的值，而不是写死 0：手动重新分析 / 管理员编辑过的工单 version 已 > 0，
        // 写死 0 会让带 @Version 的 updateById 一行都更新不到，同步分析结果被静默丢弃。
        if (t.getVersion() == null) {
            t.setVersion(0);
        }
        if (ticketMapper.updateById(t) == 0) {
            log.warn("工单 {} 同步分析结果写入失败（版本冲突），需重新分析", t.getId());
        }
        cacheService.delete(DETAIL_KEY + t.getId());
        log.info("工单 {} 同步分析完成 status={} 耗时={}ms",
                t.getId(), t.getAiStatus(), System.currentTimeMillis() - start);
    }

    /**
     * Agent Worker 回调：RUNNING / DONE / FAILED / SKIPPED 直接回填，RETRY 走重试编排。
     *
     * 使用「状态条件更新」而不是乐观锁：AI 回填与管理员编辑属于不同维度，
     * 不应相互覆盖；重复回调只会更新一次（ai_status 已不在 QUEUED/RUNNING 时影响行数为 0）。
     */
    public void applyAiResult(Long id, AiResultRequest req) {
        // 不默认成 DONE：回调缺 status 说明发送方有问题，宁可拒收也不要把工单标成「分析成功」
        if (req.getStatus() == null || req.getStatus().isBlank()) {
            throw BusinessException.badRequest("缺少 AI 状态");
        }
        String status = req.getStatus().trim().toUpperCase();
        if ("RETRY".equals(status)) {
            scheduleRetry(id, req.getError(), req.getAttempt());
            return;
        }
        if (!VALID_AI_STATUS.contains(status)) {
            throw BusinessException.badRequest("非法 AI 状态：" + status);
        }
        // DONE 允许覆盖 FAILED：FAILED 有可能来自「历史版本把排队超时判死」，
        // 晚到的真实结果必须能生效；其余状态只接受 QUEUED/RUNNING，保证重复回调幂等。
        String[] accepted = DONE.equals(status)
                ? new String[]{QUEUED, RUNNING, FAILED}
                : new String[]{QUEUED, RUNNING};
        LambdaUpdateWrapper<Ticket> wrapper = Wrappers.<Ticket>lambdaUpdate()
                .eq(Ticket::getId, id)
                .in(Ticket::getAiStatus, (Object[]) accepted)
                .set(Ticket::getUpdateTime, LocalDateTime.now());

        if (RUNNING.equals(status)) {
            wrapper.set(Ticket::getAiStatus, RUNNING);
        } else if (DONE.equals(status)) {
            wrapper.set(Ticket::getAiStatus, DONE)
                    .set(Ticket::getAiFinishedAt, LocalDateTime.now())
                    .set(Ticket::getAiError, null);
            String faultType = normalizeFaultType(req.getFaultType());
            if (faultType != null) {
                wrapper.set(Ticket::getFaultType, faultType);
            }
            if (req.getSuggestion() != null) {
                wrapper.set(Ticket::getAiSuggestion, req.getSuggestion());
            }
            if (req.getSimilar() != null) {
                wrapper.set(Ticket::getSimilarTickets, req.getSimilar());
            }
        } else {
            wrapper.set(Ticket::getAiStatus, status)
                    .set(Ticket::getAiFinishedAt, LocalDateTime.now())
                    .set(Ticket::getAiError, truncate(req.getError() == null ? "分析失败" : req.getError(), 500));
        }
        if (req.getAttempt() != null) {
            wrapper.set(Ticket::getAiAttempt, req.getAttempt());
        }

        int rows = ticketMapper.update(null, wrapper);
        cacheService.delete(DETAIL_KEY + id);
        meterRegistry.counter("ticket.ai.result", "status", status).increment();
        log.info("AI 结果回填 ticket={} status={} affectedRows={}", id, status, rows);
    }

    /**
     * Worker 执行失败后的重试编排（唯一事实源：ticket.ai_attempt）。
     * ai_attempt+1 后未达上限 → 退回 QUEUED 并重新投递；达到上限 → FAILED。
     * 回调本身失败（后端不可用）时工单停在 RUNNING，由 AnalyzeRecoveryJob 兜底。
     *
     * 幂等：{@code reportedAttempt} 是 Worker 本次消费携带的序号，必须与库里的当前值一致才推进。
     * Stream 至少一次投递、同一条消息被 XAUTOCLAIM 接管时都会重复回调，只靠 ai_status 条件拦不住
     * （RETRY 会把状态写回 QUEUED，仍在允许集合内），会造成 attempt 重复计数、提前置 FAILED
     * 并多投递一次分析任务。带上序号后重复回调影响行数为 0，直接忽略。
     */
    public void scheduleRetry(Long id, String error, Integer reportedAttempt) {
        LambdaUpdateWrapper<Ticket> bump = Wrappers.<Ticket>lambdaUpdate()
                .eq(Ticket::getId, id)
                .in(Ticket::getAiStatus, QUEUED, RUNNING)
                .setSql("ai_attempt = ai_attempt + 1")
                .set(Ticket::getAiError, truncate(error == null ? "分析失败" : error, 500))
                .set(Ticket::getUpdateTime, LocalDateTime.now());
        if (reportedAttempt != null) {
            bump.eq(Ticket::getAiAttempt, reportedAttempt);
        }
        int rows = ticketMapper.update(null, bump);
        if (rows == 0) {
            log.info("工单 {} 已不在排队/分析中或收到重复 RETRY（attempt={}），忽略",
                    id, reportedAttempt);
            return;
        }
        Ticket t = ticketMapper.selectById(id);
        int attempt = t == null || t.getAiAttempt() == null ? 0 : t.getAiAttempt();
        if (attempt >= maxAttempt) {
            ticketMapper.update(null, Wrappers.<Ticket>lambdaUpdate()
                    .eq(Ticket::getId, id)
                    .in(Ticket::getAiStatus, QUEUED, RUNNING)
                    .set(Ticket::getAiStatus, FAILED)
                    .set(Ticket::getAiFinishedAt, LocalDateTime.now())
                    .set(Ticket::getUpdateTime, LocalDateTime.now()));
            log.warn("工单 {} AI 分析失败已达上限（{}），置为 FAILED", id, attempt);
        } else if (t != null) {
            ticketMapper.update(null, Wrappers.<Ticket>lambdaUpdate()
                    .eq(Ticket::getId, id)
                    .in(Ticket::getAiStatus, QUEUED, RUNNING)
                    .set(Ticket::getAiStatus, QUEUED)
                    .set(Ticket::getUpdateTime, LocalDateTime.now()));
            boolean published = analyzeTaskPublisher.publish(id, t.getTitle(), t.getDescription(), t.getFaultType(), attempt);
            log.info("工单 {} AI 分析失败，第 {} 次重试 requeued={}", id, attempt, published);
        }
        cacheService.delete(DETAIL_KEY + id);
        meterRegistry.counter("ticket.ai.result", "status", "RETRY").increment();
    }

    /**
     * 手动重新分析：仅「分析失败 / 已跳过」的工单，提交人或管理员可触发。
     *
     * 为什么需要它：ai_attempt 触顶后工单永久 FAILED，失败提示却写着「可稍后重新分析」，
     * 用户除了重开一张新工单没有别的出路（会丢历史与审计）。这里提供受控入口：
     * 重置 ai_attempt / ai_error 后重新投递，队列不可用时回退同步分析，保证入口始终可用。
     * 条件更新（eq ai_status）保证双击 / 并发调用只有一次生效。
     */
    public TicketResponse retryAnalysis(Long id) {
        Ticket t = ticketMapper.selectById(id);
        if (t == null) {
            throw BusinessException.notFound("工单不存在");
        }
        Long uid = userContext.getCurrentUserId();
        // 重新分析会真实消耗 LLM 额度：与提交同样的按用户限流，防止按钮连点把成本放大
        if (!rateLimiter.allow("ticket:rl:retry:" + uid, 5, Duration.ofMinutes(10))) {
            throw new BusinessException(429, "重新分析过于频繁，请稍后再试");
        }
        boolean admin = TicketUpdatePolicy.isAdmin(userContext.getCurrentRole());
        // data-scope=all 时 checkReadable 会放行他人工单，但重新分析是写操作，仍需本人或管理员
        if (!admin && !Objects.equals(t.getSubmitterId(), uid)) {
            throw new BusinessException(403, "无权操作该工单");
        }
        String fromAiStatus = t.getAiStatus();
        if (!FAILED.equals(fromAiStatus) && !"SKIPPED".equals(fromAiStatus)) {
            throw new BusinessException(409, "只有分析失败或已跳过的工单可以重新分析");
        }
        int rows = ticketMapper.update(null, Wrappers.<Ticket>lambdaUpdate()
                .eq(Ticket::getId, id)
                .eq(Ticket::getAiStatus, fromAiStatus)
                .set(Ticket::getAiStatus, asyncEnabled ? QUEUED : RUNNING)
                .set(Ticket::getAiAttempt, 0)
                .set(Ticket::getAiError, null)
                .set(Ticket::getAiFinishedAt, null)
                .set(Ticket::getUpdateTime, LocalDateTime.now()));
        if (rows == 0) {
            throw new BusinessException(409, "工单分析状态已变化，请刷新后重试");
        }
        cacheService.delete(DETAIL_KEY + id);
        log.info("工单 {} 重新提交 AI 分析 by uid={}（原状态 {}）", id, uid, fromAiStatus);

        Ticket fresh = ticketMapper.selectById(id);
        if (fresh == null) {
            throw BusinessException.notFound("工单不存在");
        }
        if (asyncEnabled) {
            boolean queued = analyzeTaskPublisher.publish(id, fresh.getTitle(), fresh.getDescription(),
                    fresh.getFaultType(), 0);
            if (!queued) {
                log.warn("工单 {} 重新分析入队失败，回退同步分析", id);
                runSyncAnalysis(fresh, fresh.getFaultType());
            }
        } else {
            runSyncAnalysis(fresh, fresh.getFaultType());
        }
        cacheService.delete(DETAIL_KEY + id);
        return detail(id);
    }

    /** 分页列表，可按状态过滤 */
    public Page<TicketListItem> list(long page, long size, String status) {
        return list(page, size, status, null, null);
    }

    /**
     * 分页列表：状态 + 创建时间范围过滤 + 数据权限。
     * 只查询列表需要的列，TEXT 字段不参与查询。
     */
    /**
     * 全文检索（第二阶段）：MySQL FULLTEXT + ngram，按相关度排序。
     * 数据范围与列表完全一致（own / dept / all），不会因为换了个查询入口就越权。
     */
    public Page<TicketListItem> search(String keyword, long page, long size) {
        if (keyword == null || keyword.isBlank()) {
            return list(page, size, null, null, null);
        }
        LambdaQueryWrapper<Ticket> wrapper = Wrappers.<Ticket>lambdaQuery()
                .select(Ticket::getId, Ticket::getTitle, Ticket::getFaultType, Ticket::getStatus,
                        Ticket::getPriority, Ticket::getSlaBreached, Ticket::getAiStatus,
                        Ticket::getSubmitterId, Ticket::getCreateTime)
                // {0} 由 MyBatis-Plus 做参数绑定，避免把用户输入拼进 SQL
                .apply("MATCH(title, description) AGAINST({0} IN NATURAL LANGUAGE MODE)", keyword.trim())
                .orderByDesc(Ticket::getCreateTime);
        if (scopeOwn()) {
            wrapper.eq(Ticket::getSubmitterId, userContext.getCurrentUserId());
        } else if (scopeDept()) {
            Set<Long> ids = deptScopeIds();
            if (ids.isEmpty()) {
                return new Page<>(Math.max(page, 1L), Math.min(Math.max(size, 1L), 100L), 0L);
            }
            wrapper.in(Ticket::getSubmitterId, ids);
        }
        Page<Ticket> result = ticketMapper.selectPage(pageOf(page, size), wrapper);
        Page<TicketListItem> rp = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        rp.setRecords(result.getRecords().stream().map(this::toListItem).collect(Collectors.toList()));
        return rp;
    }

    /**
     * 批量操作（第二阶段，仅管理员）：已拆分到 {@link TicketBatchService}。
     *
     * 拆分原因：批量逐条调用本类的 update()，而 update 标注了 @Transactional。
     * 若批量方法留在本类内部并用 this.update(...) 自调用，调用不经过 Spring AOP 代理，
     * 事务注解会完全失效（状态更新与 ticket_log 流水不在同一事务）。
     * 独立成 Bean 后跨 Bean 调用才会走代理，单条各自成事务。
     */
    /** CSV 导出（第二阶段）：同样受数据范围约束，最多 5000 行，避免把整库拉下来。 */
    public String exportCsv(String status, String dateFrom, String dateTo) {
        LambdaQueryWrapper<Ticket> wrapper = Wrappers.<Ticket>lambdaQuery()
                .select(Ticket::getId, Ticket::getTitle, Ticket::getStatus, Ticket::getPriority,
                        Ticket::getFaultType, Ticket::getSubmitterId, Ticket::getAssigneeId,
                        Ticket::getCreateTime, Ticket::getUpdateTime, Ticket::getAiStatus)
                .eq(status != null && !status.isBlank(), Ticket::getStatus, status)
                .orderByDesc(Ticket::getCreateTime)
                .last("LIMIT 5000");
        if (scopeOwn()) {
            wrapper.eq(Ticket::getSubmitterId, userContext.getCurrentUserId());
        } else if (scopeDept()) {
            Set<Long> ids = deptScopeIds();
            if (ids.isEmpty()) {
                return header();
            }
            wrapper.in(Ticket::getSubmitterId, ids);
        }
        applyDateRange(wrapper, dateFrom, dateTo);
        StringBuilder sb = new StringBuilder(header());
        for (Ticket t : ticketMapper.selectList(wrapper)) {
            sb.append(csv(t.getId())).append(',')
              .append(csv(t.getTitle())).append(',')
              .append(csv(t.getStatus())).append(',')
              .append(csv(t.getPriority())).append(',')
              .append(csv(t.getFaultType())).append(',')
              .append(csv(t.getSubmitterId())).append(',')
              .append(csv(t.getAssigneeId())).append(',')
              .append(csv(t.getCreateTime())).append(',')
              .append(csv(t.getUpdateTime())).append(',')
              .append(csv(t.getAiStatus())).append('\n');
        }
        return sb.toString();
    }

    private static String header() {
        // 带 BOM，Excel 打开中文不乱码
        return "\uFEFFid,title,status,priority,faultType,submitterId,assigneeId,createTime,updateTime,aiStatus\n";
    }

    /** CSV 字段转义：含逗号/引号/换行时加引号并把内部引号翻倍。 */
    private static String csv(Object value) {
        if (value == null) {
            return "";
        }
        String s = String.valueOf(value);
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    public Page<TicketListItem> list(long page, long size, String status, String dateFrom, String dateTo) {
        LambdaQueryWrapper<Ticket> wrapper = Wrappers.<Ticket>lambdaQuery()
                .select(Ticket::getId, Ticket::getTitle, Ticket::getFaultType, Ticket::getStatus,
                        Ticket::getPriority, Ticket::getSlaBreached, Ticket::getAiStatus,
                        Ticket::getSubmitterId, Ticket::getCreateTime)
                .eq(status != null && !status.isBlank(), Ticket::getStatus, status)
                .orderByDesc(Ticket::getCreateTime);
        if (scopeOwn()) {
            wrapper.eq(Ticket::getSubmitterId, userContext.getCurrentUserId());
        } else if (scopeDept()) {
            Set<Long> ids = deptScopeIds();
            if (ids.isEmpty()) {
                // 未分配部门：返回空页而不是全量，避免「没部门 = 看全部」的越权
                return new Page<>(Math.max(page, 1L), Math.min(Math.max(size, 1L), 100L), 0L);
            }
            wrapper.in(Ticket::getSubmitterId, ids);
        }
        applyDateRange(wrapper, dateFrom, dateTo);

        Page<Ticket> result = ticketMapper.selectPage(pageOf(page, size), wrapper);
        Page<TicketListItem> rp = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        rp.setRecords(result.getRecords().stream().map(this::toListItem).collect(Collectors.toList()));
        return rp;
    }

    /** 详情（带 60s 缓存；缓存读取后仍做数据权限校验，避免越权读到他人数据） */
    public TicketResponse detail(Long id) {
        String key = DETAIL_KEY + id;
        TicketResponse cached = cacheService.get(key, TicketResponse.class);
        if (cached != null) {
            checkReadable(cached);
            return maskSimilar(cached);
        }
        Ticket t = ticketMapper.selectById(id);
        if (t == null) {
            throw BusinessException.notFound("工单不存在");
        }
        TicketResponse resp = toResponse(t);
        cacheService.set(key, resp, DETAIL_TTL);
        checkReadable(resp);
        return maskSimilar(resp);
    }

    /**
     * 相似工单可见性过滤：Milvus 的相似检索是全局的，会把**别人**的工单塞进 this 工单的
     * 「相似历史工单」，违反数据范围。这里按 submitter_id 做读取侧二次过滤。
     *
     * 过滤口径与列表/详情完全一致：
     * - data-scope=own（默认）：非管理员只看自己提交的；
     * - data-scope=dept：非管理员只看本部门 + 下级部门内用户提交的；
     * - 管理员 / data-scope=all：不过滤。
     *
     * 为什么放在读取侧而不是写缓存前：缓存按工单 ID 存一份，如果按用户过滤后写缓存，
     * 管理员先访问就会把「未过滤」的结果留给员工（反之亦然）。读取侧过滤对两种角色都正确。
     */
    private TicketResponse maskSimilar(TicketResponse resp) {
        boolean own = scopeOwn();
        boolean dept = !own && scopeDept();
        if (!own && !dept) {
            return resp;
        }
        String raw = resp.getSimilarTickets();
        if (raw == null || raw.isBlank() || "[]".equals(raw.trim())) {
            return resp;
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (!root.isArray()) {
                resp.setSimilarTickets("[]");
                return resp;
            }
            if (root.isEmpty()) {
                return resp;
            }
            List<Long> ids = new ArrayList<>();
            for (JsonNode item : root) {
                long sid = item.path("id").asLong(0L);
                if (sid > 0L) {
                    ids.add(sid);
                }
            }
            if (ids.isEmpty()) {
                resp.setSimilarTickets("[]");
                return resp;
            }
            // dept 模式下可见提交人集合；为空表示什么都看不到（用户未分配部门），此时全部过滤掉
            Set<Long> deptIds = dept ? deptScopeIds() : null;
            Long uid = userContext.getCurrentUserId();
            // 只取 id + submitter_id：相似工单的 description / ai_suggestion / similar_tickets 都是 TEXT，
            // 用 selectBatchIds 会把这些大字段整列拉回内存，而这里只需要判断归属。
            Set<Long> visible = ticketMapper.selectList(Wrappers.<Ticket>lambdaQuery()
                            .select(Ticket::getId, Ticket::getSubmitterId)
                            .in(Ticket::getId, ids)).stream()
                    .filter(t -> dept
                            ? deptIds.contains(t.getSubmitterId())
                            : Objects.equals(t.getSubmitterId(), uid))
                    .map(Ticket::getId)
                    .collect(Collectors.toSet());
            // 始终按白名单重建：格式异常或重复 ID 也不能让原始条目绕过过滤。
            ArrayNode kept = objectMapper.createArrayNode();
            for (JsonNode item : root) {
                if (visible.contains(item.path("id").asLong(0L))) {
                    kept.add(item);
                }
            }
            resp.setSimilarTickets(objectMapper.writeValueAsString(kept));
        } catch (Exception e) {
            // 解析失败时宁可少展示：相似工单是参考信息，不能因格式异常把内容漏给别人
            log.warn("工单 {} 相似结果可见性过滤失败，按空处理：{}", resp.getId(), e.getMessage());
            resp.setSimilarTickets("[]");
        }
        return resp;
    }

    /**
     * AI 分析进度轮询的轻量端点：只返回 {id, aiStatus, aiError}，
     * 前端每 2 秒拉一次，终态后再调详情接口刷新完整内容。
     */
    public Map<String, Object> aiStatus(Long id) {
        Ticket t = ticketMapper.selectOne(Wrappers.<Ticket>lambdaQuery()
                .select(Ticket::getId, Ticket::getSubmitterId, Ticket::getAiStatus, Ticket::getAiError)
                .eq(Ticket::getId, id));
        if (t == null) {
            throw BusinessException.notFound("工单不存在");
        }
        checkReadable(t);
        Map<String, Object> resp = new HashMap<>();
        resp.put("id", t.getId());
        resp.put("aiStatus", t.getAiStatus());
        resp.put("aiError", t.getAiError());
        return resp;
    }

    /**
     * 更新：状态流转 / 指派 / 修正故障类型 / 填写处理结果。
     * 字段级权限（TicketUpdatePolicy）+ 状态机 + 乐观锁 + 真正的增量更新 + 审计。
     */
    @Transactional
    public TicketResponse update(Long id, TicketUpdateRequest req) {
        Ticket t = ticketMapper.selectById(id);
        if (t == null) {
            throw BusinessException.notFound("工单不存在");
        }
        checkReadable(t);

        String fromStatus = t.getStatus();
        Long uid = userContext.getCurrentUserId();
        TicketUpdatePolicy.check(userContext.getCurrentRole(),
                Objects.equals(t.getSubmitterId(), uid), fromStatus, req);

        String targetStatus = req.getStatus() != null ? req.getStatus() : fromStatus;
        boolean statusChanged = !targetStatus.equals(fromStatus);
        if (statusChanged) {
            if (!TicketStateMachine.isValidStatus(targetStatus)) {
                throw BusinessException.badRequest("非法工单状态：" + targetStatus
                        + "，可选 " + TicketStateMachine.allStatuses());
            }
            if (!TicketStateMachine.canTransit(fromStatus, targetStatus)) {
                throw new BusinessException(409,
                        "不允许的状态流转：" + fromStatus + " → " + targetStatus);
            }
        }
        String faultType = normalizeFaultType(req.getFaultType());
        if (req.getFaultType() != null && !req.getFaultType().isBlank() && faultType == null) {
            throw BusinessException.badRequest("非法故障类型：" + req.getFaultType());
        }
        // 处理人必须真实存在：否则可以把工单指派给不存在的用户 ID，
        // 通知会发给无效用户，且工单永远停在「已指派但无人处理」的状态。
        // （不限制角色：当前只有 admin/employee 两种，指派给谁属于业务策略而非权限问题。）
        if (req.getAssigneeId() != null && userMapper.selectById(req.getAssigneeId()) == null) {
            throw BusinessException.badRequest("处理人不存在：" + req.getAssigneeId());
        }
        String resolution = req.getResolution() == null || req.getResolution().isBlank()
                ? null : req.getResolution().trim();
        boolean priorityChanged = req.getPriority() != null
                && !req.getPriority().equalsIgnoreCase(t.getPriority());
        boolean assigneeChanged = req.getAssigneeId() != null
                && !Objects.equals(req.getAssigneeId(), t.getAssigneeId());
        boolean anything = statusChanged || req.getAssigneeId() != null || faultType != null
                || resolution != null || priorityChanged;

        if (anything) {
            Integer expectedVersion = req.getVersion() != null ? req.getVersion() : t.getVersion();
            LambdaUpdateWrapper<Ticket> patch = Wrappers.<Ticket>lambdaUpdate()
                    .eq(Ticket::getId, id)
                    .eq(Ticket::getVersion, expectedVersion)
                    .set(Ticket::getUpdateTime, LocalDateTime.now())
                    .setSql("version = version + 1");
            if (statusChanged) {
                patch.set(Ticket::getStatus, targetStatus);
            }
            if (req.getAssigneeId() != null) {
                patch.set(Ticket::getAssigneeId, req.getAssigneeId());
            }
            if (priorityChanged) {
                patch.set(Ticket::getPriority, normalizePriority(req.getPriority()));
                // 已超时的工单不重算时限：超时是既成事实，改优先级不能把红标洗掉
                if (t.getSlaBreached() == null || t.getSlaBreached() == 0) {
                    patch.set(Ticket::getSlaDueAt, slaService.computeDue(LocalDateTime.now(), req.getPriority()));
                }
            }
            if (faultType != null) {
                patch.set(Ticket::getFaultType, faultType);
            }
            if (resolution != null) {
                patch.set(Ticket::getResolution, resolution);
            }
            int rows = ticketMapper.update(null, patch);
            if (rows == 0) {
                throw new BusinessException(409, "工单已被他人修改，请刷新后重试");
            }
            if (statusChanged) {
                TicketLog logRow = new TicketLog();
                logRow.setTicketId(id);
                logRow.setFromStatus(fromStatus);
                logRow.setToStatus(targetStatus);
                logRow.setOperatorId(uid);
                logRow.setRemark(truncate(resolution, 500));
                logRow.setCreateTime(LocalDateTime.now());
                ticketLogMapper.insert(logRow);
            }
            cacheService.delete(DETAIL_KEY + id);

            // 通知（第一阶段）：指派给处理人、状态变更通知提交人。失败不影响主流程
            try {
                if (assigneeChanged) {
                    notificationService.notify(req.getAssigneeId(), id, "ASSIGNED",
                            "工单 #" + id + " 已指派给你", "「" + t.getTitle() + "」请及时处理。");
                }
                if (statusChanged) {
                    notificationService.notify(t.getSubmitterId(), id, "STATUS_CHANGED",
                            "工单 #" + id + " 状态已更新", "「" + t.getTitle() + "」当前状态：" + targetStatus);
                }
            } catch (Exception e) {
                log.warn("工单 {} 通知发送失败：{}", id, e.getMessage());
            }

            // 状态 / 故障类型变化后同步向量库标量（异步，失败不影响业务）
            Ticket snapshot = new Ticket();
            snapshot.setId(id);
            snapshot.setTitle(t.getTitle());
            snapshot.setDescription(t.getDescription());
            snapshot.setStatus(statusChanged ? targetStatus : fromStatus);
            snapshot.setFaultType(faultType != null ? faultType : t.getFaultType());
            if (statusChanged || faultType != null) {
                vectorSyncService.syncAsync(snapshot);
            }
        }
        Ticket fresh = ticketMapper.selectById(id);
        return maskSimilar(toResponse(fresh != null ? fresh : t));
    }

    /** 数据范围：own（默认）时非管理员只能看自己的工单；all 为回滚开关 */
    private boolean scopeOwn() {
        if ("all".equalsIgnoreCase(dataScope) || scopeDept()) {
            return false;
        }
        return !TicketUpdatePolicy.isAdmin(userContext.getCurrentRole());
    }

    /** 第二阶段：data-scope=dept 时可见范围是「本部门 + 下级部门」的工单。 */
    private boolean scopeDept() {
        return "dept".equalsIgnoreCase(dataScope)
                && !TicketUpdatePolicy.isAdmin(userContext.getCurrentRole());
    }

    /** 部门范围下的可见提交人集合；为空表示什么都看不到（用户未分配部门）。 */
    private Set<Long> deptScopeIds() {
        return rbacService.deptScopeUserIds(userContext.getCurrentUserId());
    }

    private void checkReadable(TicketResponse resp) {
        if (scopeDept()) {
            if (!deptScopeIds().contains(resp.getSubmitterId())) {
                throw new BusinessException(403, "无权访问该工单");
            }
            return;
        }
        if (!scopeOwn()) {
            return;
        }
        if (!Objects.equals(resp.getSubmitterId(), userContext.getCurrentUserId())) {
            throw new BusinessException(403, "无权访问该工单");
        }
    }

    private void checkReadable(Ticket t) {
        if (scopeDept()) {
            if (!deptScopeIds().contains(t.getSubmitterId())) {
                throw new BusinessException(403, "无权访问该工单");
            }
            return;
        }
        if (!scopeOwn()) {
            return;
        }
        if (!Objects.equals(t.getSubmitterId(), userContext.getCurrentUserId())) {
            throw new BusinessException(403, "无权操作该工单");
        }
    }

    /** 页码与页大小兜底：page<1 归 1，size 钳制到 [1, 100] */
    private <T> Page<T> pageOf(long page, long size) {
        long safePage = Math.max(page, 1L);
        long safeSize = Math.min(Math.max(size, 1L), MAX_PAGE_SIZE);
        return new Page<>(safePage, safeSize);
    }

    /** 日期范围过滤；格式非法时返回 400 而不是静默忽略（否则用户以为过滤生效了） */
    private void applyDateRange(LambdaQueryWrapper<Ticket> wrapper, String dateFrom, String dateTo) {
        try {
            if (dateFrom != null && !dateFrom.isBlank()) {
                wrapper.ge(Ticket::getCreateTime, LocalDate.parse(dateFrom.trim()).atStartOfDay());
            }
            if (dateTo != null && !dateTo.isBlank()) {
                wrapper.le(Ticket::getCreateTime, LocalDate.parse(dateTo.trim()).atTime(LocalTime.MAX));
            }
        } catch (Exception e) {
            throw BusinessException.badRequest("日期格式应为 yyyy-MM-dd");
        }
    }

    private TicketListItem toListItem(Ticket t) {
        TicketListItem item = new TicketListItem();
        BeanUtils.copyProperties(t, item);
        return item;
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 空串归一为 null；非法类型返回 null 并由调用方决定是否报错 */
    /** 优先级归一化：空值按 MEDIUM，非法值直接 400（避免脏数据进库）。 */
    private static String normalizePriority(String raw) {
        if (raw == null || raw.isBlank()) {
            return "MEDIUM";
        }
        String p = raw.trim().toUpperCase();
        if (!List.of("LOW", "MEDIUM", "HIGH", "URGENT").contains(p)) {
            throw BusinessException.badRequest("非法优先级：" + raw);
        }
        return p;
    }

    /**
     * 告警自动建单（第一阶段）。返回 null 表示幂等命中（同一告警已有未关闭工单）。
     *
     * 与手工提交的区别：提交人是系统账号（app.alert.system-user-id），
     * 来源标记 ALERT，并用告警指纹做幂等键——Alertmanager 会重复推送同一告警，
     * 没有幂等键会在一次抖动里刷出几十张工单。
     */
    public Ticket createFromAlert(String title, String description, String priority,
                                  String externalKey, Long systemUserId) {
        Ticket existing = ticketMapper.selectOne(Wrappers.<Ticket>lambdaQuery()
                .eq(Ticket::getExternalKey, externalKey)
                .ne(Ticket::getStatus, "CLOSED")
                .last("LIMIT 1"));
        if (existing != null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        Ticket t = new Ticket();
        t.setTitle(truncate(title, 200));
        t.setDescription(description == null ? "" : description);
        t.setPriority(normalizePriority(priority));
        t.setStatus(TicketStateMachine.PENDING);
        t.setSubmitterId(systemUserId);
        t.setAiStatus(asyncEnabled ? QUEUED : RUNNING);
        t.setAiAttempt(0);
        t.setSource("ALERT");
        t.setExternalKey(externalKey);
        t.setSlaDueAt(slaService.computeDue(now, t.getPriority()));
        t.setSlaBreached(0);
        t.setCreateTime(now);
        t.setUpdateTime(now);
        ticketMapper.insert(t);
        meterRegistry.counter("ticket.submitted").increment();
        if (asyncEnabled && !analyzeTaskPublisher.publish(t.getId(), t.getTitle(), t.getDescription(), null, 0)) {
            log.warn("告警工单 {} 入队失败，保留 QUEUED 等待补偿任务", t.getId());
        }
        return t;
    }

    private static String normalizeFaultType(String faultType) {
        if (faultType == null) {
            return null;
        }
        String v = faultType.trim().toLowerCase();
        if (v.isEmpty()) {
            return null;
        }
        return VALID_FAULT_TYPES.contains(v) ? v : null;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 实体转响应，并把 Agent 返回的混合相似结果拆成两个字段：
     * - similarTickets：仅历史工单
     * - similarKnowledge：仅知识库条目（extra.category = knowledge）
     */
    private TicketResponse toResponse(Ticket t) {
        TicketResponse resp = new TicketResponse();
        BeanUtils.copyProperties(t, resp);
        splitSimilar(resp);
        return resp;
    }

    private void splitSimilar(TicketResponse resp) {
        String raw = resp.getSimilarTickets();
        if (raw == null || raw.isBlank()) {
            resp.setSimilarKnowledge("[]");
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (!root.isArray()) {
                resp.setSimilarKnowledge("[]");
                return;
            }
            ArrayNode tickets = objectMapper.createArrayNode();
            ArrayNode knowledge = objectMapper.createArrayNode();
            for (JsonNode item : root) {
                if ("knowledge".equals(item.path("extra").path("category").asText())) {
                    knowledge.add(item);
                } else {
                    tickets.add(item);
                }
            }
            resp.setSimilarTickets(objectMapper.writeValueAsString(tickets));
            resp.setSimilarKnowledge(objectMapper.writeValueAsString(knowledge));
        } catch (Exception e) {
            log.warn("工单 {} 相似结果解析失败，按原始文本返回：{}", resp.getId(), e.getMessage());
            resp.setSimilarKnowledge("[]");
        }
    }
}
