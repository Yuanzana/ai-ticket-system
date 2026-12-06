# 智能工单 —— IT 运维工单智能 Agent（三端整合版）

Vue3 前端 + SpringBoot 后端 + FastAPI Agent（LangChain + Milvus）完整闭环，配套 Nginx 统一入口与 Prometheus + Grafana 可观测性。

| 目录 | 说明 |
|---|---|
| `frontend/` | Vue3 + Element Plus，开发端口 5173；生产由 Nginx 托管 `dist`（端口 80） |
| `backend/` | SpringBoot + Sa-Token JWT + MyBatis-Plus + Flyway，端口 8080（context-path `/api`），管理口 8081 |
| `agent/` | FastAPI + LangChain + Milvus，端口 8000（前缀 `/agent`）；Worker 指标口 8001 |
| `deploy/` | `redis/`、`nginx/`、`observability/` 三组容器编排 |
| `db/` | 建表脚本与 Flyway 迁移说明（**唯一 schema 来源是 Flyway**：`db/migration/V1~V6`；`db/ticket_agent_init.sql` 只是「不启动后端也要先有账号」的可选捷径，不要与 Flyway 混用） |
| `scripts/final-acceptance.ps1` | 全链路验收脚本（安全 / 权限 / 幂等 / 乐观锁 / 异步分析） |
| `架构评审与优化清单.md` | 架构评审（A–J 共 82 项）与本次改造对照 |

## 端口一览

| 组件 | 端口 | 说明 |
|---|---|---|
| Nginx | 80 | 前端静态 + `/api/` 反代；不暴露 `/agent`、`/actuator`、`/api/internal` |
| Vite dev | 5173 | 开发期热更新 |
| SpringBoot | 8080 | 业务 API（`/api/**`） |
| SpringBoot 管理口 | 8081 | `/actuator/health`、`/actuator/prometheus`（仅本机） |
| FastAPI Agent | 8000 | `/agent/**`（需 `X-Internal-Token`）、`/health`、`/metrics` |
| Agent Worker | 8001 | `/metrics`（Prometheus 指标） |
| Redis（共享） | 6380 | 后端缓存 / 令牌黑名单 / 限流 / 分布式锁 / 幂等键 / AI 任务 Stream；Agent 只用它消费队列；**已启用 requirepass**（`REDIS_PASSWORD`） |
| Redis（Agent 独占） | 6381 | 对话记忆 / 分析结果缓存 / RAG 缓存；`noeviction` + 密码，只有 Agent API / Worker 连接 |
| Milvus | 19530 / 9091 | 向量库 / 健康检查 |
| Prometheus / Grafana | 9090 / 3000 | 默认只绑定 127.0.0.1 |
| redis-exporter | 9121 | Redis 指标 |

## 快速开始

```powershell
# 0. 一键初始化：前端依赖 + Agent 虚拟环境（仅首次）
.\初始化环境.ps1

# 1. 基础设施（Redis + Milvus + Nginx + Prometheus + Grafana 一次拉起）
#    两个 Redis 口令必须显式设置，并与 agent/.env 中的 URL 保持一致
$env:REDIS_PASSWORD = '<共享 Redis 口令>'
$env:AGENT_REDIS_PASSWORD = '<Agent Redis 口令>'
docker compose up -d

# 2. 构建前端（Nginx 托管 frontend/dist，改前端后重新执行）
cd frontend; npm run build; cd ..

# 3. 后端（新终端）—— 首次启动 Flyway 自动建表/补索引/种子账号
#    密钥占位符没有默认值，本机开发必须启用 dev profile。
#    dev 的密钥值放在**不入库**的 config/application-dev-local.yml，首次需从模板复制：
#      cp config/application-dev-local.yml.example config/application-dev-local.yml
#    然后按本机情况填值（DB 口令 / Redis 口令 / INTERNAL_TOKEN / JWT_SECRET）。
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=dev

# 4. Agent API（新终端）
cd agent
.\.venv\Scripts\python.exe main.py

# 5. Agent Worker（新终端，异步分析消费者；不启动时工单会停留在「排队中」）
cd agent
.\.venv\Scripts\python.exe -m app.worker

# 6. 开发期前端（可选，生产走 Nginx 80）
cd frontend
npm run dev
```

- 应用入口：http://localhost/ （Nginx）或 http://localhost:5173/ （Vite）
- Grafana：http://localhost:3000 （admin / admin，首次登录后请改密）；仪表盘「智能工单 · 全链路总览」已自动装配
- Prometheus：http://localhost:9090/targets 可查看各抓取目标状态
- 演示账号：员工 `employee / 123456`，管理员 `admin / admin123`（登录页仅在 dev 模式预填）

## 环境变量与密钥

后端 `application.yml` 与 Agent `.env` 都支持环境变量覆盖，**生产环境务必通过环境变量注入，不要把真实值写回仓库**。

| 变量 | 作用 | 默认 |
|---|---|---|
| `DB_PASSWORD` | MySQL 密码 | **无默认值**：缺失即启动失败；本机开发用 `dev` profile |
| `REDIS_HOST` / `REDIS_PORT` | Redis 地址 | 127.0.0.1 / 6380 |
| `REDIS_PASSWORD` | 共享 Redis 口令（6380 监听 0.0.0.0，无口令等于把任务队列与令牌黑名单交给局域网）；**后端、compose、`agent/.env` 三处必须一致** | **无默认值**：缺失即拒绝启动 |
| `JWT_SECRET` | Sa-Token JWT 签名密钥（仅后端使用） | **无默认值**：生产必须注入 |
| `INTERNAL_TOKEN` | 后端 ↔ Agent 服务间鉴权（两端必须一致） | **无默认值**：生产必须注入 |
| `AGENT_BASE_URL` | 后端访问 Agent 的地址 | http://localhost:8000 |
| `MAPPER_LOG_LEVEL` | MyBatis SQL 日志级别 | info |
| `AGENT_REDIS_PASSWORD` | Agent 独占 Redis 密码（compose 与 `agent/.env` 的 `AGENT_REDIS_URL` 同源） | **无默认值**：缺失即拒绝启动 |
| `MYSQL_RO_PASSWORD` | Agent 查工单库用的只读账号 `ticket_ro` 的密码（写在 `agent/.env`） | 无（留空则关闭 SQL 统计工具） |
| `MCP_PROMETHEUS_ENABLED` / `WEB_SEARCH_ENABLED` | 对话 Agent 是否启用 Prometheus 只读 MCP（需本机 `uv`）/ DeepSeek 联网搜索（按次计费） | true / true |
| `BIND_ADDR` | 监控端口绑定地址（compose） | 127.0.0.1 |
| `GRAFANA_ADMIN_PASSWORD` | Grafana 初始密码 | admin |

Agent 侧完整变量见 `agent/.env.example`（复制为 `.env`）。生成新密钥：
`python -c "import secrets;print(secrets.token_hex(32))"`。

## 部署到新机器

0. **准备密钥**（生产必做，缺一不可）：设置 `DB_PASSWORD` `JWT_SECRET` `INTERNAL_TOKEN` `REDIS_PASSWORD` `AGENT_REDIS_PASSWORD`；
   两端口令必须一致（后端 `application.yml` ↔ `agent/.env`），生成方式见下方「生成新密钥」
1. 安装 Docker Desktop、**JDK 25**（`backend/pom.xml` 的 `java.version=25`，CI 也用 25；JDK 17 无法编译）、Maven、Node 18+、MySQL 8、Python 3.11+
2. **建库交给 Flyway**：创建空库 `ticket_agent` 即可，后端首次启动会按 `V1~V7` 自动建表、补索引、写入种子账号并清洗历史审计数据。
   `db/ticket_agent_init.sql` 仅用于「不启动后端也要先有账号」的场景；两套不要混用，避免 schema 漂移
3. 复制 `agent\.env.example` 为 `agent\.env`，填入 LLM Key；设置 `INTERNAL_TOKEN` / `JWT_SECRET` 环境变量（两端一致）
4. `docker compose up -d` → `npm run build` → 按上面顺序启动后端 / Agent / Worker
5. 设置 `MYSQL_PASSWORD` / `REDIS_PASSWORD` 后执行 `.\scripts\final-acceptance.ps1` 做全链路验收

## 关键约定（改配置前必读）

详见 `agent\启动指南.md`。核心几条：

- **身份只认令牌**：前端不再传 `X-User-Id/X-User-Role` 头；Agent 工具回调后端时透传**用户自己的**令牌，权限在工具执行点再次校验。
- **服务间鉴权**：后端调 Agent 全部带 `X-Internal-Token`，Agent 未配置令牌返回 503、令牌错误返回 401。
- **写操作需确认**：AI 对话中的修改工单只生成「待确认操作」，前端展示确认按钮，用户点击后才以本人令牌执行 `PUT /api/ticket/{id}`。
- **对话记忆与会话列表**：每个会话（前端 `sessionId`）最近 10 轮存在 Agent 独占 Redis（`chat:session:{sessionId}`），每个用户最多保留 **5 个会话**（`chat:user:{uid}:sessions`，最近使用在前，超出自动删最早的），7 天无对话过期。页面左侧列出最近会话可点击切换，刷新后回到上次会话；「新建会话」不再删除旧会话，列表项可单独删除；会话按用户归属，别人即使拿到 sessionId 也读不到。记忆只存正文，不存工具报文。
- **对话 Agent 的 12 个工具**：工单 4 个（查列表 / 查详情 / 申请修改（需用户确认）/ 检索知识库）+ Prometheus 只读 5 个（即时/区间查询、列指标、指标元数据、抓取目标）+ 工单库只读 SQL 统计 1 个（**仅管理员装配**：它直连数据库会绕过后端数据范围，配专用只读账号 + 自动 LIMIT 200 + 禁止 `user` 表 `SELECT *`，避免口令哈希外泄。账号侧也已收紧到数据库层：`user` 表只给列级授权、不含 `password`）+ 联网搜索 / 读网页 2 个（DeepSeek Search，按次计费）。所有新增工具都是只读；Prometheus 工具经 `uvx` 拉起独立子进程提供，没装 `uv` 或设 `MCP_PROMETHEUS_ENABLED=false` 时对话照常。
- **审计参数摘要脱敏**：`@AuditLog` 的参数摘要会递归把敏感键名（password / token / secret / credential / apiKey 等，大小写不敏感，含嵌套对象与数组）的值替换为 `***`。
  若某个接口把敏感值作为**裸参数**传入（没有键名可匹配），必须显式标 `@AuditLog(params = false)`。
  历史数据由 Flyway `V7__redact_audit_secrets.sql` 清洗（登录动作的 detail 置空 + 任何含 password/token 键名的 detail 置空）。
  **⚠ 清洗不能撤销已发生的泄露**，处置状态：
  - ① **只读账号已加固**：`ticket_ro` 已轮换口令，并把授权从「整库 SELECT」收紧为「`user` 表仅列级授权、不含 `password`」——
    口令哈希在数据库层就不可读，不再只依赖 Agent 侧的应用层 SQL 校验。重建库后用
    `.\scripts\setup-ticket-ro.ps1` 重新生成（它会打印需要写进 `agent/.env` 的 `MYSQL_RO_PASSWORD`）。
  - ② **备份**：仓库内 `backups/` 无历史备份文件；若在别处做过 `scripts/backup.ps1` 备份，需自行清理或加密。
  - ③ **用户口令**：种子账号（`employee/123456`、`admin/admin123`）是公开文档化的演示口令，且 `user` 表存的是 PBKDF2 哈希。
    正式部署前应逐个改口令（`POST /api/user/password`）；演示环境是否轮换由维护者决定（会连带影响本 README、验收脚本与登录页预填）。
- **请求体解析异常不记原文**：Spring / Jackson 的解析异常常带原始 body 片段，会把登录口令写进后端日志，因此该类异常只记异常类型。
- **字段级权限**：管理员可改全部；提交人只能把「已解决」的工单确认关闭（`RESOLVED → CLOSED`）。处理人（`assigneeId`）必须是真实存在的用户。
- **修改口令**：`POST /api/user/password`（`{oldPassword, newPassword}`），校验原口令 → 写新 PBKDF2 哈希 → 吊销当前令牌，要求重新登录。新口令至少 8 位、不能是纯数字或弱口令黑名单里的值。
  JWT 无状态模式下只能吊销本次请求携带的令牌，其他设备的令牌仍可用至自然过期；需要「改密即全端下线」请开启 `app.auth.single-login=true`。
- **限流口径**：滑动窗口（Lua 原子）+ Redis 故障时的进程内兜底。登录分两个维度 —— IP 维度统计全部尝试（5 分钟 30 次），
  账号维度**只统计失败**（15 分钟 10 次，成功登录不消耗配额；不存在的账号用独立键，避免探测用户名消耗真实账号的配额）。
  Redis 不可用时不再 fail-open，而是退回进程内计数并打 WARN。
- **附件校验**：content-type 白名单 + **文件头魔数** + 扩展名匹配三重校验（客户端声明的 content-type 不可信）；
  下载强制 `Content-Disposition: attachment` 与 `X-Content-Type-Options: nosniff`。
- **审计 IP**：只有直连对端是可信代理（`app.security.trusted-proxies`，默认本机回环）时才采信 `X-Forwarded-For`，
  且取「最右的非可信地址」；绕过 Nginx 直连 8080 的请求一律记 `remoteAddr`。
- **HTTPS**：默认只监听 80；执行 `.\scripts\enable-https.ps1` 可一键生成自签证书并启用 443（生产请换正式证书）。
  `nginx.conf` 已加 CSP（`script-src 'self'`），若升级前端后出现脚本报错，先临时放宽再定位。
- **similar 字段是 JSON 字符串**：后端 `toString` 落库 / 前端 `JSON.parse`，不要改成数组。
- **降级设计**：Milvus / LLM / Agent 任一缺席都不阻塞主流程。

## 异步分析与补偿

- 提交工单后立即返回 `aiStatus=QUEUED`，由 Worker 消费 Redis Stream 并带 `X-Internal-Token` 回调 `POST /api/internal/ticket/{id}/ai-result`；前端详情页每 2 秒轮询轻量接口 `GET /api/ticket/{id}/ai-status`。
- 队列不可用时自动回退同步分析。补偿任务每分钟扫描一次，**只补投、不判死**：
  - `QUEUED` 超过 120 秒未被消费（Worker 全停 / 消息已被裁剪）→ 重新投递；
  - `RUNNING` 超过 300 秒未完成 → 只把状态退回 `QUEUED`，**不另外投递** —— 原消息仍在 Stream 的
    Pending List 里，由 Worker 的 `XAUTOCLAIM`（`analyze_claim_idle_ms=240s`）接管重投。
    两套机制阈值接近，同时投递会让同一次失败被分析两遍（LLM 成本翻倍）。
  - `ai_attempt` 只由 Worker 的 `RETRY` 回调累加，达到 `max-attempt` 时由 `TicketService.scheduleRetry` 置 FAILED。
- 失败后可在详情页点「重新分析」（`POST /api/ticket/{id}/ai-retry`，提交人或管理员，仅 FAILED / SKIPPED 可用）：重置计数与错误原因后重新投递，队列不可用时回退同步分析。
- Worker 的 RETRY 回调带本次消费的 `attempt`，后端按「库里 attempt 相等」条件更新，重复投递（Stream 至少一次语义）不会重复计数或多投递任务。
- Worker 回报给后端的 `ai_error` 只含用户可读的固定文案，异常原文留在 Worker 日志里（避免把 URL / 主机名 / 密钥片段透给提交人）。
- 知识向量化采用 MySQL Outbox（`vector_task`）：保存只落库 + 入队，Worker 异步写入 Milvus，每日 02:00 对账，也可由管理员 `POST /api/knowledge/reconcile` 手动触发。
- Redis 淘汰策略为 `volatile-lru`：只淘汰带 TTL 的缓存，任务 Stream 与黑名单不会被淘汰；Agent 独占 Redis 为 `noeviction`：记忆与结果缓存只靠 TTL 过期。

## 可观测性

- 全链路 `traceId`：后端 `TraceIdFilter` 写入 MDC 与响应头 `X-Trace-Id`，透传到 Agent 与 Worker 日志，排障时用一个 ID 串起三端。
- 后端 `/actuator/prometheus`（8081）：HTTP 延迟分位、JVM、Hikari、`ticket_submitted_total`、`ticket_ai_result_total{status}`、Agent 健康指示器。
- Agent `/metrics`（8000）与 Worker `/metrics`（8001）：接口耗时、`ai_tasks_total{status}`、`ai_task_duration_seconds`。
- Grafana 仪表盘文件：`deploy/observability/grafana/dashboards/ticket-agent.json`，含概览 / 后端 / AI 链路 / Redis 四个分区。

## 注意

- `agent\.env` 含 DeepSeek API Key 与内部令牌，`.gitignore` 已排除，请勿外传；交付包里不要带 `.env`。
- **profile 约定**：`application.yml` 的密钥占位符没有默认值，缺环境变量即启动失败；
  本机开发/本地验收用 `--spring.profiles.active=dev`，**dev 的密钥值放在不入库的 `backend/config/application-dev-local.yml`**
  （从 `config/application-dev-local.yml.example` 复制后填本机值）；生产禁止启用 dev。
  `SecretGuard` 除了拦「与仓库公开值相同」外，还会拦弱口令（短于 8 位 / 短于 32 位的签名密钥 / 常见弱口令字典）。
- Agent API 与 Worker 启动后会在后台预热嵌入模型（约 10–12 秒）。
- 若 6379 被旧版 Redis 占用，后端与 Agent 必须使用 6380（已固化在配置默认值中）。
- 共享 Redis 从「无密码」升级为 requirepass 后，第一次必须 `docker compose up -d redis redis-exporter` 重建容器，
  并确认后端 `REDIS_PASSWORD`、`agent/.env` 的 `REDIS_URL`、`deploy/redis` 的默认值三者一致，否则启动即报 NOAUTH。
- Milvus 镜像若需重拉：`docker pull docker.m.daocloud.io/milvusdb/milvus:v2.6.0` 后 tag 回 `milvusdb/milvus:v2.6.0`。
