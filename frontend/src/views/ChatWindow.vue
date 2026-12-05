<!--
  AI 助手：左侧会话列表 + 右侧对话区 + 底部输入条。

  设计取舍：
  - 全站 emoji 换成 Element 图标：emoji 跨平台渲染不一致，且与企业后台调性冲突；
  - 快捷能力卡不再用 7 种颜色区分：颜色只承载语义，装饰性配色会让界面显得嘈杂；
  - 工具调用链改为中性底 + 单色边，状态只用标签表达，避免「橙蓝绿红」堆在一起；
  - 用户气泡用浅蓝底深色字（不是高饱和蓝底白字），长段落更易读。
-->
<template>
  <div class="chat">
    <!-- 顶部：标题 + 说明 + 新建会话 -->
    <div class="chat__head">
      <div>
        <h2 class="chat__title">AI 助手</h2>
        <p class="chat__desc">
          可查工单、检索知识库、申请修改（需你确认后执行）
          <template v-if="linkedTicketId"> · 当前关联工单 #{{ linkedTicketId }}</template>
        </p>
      </div>
      <div class="chat__head-actions">
        <span class="chat__hint text-caption">最多保留 {{ maxSessions }} 个会话 · 每会话 {{ maxRounds }} 轮</span>
        <el-button class="sessions-toggle" :icon="Expand" @click="sessionsOpen = true">会话</el-button>
        <el-button :icon="Plus" @click="newSession">新建会话</el-button>
      </div>
    </div>

    <div class="chat__body">
      <!-- 会话列表（移动端为抽屉） -->
      <div v-if="sessionsOpen" class="sessions-mask" @click="sessionsOpen = false" />
      <aside :class="['sessions', { 'is-open': sessionsOpen }]" aria-label="会话列表">
        <div class="sessions__title">
          <span>最近会话</span>
          <el-button class="sessions__close" link :icon="Close" aria-label="关闭会话列表" @click="sessionsOpen = false" />
        </div>
        <div v-if="!sessions.length" class="sessions__empty">
          还没有历史会话，发送一条消息试试
        </div>
        <div class="sessions__list">
          <div
            v-for="s in sessions"
            :key="s.sessionId"
            :class="['session-item', { 'is-active': s.sessionId === sessionId }]"
            role="button"
            tabindex="0"
            :aria-current="s.sessionId === sessionId ? 'true' : undefined"
            @click="switchSession(s.sessionId)"
            @keydown.enter.prevent="switchSession(s.sessionId)"
            @keydown.space.prevent="switchSession(s.sessionId)"
          >
            <div class="session-item__text">
              <div class="session-item__title" :title="s.title">{{ s.title }}</div>
              <div class="session-item__meta">{{ formatTime(s.updatedAt) }} · {{ Math.ceil(s.messageCount / 2) }} 轮</div>
            </div>
            <el-button
              class="session-item__del"
              link
              :icon="Delete"
              title="删除会话"
              :aria-label="`删除会话 ${s.title}`"
              @click.stop="removeSession(s)"
            />
          </div>
        </div>
      </aside>

      <!-- 对话区 -->
      <section class="conversation">
        <div ref="scrollRef" class="chat-log">
          <div v-for="(m, idx) in messages" :key="idx" :class="['msg', `msg--${m.role}`]">
            <div class="msg__bubble">
              <template v-if="m.role === 'user'">
                <div class="msg__text">{{ m.content }}</div>
              </template>
              <template v-else>
                <!-- 工具调用链：中性底 + 单色边，状态只靠标签表达 -->
                <div v-if="toolCallsOf(m).length" class="chain">
                  <div class="chain__head">
                    <el-icon class="chain__icon"><Connection /></el-icon>
                    <span>工具调用 {{ toolCallsOf(m).length }} 步</span>
                  </div>

                  <div class="step-list">
                    <div v-for="(tc, i) in toolCallsOf(m)" :key="i" class="step">
                      <div class="step__marker">
                        <span class="step__index num">{{ i + 1 }}</span>
                        <span class="step__line"></span>
                      </div>
                      <div class="step__body">
                        <div class="step__title">
                          <el-icon class="step__icon"><component :is="toolIcon(tc.tool)" /></el-icon>
                          <span class="step__name">{{ toolDisplayName(tc.tool) }}</span>
                          <span class="step__code">{{ tc.tool }}</span>
                          <StatusTag v-if="tc.needs_confirm" type="warning">待确认</StatusTag>
                          <template v-else>
                            <span class="kind-tag">只读</span>
                            <StatusTag :type="tc.success ? 'success' : 'error'">
                              {{ tc.success ? '成功' : '失败' }}
                            </StatusTag>
                          </template>
                        </div>

                        <!-- 写操作：Agent 只生成申请，用户点确认后才以后端本人令牌执行 -->
                        <div v-if="tc.needs_confirm" class="confirm-box">
                          <div class="confirm-box__text">
                            {{ tc.action?.summary || '这是一项写操作' }}，尚未执行
                          </div>
                          <el-button
                            v-if="!tc.confirmed"
                            size="small"
                            type="warning"
                            :loading="tc.confirming"
                            @click="confirmAction(tc)"
                          >确认执行</el-button>
                          <StatusTag v-else :type="tc.confirmSuccess ? 'success' : 'error'">
                            {{ tc.confirmSuccess ? '已执行' : '执行失败：' + (tc.confirmError || '') }}
                          </StatusTag>
                        </div>

                        <el-collapse class="step__collapse">
                          <el-collapse-item title="参数与返回">
                            <div class="kv-label">参数</div>
                            <pre class="code-block">{{ formatJson(tc.args) }}</pre>
                            <div class="kv-label">返回</div>
                            <pre class="code-block">{{ formatJson(tc.result) }}</pre>
                          </el-collapse-item>
                        </el-collapse>
                      </div>
                    </div>
                  </div>
                </div>

                <!-- 模型回答基本是 Markdown：渲染成标题/列表/加粗，长答案才可扫读 -->
                <div
                  v-if="m.content"
                  class="msg__text msg__text--answer markdown"
                  v-html="renderMarkdownLite(m.content)"
                />
              </template>
            </div>
          </div>

          <!-- 快捷能力：首次进入、只有欢迎语时展示在问候之后 -->
          <div v-if="messages.length === 1" class="quick">
            <div
              v-for="(q, i) in quickActions"
              :key="i"
              class="quick__card"
              role="button"
              tabindex="0"
              :title="q.example"
              :aria-label="`${q.name}：${q.example}`"
              @click="fillExample(q.example)"
              @keydown.enter.prevent="fillExample(q.example)"
              @keydown.space.prevent="fillExample(q.example)"
            >
              <el-icon class="quick__icon"><component :is="q.icon" /></el-icon>
              <div class="quick__body">
                <div class="quick__name">{{ q.name }}</div>
                <div class="quick__example">{{ q.example }}</div>
              </div>
            </div>
          </div>

          <div v-if="loading" class="msg msg--assistant">
            <div class="msg__bubble msg__bubble--loading" role="status" aria-live="polite">
              <el-icon class="is-loading"><Loading /></el-icon>
              <span>正在理解问题并调用工具…</span>
            </div>
          </div>
        </div>

        <!-- 输入区 -->
        <div class="composer">
          <el-input
            v-model="input"
            type="textarea"
            :rows="2"
            resize="none"
            aria-label="输入你的问题"
            placeholder="试试：今天有哪些待处理的网络工单？ / 工单 #3 怎么处理的？"
            @keydown.enter.exact.prevent="onSend"
          />
          <el-button type="primary" :loading="loading" @click="onSend">发送</el-button>
        </div>
        <p class="composer__hint">Enter 发送，Shift + Enter 换行。AI 修改工单前一定会先征求确认。</p>
      </section>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import {
  Close,
  Collection,
  Connection,
  DataAnalysis,
  Delete,
  Document,
  EditPen,
  Expand,
  Link,
  Loading,
  Plus,
  Search,
  Tools,
  TrendCharts
} from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { clearHistory, getHistory, getSessions, sendMessage } from '../api/chat'
import { updateTicket } from '../api/ticket'
import StatusTag from '../components/StatusTag.vue'
import { renderMarkdownLite } from '../utils/markdown'

const input = ref('')
const WELCOME = '你好，我是 IT 运维 AI 助手。可以直接描述问题，或从下方能力卡片开始。'
const messages = ref([{ role: 'assistant', content: WELCOME }])
const loading = ref(false)
const scrollRef = ref(null)
// 移动端会话抽屉
const sessionsOpen = ref(false)

// 页面关联工单：详情页「问 AI」跳过来时带 ?ticketId=xx，
// 透传给后端后 Agent 会把它拼进提示词，优先围绕这张工单查询或操作
const route = useRoute()
const linkedTicketId = ref(Number(route.query.ticketId) || null)

// 会话列表（服务端按用户保留最近 N 个，每个会话最多 N 轮；数值由接口返回，用于顶部提示）
const sessions = ref([])
const maxSessions = ref(5)
const maxRounds = ref(10)

// 会话id —— 存 sessionStorage，刷新页面回到上次会话（服务端记忆也按它存取）
const createSid = () => 'sess-' + Date.now() + '-' + Math.floor(Math.random() * 1000)
const sessionId = ref(sessionStorage.getItem('current_sid') || createSid())
sessionStorage.setItem('current_sid', sessionId.value)

// 拉取会话列表：失败按无会话处理（静默请求，拦截器不弹错）
const loadSessions = async () => {
  try {
    const res = await getSessions()
    sessions.value = Array.isArray(res?.sessions) ? res.sessions : []
    if (res?.maxSessions) maxSessions.value = res.maxSessions
  } catch (e) {
    // 保留现有列表
  }
}

// 把服务端历史装进消息区；没有历史（新会话 / 已过期）则只显示欢迎语
const restoreSession = async (sid) => {
  try {
    const history = await getHistory(sid)
    if (Array.isArray(history?.messages) && history.messages.length) {
      messages.value = history.messages.map(m => ({ role: m.role, content: m.content || '' }))
      if (history.maxRounds) maxRounds.value = history.maxRounds
    } else {
      messages.value = [{ role: 'assistant', content: WELCOME }]
    }
  } catch (e) {
    messages.value = [{ role: 'assistant', content: WELCOME }]
  }
  scrollBottom()
}

// 切换到列表里的某个会话
const switchSession = (sid) => {
  sessionsOpen.value = false
  if (!sid || sid === sessionId.value) return
  sessionId.value = sid
  sessionStorage.setItem('current_sid', sid)
  restoreSession(sid)
}

// 新建会话 —— 只换会话 ID 并清空消息区；旧会话留在服务端列表里，可随时切回
// （超过保留数量时由服务端自动删最早的）
const newSession = () => {
  const sid = createSid()
  sessionId.value = sid
  sessionStorage.setItem('current_sid', sid)
  messages.value = [{ role: 'assistant', content: WELCOME }]
  scrollBottom()
}

// 删除某个会话（服务端删记忆 + 列表项）；删的是当前会话则转到一个新会话
const removeSession = async (s) => {
  try {
    await ElMessageBox.confirm(`删除会话「${s.title}」？其对话记录将一并删除。`, '删除会话', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch (e) {
    return
  }
  clearHistory(s.sessionId).catch(() => {})
  sessions.value = sessions.value.filter(x => x.sessionId !== s.sessionId)
  if (s.sessionId === sessionId.value) newSession()
}

// 进入页面：恢复上次所在会话，并加载会话列表
onMounted(async () => {
  const current = sessionId.value
  await Promise.all([restoreSession(current), loadSessions()])
  // 上次会话已不在列表里（过期 / 被挤出 / 改造前的旧 ID）且也没有可恢复的历史 → 换一个新 ID，
  // 这样第一条消息就能正常登记到会话列表
  if (!messages.value.some(m => m.role === 'user') && !sessions.value.some(s => s.sessionId === current)) {
    sessionId.value = createSid()
    sessionStorage.setItem('current_sid', sessionId.value)
  }
})

// 会话时间：<1 分钟「刚刚」，<1 小时「N 分钟前」，<1 天「N 小时前」，更早显示月-日 时:分
const formatTime = (ts) => {
  if (!ts) return ''
  const diff = Date.now() / 1000 - ts
  if (diff < 60) return '刚刚'
  if (diff < 3600) return `${Math.floor(diff / 60)} 分钟前`
  if (diff < 86400) return `${Math.floor(diff / 3600)} 小时前`
  const d = new Date(ts * 1000)
  const p = (n) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

// 快捷能力卡片（与 Agent 实际工具对齐）：图标统一、配色统一，不再一卡一色
const ALL_QUICK_ACTIONS = [
  { icon: Document, name: '查询工单', example: '今天有哪些待处理的网络工单？' },
  { icon: Search, name: '工单详情', example: '工单 #3 现在是什么状态，AI 给了什么建议？' },
  { icon: EditPen, name: '申请修改', example: '把工单 #3 标为已解决，重启路由好了' },
  { icon: Collection, name: '检索知识', example: '笔记本电池不充电怎么排查？' },
  { icon: DataAnalysis, name: '工单统计', example: '按故障类型统计工单数量，哪种最多？', adminOnly: true },
  { icon: TrendCharts, name: '查看监控', example: '现在 Prometheus 里有几个抓取目标在线？' },
  { icon: Link, name: '联网查资料', example: '联网搜一下 Windows 蓝屏 0x0000007B 的常见原因' }
]

// 「工单统计」依赖只读 SQL 工具，而该工具只在管理员会话里装配，员工侧不展示
const isAdmin = (() => {
  try {
    return JSON.parse(localStorage.getItem('ticket_user') || '{}').role === 'admin'
  } catch (e) {
    return false
  }
})()
const quickActions = computed(() => ALL_QUICK_ACTIONS.filter(q => isAdmin || !q.adminOnly))

const fillExample = (text) => {
  input.value = text
  nextTick(() => {
    const el = document.querySelector('.composer .el-textarea textarea')
    if (el) el.focus()
  })
}

// 滚到底：Markdown 渲染（列表符号、行高）会让内容高度在 DOM 更新后再变一次，
// 只滚一次会出现「回复已到但没跟着滚」；这里补两帧 rAF，保证长答案也停在最新一条。
const scrollBottom = () => {
  const apply = () => {
    if (scrollRef.value) {
      scrollRef.value.scrollTop = scrollRef.value.scrollHeight
    }
  }
  nextTick(() => {
    apply()
    requestAnimationFrame(() => {
      apply()
      requestAnimationFrame(apply)
    })
  })
}

// ========== 工具链展示辅助 ==========

// 工具 → 图标；工具名与 Agent app/tools_chat.py、extra_tools.py 保持一致
const TOOL_ICONS = {
  list_tickets: Document,
  get_ticket: Search,
  update_ticket: EditPen,
  search_knowledge_base: Collection,
  sql_readonly_query: DataAnalysis,
  web_search: Link,
  web_fetch: Link,
  prometheus_execute_query: TrendCharts,
  prometheus_execute_range_query: TrendCharts,
  prometheus_list_metrics: TrendCharts,
  prometheus_get_metric_metadata: TrendCharts,
  prometheus_get_targets: TrendCharts
}

// Prometheus MCP 工具带服务名前缀，分隔下划线数量随适配器版本变化，用正则归一化
const normalizeTool = (name) => String(name || '').replace(/^prometheus_+/, 'prometheus_')
const toolIcon = (name) => TOOL_ICONS[normalizeTool(name)] || Tools

// 工具中文名
const TOOL_DISPLAY = {
  list_tickets: '查询工单列表',
  get_ticket: '查询工单详情',
  update_ticket: '申请修改工单',
  search_knowledge_base: '检索知识库',
  sql_readonly_query: '工单库只读统计',
  web_search: '联网搜索',
  web_fetch: '读取网页',
  prometheus_execute_query: 'Prometheus 即时查询',
  prometheus_execute_range_query: 'Prometheus 区间查询',
  prometheus_list_metrics: '列出 Prometheus 指标',
  prometheus_get_metric_metadata: '查指标元数据',
  prometheus_get_targets: '查抓取目标状态'
}
const toolDisplayName = (name) => TOOL_DISPLAY[normalizeTool(name)] || name

// 用户点击「确认执行」：以本人令牌调后端 PUT /ticket/{id}
// 权限仍由后端字段级策略把关（员工无法改处理人/故障类型/处理结果，越权会 403）
const confirmAction = async (tc) => {
  const action = tc.action
  if (!action || !action.ticket_id) return
  tc.confirming = true
  try {
    await updateTicket(action.ticket_id, action.body || {})
    tc.confirmed = true
    tc.confirmSuccess = true
    ElMessage.success(action.summary ? action.summary + ' — 已执行' : '已执行')
  } catch (e) {
    tc.confirmed = true
    tc.confirmSuccess = false
    tc.confirmError = e?.response?.data?.msg || e.message || '后端拒绝'
  } finally {
    tc.confirming = false
  }
}

// JSON 数据处理 —— 参数/返回美化展示
const formatJson = (v) => {
  if (v == null) return '（空）'
  if (typeof v === 'object') {
    try { return JSON.stringify(v, null, 2) } catch { return String(v) }
  }
  const s = String(v)
  if ((s.startsWith('{') && s.endsWith('}')) || (s.startsWith('[') && s.endsWith(']'))) {
    try { return JSON.stringify(JSON.parse(s), null, 2) } catch {}
  }
  return s
}

// 前端去重 —— 同一个只读工具的多次调用（重试/失败）只展示最后一次；
// 但「待确认写操作」必须逐条保留：同一轮里改两次状态是两张独立的确认卡，
// 按工具名去重会把前一张静默吞掉，用户永远看不到它、也执行不了。
// 返回原对象而不是拷贝：确认按钮的状态（confirmed 等）要写回消息对象，跨渲染保留。
const dedupeToolCalls = (calls) => {
  if (!calls || !calls.length) return []
  const lastIndex = new Map()
  calls.forEach((tc, i) => {
    if (!tc.needs_confirm) lastIndex.set(tc.tool, i)
  })
  return calls.filter((tc, i) => tc.needs_confirm || lastIndex.get(tc.tool) === i)
}

// 兼容后端驼峰/下划线两种字段命名（toolCalls / tool_calls）
const toolCallsOf = (m) => dedupeToolCalls(m.toolCalls || m.tool_calls || [])

// 发送 —— 调真实对话接口，展示工具链与 AI 回复
const onSend = async () => {
  const text = input.value.trim()
  if (!text || loading.value) return

  messages.value.push({ role: 'user', content: text })
  input.value = ''
  loading.value = true
  scrollBottom()

  try {
    const res = await sendMessage(sessionId.value, text, linkedTicketId.value)
    messages.value.push({
      role: 'assistant',
      content: res.reply || '',
      toolCalls: res.toolCalls || res.tool_calls || []
    })
    // 本轮已登记到服务端：刷新左侧列表（新会话出现在最前，旧会话按最近使用重新排序）
    loadSessions()
  } catch (e) {
    // 错误提示由拦截器统一处理
  } finally {
    loading.value = false
    scrollBottom()
  }
}
</script>

<style scoped>
/* ========== 骨架 ========== */
.chat {
  display: flex;
  flex-direction: column;
  height: calc(100vh - var(--layout-header-height) - 2 * var(--layout-content-padding));
  min-height: 520px;
}

.chat__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--spacing-lg);
  margin-bottom: var(--spacing-lg);
  flex-shrink: 0;
}

.chat__title {
  margin: 0;
  font-size: var(--text-title);
  font-weight: 600;
  line-height: var(--leading-title);
  color: var(--text-primary);
}

.chat__desc {
  margin: var(--spacing-xs) 0 0;
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.chat__head-actions {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
  flex-shrink: 0;
}

.chat__body {
  display: flex;
  gap: var(--spacing-lg);
  flex: 1;
  min-height: 0;
}

/* ========== 会话列表 ========== */
.sessions {
  display: flex;
  flex-direction: column;
  width: 200px;
  flex-shrink: 0;
  min-height: 0;
  padding: var(--spacing-md) var(--spacing-sm);
  background: var(--bg-container);
  border: 1px solid var(--border-split);
  border-radius: var(--radius-card);
}

.sessions__title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 var(--spacing-sm) var(--spacing-sm);
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

.sessions__close {
  display: none;
}

.sessions-mask {
  position: fixed;
  inset: 0;
  z-index: 1900;
  background: rgba(0, 0, 0, 0.35);
}

/* 会话项与快捷卡获得焦点时要有明确指示（鼠标 hover 已有底色，键盘不能只靠底色） */
.session-item:focus-visible,
.quick__card:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 1px;
}

.sessions__empty {
  padding: var(--spacing-sm);
  font-size: var(--text-caption);
  line-height: 1.7;
  color: var(--text-tertiary);
}

.sessions__list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.session-item {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  padding: var(--spacing-sm);
  margin-bottom: 2px;
  border-radius: var(--radius-control);
  cursor: pointer;
}

.session-item:hover {
  background: var(--fill-base);
}

.session-item.is-active {
  background: var(--color-info-bg);
}

.session-item__text {
  flex: 1;
  min-width: 0;
}

.session-item__title {
  font-size: var(--text-body);
  line-height: 1.4;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.session-item.is-active .session-item__title {
  color: var(--color-primary);
  font-weight: 500;
}

.session-item__meta {
  margin-top: 2px;
  font-size: 11px;
  color: var(--text-tertiary);
}

/* 删除入口：hover / 键盘聚焦时可见，避免常驻造成视觉噪音 */
.session-item__del {
  flex-shrink: 0;
  opacity: 0;
  color: var(--text-tertiary);
}

.session-item:hover .session-item__del,
.session-item__del:focus-visible {
  opacity: 1;
}

.session-item__del:hover {
  color: var(--color-error);
}

/* ========== 对话区 ========== */
.conversation {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-width: 0;
  min-height: 0;
  padding: var(--spacing-lg);
  background: var(--bg-container);
  border: 1px solid var(--border-split);
  border-radius: var(--radius-card);
}

.chat-log {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding-right: var(--spacing-xs);
}

/* 快捷能力：统一图标 + 统一边框，hover 才出现主色 */
.quick {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: var(--spacing-sm);
  margin-bottom: var(--spacing-lg);
}

.quick__card {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
  padding: var(--spacing-md);
  border: 1px solid var(--border-split);
  border-radius: var(--radius-card);
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}

.quick__card:hover {
  border-color: var(--color-primary);
  background: var(--color-info-bg);
}

.quick__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  flex-shrink: 0;
  border-radius: var(--radius-control);
  background: var(--fill-base);
  color: var(--text-secondary);
  font-size: 16px;
}

.quick__card:hover .quick__icon {
  background: #fff;
  color: var(--color-primary);
}

.quick__body {
  min-width: 0;
}

.quick__name {
  font-size: var(--text-body);
  font-weight: 500;
  color: var(--text-primary);
}

.quick__example {
  margin-top: 2px;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 消息 */
.msg {
  display: flex;
  margin-bottom: var(--spacing-lg);
  /* 长对话只渲染视口附近的节点：content-visibility 让浏览器跳过屏外消息的布局与绘制 */
  content-visibility: auto;
  contain-intrinsic-size: auto 96px;
}

.msg--user {
  justify-content: flex-end;
}

.msg--assistant {
  justify-content: flex-start;
}

.msg__bubble {
  max-width: 78%;
  padding: var(--spacing-md) var(--spacing-lg);
  border-radius: var(--radius-card);
  border: 1px solid var(--border-split);
  background: var(--bg-container);
}

.msg--user .msg__bubble {
  background: var(--color-info-bg);
  border-color: var(--color-info-bg);
}

/* 回答通常较长，给更宽的版心；用户提问保持窄气泡，视觉上区分发言方 */
.msg--assistant .msg__bubble {
  max-width: 88%;
}

.msg__bubble--loading {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  color: var(--text-secondary);
  font-size: var(--text-caption);
}

.msg__text {
  font-size: var(--text-body);
  line-height: 1.75;
  color: var(--text-primary);
  white-space: pre-wrap;
  word-break: break-word;
}

.msg__text--answer {
  margin-top: var(--spacing-sm);
}

/* Markdown 渲染结果：段落/列表间距按 8px 节奏，避免长答案挤成一团 */
.markdown :deep(p) {
  margin: 0 0 var(--spacing-sm);
}

.markdown :deep(p:last-child) {
  margin-bottom: 0;
}

.markdown :deep(h4) {
  margin: var(--spacing-md) 0 var(--spacing-sm);
  font-size: var(--text-body);
  font-weight: 600;
  color: var(--text-primary);
}

.markdown :deep(ul),
.markdown :deep(ol) {
  margin: 0 0 var(--spacing-sm);
  padding-left: var(--spacing-xl);
}

/* reset.css 全局清掉了列表符号，这里显式恢复，否则有序列表看不出步骤序号 */
.markdown :deep(ul) {
  list-style: disc;
}

.markdown :deep(ol) {
  list-style: decimal;
}

.markdown :deep(li) {
  margin-bottom: var(--spacing-xs);
}

.markdown :deep(code) {
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  background: var(--fill-base);
  font-family: var(--font-mono);
  font-size: 12px;
}

/* ========== 工具调用链 ========== */
.chain {
  padding: var(--spacing-md);
  border: 1px solid var(--border-split);
  border-left: 3px solid var(--border-base);
  border-radius: var(--radius-md);
  background: var(--bg-header);
}

.chain__head {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  margin-bottom: var(--spacing-md);
  font-size: var(--text-caption);
  font-weight: 500;
  color: var(--text-secondary);
}

.chain__icon {
  font-size: 14px;
}

.step {
  display: flex;
  gap: var(--spacing-sm);
  padding-bottom: var(--spacing-md);
}

.step:last-child {
  padding-bottom: 0;
}

.step__marker {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 18px;
  flex-shrink: 0;
}

.step__index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: #fff;
  border: 1px solid var(--border-base);
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1;
}

.step__line {
  flex: 1;
  width: 1px;
  min-height: 8px;
  margin-top: 2px;
  background: var(--border-base);
}

.step:last-child .step__line {
  display: none;
}

.step__body {
  flex: 1;
  min-width: 0;
  padding: var(--spacing-sm) var(--spacing-md);
  background: var(--bg-container);
  border: 1px solid var(--border-split);
  border-radius: var(--radius-md);
}

.step__title {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  flex-wrap: wrap;
  font-size: var(--text-body);
}

.step__icon {
  color: var(--text-secondary);
  font-size: 14px;
}

.step__name {
  font-weight: 500;
  color: var(--text-primary);
}

.step__code {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--text-tertiary);
}

.confirm-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spacing-md);
  flex-wrap: wrap;
  margin-top: var(--spacing-sm);
  padding: var(--spacing-sm) var(--spacing-md);
  border: 1px solid #ffe7ba;
  border-radius: var(--radius-md);
  background: var(--color-warning-bg);
}

.confirm-box__text {
  font-size: var(--text-caption);
  color: var(--color-warning-text);
}

.step__collapse {
  margin-top: var(--spacing-xs);
  border: none;
}

.step__collapse :deep(.el-collapse-item__header) {
  height: 28px;
  padding-left: 0;
  border: none;
  background: transparent;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

.step__collapse :deep(.el-collapse-item__wrap) {
  border: none;
  background: transparent;
}

.kv-label {
  margin: var(--spacing-xs) 0 2px;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

.code-block {
  max-height: 200px;
  margin: 0 0 var(--spacing-sm);
  padding: var(--spacing-sm);
  overflow: auto;
  border-radius: var(--radius-md);
  background: var(--bg-header);
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
}

/* ========== 输入区 ========== */
.composer {
  display: flex;
  align-items: flex-end;
  gap: var(--spacing-sm);
  margin-top: var(--spacing-md);
  padding-top: var(--spacing-md);
  border-top: 1px solid var(--border-split);
  flex-shrink: 0;
}

.composer .el-textarea {
  flex: 1;
}

.composer__hint {
  margin: var(--spacing-xs) 0 0;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

/* 窄屏：会话栏收成抽屉，顶部出现「会话」开关 */
.sessions-toggle {
  display: none;
}

@media (max-width: 860px) {
  .sessions-toggle {
    display: inline-flex;
  }

  .chat__hint {
    display: none;
  }

  .sessions {
    position: fixed;
    top: 0;
    bottom: 0;
    left: 0;
    z-index: 2000;
    width: 260px;
    border-radius: 0;
    transform: translateX(-100%);
    transition: transform 0.2s ease;
    box-shadow: var(--shadow-popup);
  }

  .sessions.is-open {
    transform: translateX(0);
  }

  .sessions__close {
    display: inline-flex;
  }
}

/* 手机：输入区贴底并留出安全区，发送按钮占满宽度更易点 */
@media (max-width: 640px) {
  .composer {
    position: sticky;
    bottom: 0;
    padding-bottom: env(safe-area-inset-bottom, 0);
    background: var(--bg-container);
  }

  .composer .el-button {
    height: var(--touch-target);
  }

  .composer__hint {
    display: none;
  }
}
</style>
