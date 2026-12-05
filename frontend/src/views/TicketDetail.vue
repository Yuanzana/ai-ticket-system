<!--
  工单详情：主区（描述 / AI 建议 / 参考）+ 右侧信息与操作栏。

  信息层级决策：
  - 「这是什么故障、AI 怎么说」是主信息，占主区；
  - 「谁提交的、什么时候、现在什么状态」是元信息，收进右侧属性栏；
  - 所有写操作（状态流转、处理结果、重新分析、确认关闭、问 AI）集中在页头与右栏，
    主区保持只读，避免阅读路径被表单打断。
-->
<template>
  <div class="page" v-loading="loading">
    <template v-if="ticket">
      <!-- 页头：返回 + 标题 + 状态摘要 + 操作 -->
      <div class="page-head">
        <div class="detail-head">
          <div class="detail-head__crumb">
            <el-button link :icon="ArrowLeft" @click="router.back()">返回</el-button>
            <span class="detail-head__sep">/</span>
            <span class="text-caption">工单 #{{ ticket.id }}</span>
          </div>
          <h2 class="detail-head__title">{{ ticket.title }}</h2>
          <div class="detail-head__meta">
            <StatusTag :type="statusTag[ticket.status] || 'default'">
              {{ statusLabel[ticket.status] || ticket.status }}
            </StatusTag>
            <StatusTag :type="aiStatusTag[ticket.aiStatus] || 'default'">
              AI {{ aiStatusLabel[ticket.aiStatus] || ticket.aiStatus || '未分析' }}
            </StatusTag>
            <span class="text-caption">提交于 {{ formatDateTime(ticket.createTime) }}</span>
          </div>
        </div>
        <div class="page-head__actions">
          <el-button :icon="ChatDotRound" @click="askAi">问 AI</el-button>
          <el-button v-if="canRetryAi" :loading="retrying" @click="onRetryAi">重新分析</el-button>
          <el-button
            v-if="!isAdmin && ticket.status === 'RESOLVED'"
            type="primary"
            @click="confirmClose"
          >确认已解决</el-button>
        </div>
      </div>

      <div class="detail-body">
        <!-- 主区 -->
        <div class="detail-main">
          <section class="panel">
            <h3 class="section-title">故障描述</h3>
            <p class="prose">{{ ticket.description }}</p>
          </section>

          <section class="panel">
            <div class="panel__head">
              <h3 class="section-title section-title--bare">附件</h3>
              <div>
                <input ref="fileInput" type="file" class="visually-hidden" @change="onFilePicked" />
                <el-button size="small" :loading="uploading" @click="pickFile">上传附件</el-button>
              </div>
            </div>
            <ul v-if="attachments.length" class="attach-list">
              <li v-for="a in attachments" :key="a.id" class="attach-item">
                <span class="attach-item__name" :title="a.filename">{{ a.filename }}</span>
                <span class="attach-item__meta num">{{ formatSize(a.sizeBytes) }}</span>
                <el-button link type="primary" @click="onDownload(a)">下载</el-button>
                <el-button link type="danger" @click="onDeleteAttachment(a)">删除</el-button>
              </li>
            </ul>
            <div v-else class="empty-state">
              <div class="empty-state__title">暂无附件</div>
              <div>可上传截图、日志或 PDF（单个不超过 10MB）</div>
            </div>
          </section>

          <section class="panel">
            <div class="panel__head">
              <h3 class="section-title section-title--bare">AI 处理建议</h3>
              <StatusTag :type="aiStatusTag[ticket.aiStatus] || 'default'">
                {{ aiStatusLabel[ticket.aiStatus] || ticket.aiStatus || '未分析' }}
              </StatusTag>
            </div>

            <!-- 分析中：给出明确的等待语义，避免用户以为没有结果 -->
            <p v-if="['QUEUED', 'RUNNING'].includes(ticket.aiStatus)" class="prose text-secondary">
              正在分析中，结果会自动刷新，无需手动操作。
            </p>
            <p v-else-if="ticket.aiStatus === 'FAILED'" class="prose text-secondary">
              {{ ticket.aiError || 'AI 分析失败' }}
            </p>
            <p v-else-if="ticket.aiSuggestion" class="prose">{{ ticket.aiSuggestion }}</p>
            <div v-else class="empty-state">
              <div class="empty-state__title">暂无分析结果</div>
              <div>该工单未产生 AI 建议</div>
            </div>
          </section>

          <section class="panel">
            <div class="panel__head">
              <h3 class="section-title section-title--bare">相似历史工单</h3>
              <span class="text-caption">{{ similarTickets.length }} 条</span>
            </div>
            <template v-if="similarTickets.length">
              <div v-for="s in similarTickets" :key="'t-' + s.id" class="ref-item">
                <div class="ref-item__head">
                  <span class="ref-item__title text-ellipsis">#{{ s.id }} {{ s.title }}</span>
                  <span class="ref-item__score num">相似 {{ formatScore(s.score) }}</span>
                </div>
                <p class="ref-item__body">{{ s.content }}</p>
              </div>
            </template>
            <div v-else class="empty-state">
              <div class="empty-state__title">暂无相似工单</div>
              <div>工单积累越多，相似案例越准确</div>
            </div>
          </section>

          <section class="panel">
            <div class="panel__head">
              <h3 class="section-title section-title--bare">知识库参考</h3>
              <span class="text-caption">{{ similarKnowledge.length }} 条</span>
            </div>
            <template v-if="similarKnowledge.length">
              <div v-for="s in similarKnowledge" :key="'k-' + s.id" class="ref-item">
                <div class="ref-item__head">
                  <span class="ref-item__title text-ellipsis">#{{ s.id }} {{ s.title }}</span>
                  <span class="ref-item__score num">相似 {{ formatScore(s.score) }}</span>
                </div>
                <p class="ref-item__body">{{ s.content }}</p>
              </div>
            </template>
            <div v-else class="empty-state">
              <div class="empty-state__title">暂无知识库命中</div>
              <div>可在知识库管理中补充该故障的处理方案</div>
            </div>
          </section>
        </div>

        <!-- 右栏：属性与操作 -->
        <aside class="detail-side">
          <section class="panel panel--tight">
            <div class="panel__head">
              <h3 class="panel__title">工单信息</h3>
            </div>
            <div class="kv-list">
              <div class="kv">
                <span class="kv__label">状态</span>
                <span class="kv__value">
                  <!-- 管理员可在右栏直接流转，变更即保存（字段级权限与状态机在后端校验） -->
                  <el-select
                    v-if="isAdmin"
                    v-model="ticket.status"
                    size="small"
                    style="width: 100%"
                    @change="onStatusChange"
                  >
                    <el-option label="待处理" value="PENDING" />
                    <el-option label="处理中" value="PROCESSING" />
                    <el-option label="已解决" value="RESOLVED" />
                    <el-option label="已关闭" value="CLOSED" />
                  </el-select>
                  <StatusTag v-else :type="statusTag[ticket.status] || 'default'">
                    {{ statusLabel[ticket.status] || ticket.status }}
                  </StatusTag>
                </span>
              </div>
              <div class="kv">
                <span class="kv__label">优先级</span>
                <span class="kv__value">
                  <el-select
                    v-if="isAdmin"
                    v-model="ticket.priority"
                    size="small"
                    style="width: 100%"
                    @change="onPriorityChange"
                  >
                    <el-option label="低" value="LOW" />
                    <el-option label="中" value="MEDIUM" />
                    <el-option label="高" value="HIGH" />
                    <el-option label="紧急" value="URGENT" />
                  </el-select>
                  <StatusTag v-else :type="priorityTagType(ticket.priority)">
                    {{ priorityLabel[ticket.priority] || ticket.priority }}
                  </StatusTag>
                </span>
              </div>
              <div class="kv">
                <span class="kv__label">解决时限</span>
                <span class="kv__value num">
                  {{ formatDateTime(ticket.slaDueAt, '未设置') }}
                  <StatusTag v-if="ticket.slaBreached === 1" type="error">已超时</StatusTag>
                </span>
              </div>
              <div class="kv">
                <span class="kv__label">故障类型</span>
                <span class="kv__value">
                  <span v-if="ticket.faultType" class="kind-tag">
                    {{ categoryLabel[ticket.faultType] || ticket.faultType }}
                  </span>
                  <span v-else class="text-secondary">未识别</span>
                </span>
              </div>
              <div class="kv">
                <span class="kv__label">提交人</span>
                <span class="kv__value num">用户 #{{ ticket.submitterId }}</span>
              </div>
              <div class="kv">
                <span class="kv__label">提交时间</span>
                <span class="kv__value num">{{ formatDateTime(ticket.createTime) }}</span>
              </div>
              <div class="kv">
                <span class="kv__label">更新时间</span>
                <span class="kv__value num">{{ formatDateTime(ticket.updateTime) }}</span>
              </div>
            </div>
          </section>

          <section class="panel panel--tight">
            <div class="panel__head">
              <h3 class="panel__title">处理结果</h3>
              <span v-if="isAdmin" class="text-caption">失焦自动保存</span>
            </div>
            <el-input
              v-if="isAdmin"
              v-model="resolution"
              type="textarea"
              :rows="4"
              maxlength="500"
              show-word-limit
              placeholder="填写根因与处理动作，便于后续复盘"
              @blur="onResolutionBlur"
            />
            <p v-else class="prose">{{ resolution || '暂未填写' }}</p>
          </section>
        </aside>
      </div>
    </template>

    <!-- 加载失败（不存在 / 无权访问 / 网络异常）：给出可操作的重试入口，不留白屏 -->
    <template v-else-if="errorMsg">
      <div class="panel error-state">
        <div class="error-state__title">工单加载失败</div>
        <p class="error-state__desc">{{ errorMsg }}</p>
        <el-button type="primary" @click="load">重新加载</el-button>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowLeft, ChatDotRound } from '@element-plus/icons-vue'
import {
  deleteAttachment,
  downloadAttachment,
  getAiStatus,
  getTicket,
  listAttachments,
  retryAi,
  updateTicket,
  uploadAttachment
} from '../api/ticket'
import { formatDateTime } from '../utils/format'
import StatusTag from '../components/StatusTag.vue'

const route = useRoute()
const router = useRouter()

// 路由 :id 以 props 传入
const props = defineProps({ id: [String, Number] })

const loading = ref(false)
const ticket = ref(null)
const resolution = ref('')
// 加载失败原因：用于渲染错误态（403 无权限 / 404 不存在 / 网络异常）
const errorMsg = ref('')

// 是否管理员 —— 读 localStorage 角色（仅控制 UI 显隐，真正鉴权在后端）
const isAdmin = computed(() => {
  try {
    return JSON.parse(localStorage.getItem('ticket_user') || '{}').role === 'admin'
  } catch (e) {
    return false
  }
})

const statusLabel = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  RESOLVED: '已解决',
  CLOSED: '已关闭'
}

// 语义色与全站统一：待处理=警告、处理中=信息、已解决=成功、已关闭=中性
const statusTag = {
  PENDING: 'warning',
  PROCESSING: 'info',
  RESOLVED: 'success',
  CLOSED: 'default'
}

const categoryLabel = {
  network: '网络',
  hardware: '硬件',
  software: '软件',
  account: '账号',
  other: '其他'
}

const aiStatusLabel = {
  NONE: '未分析',
  QUEUED: '排队中',
  RUNNING: '分析中',
  DONE: '已完成',
  FAILED: '失败',
  SKIPPED: '已跳过'
}

const aiStatusTag = {
  NONE: 'default',
  QUEUED: 'warning',
  RUNNING: 'info',
  DONE: 'success',
  FAILED: 'error',
  SKIPPED: 'default'
}

// 优先级（第一阶段）：与 SLA 时限对应
const priorityLabel = { LOW: '低', MEDIUM: '中', HIGH: '高', URGENT: '紧急' }
const priorityTagType = (p) => ({ URGENT: 'error', HIGH: 'warning', MEDIUM: 'info', LOW: 'default' }[p] || 'default')

const onPriorityChange = (priority) => savePatch({ priority })

// ---------- 附件（第一阶段）----------
const attachments = ref([])
const uploading = ref(false)
const fileInput = ref(null)

const loadAttachments = async () => {
  try {
    attachments.value = await listAttachments(ticket.value.id)
  } catch (e) {
    attachments.value = []
  }
}

const pickFile = () => fileInput.value?.click()

const onFilePicked = async (e) => {
  const file = e.target.files?.[0]
  e.target.value = ''
  if (!file) return
  uploading.value = true
  try {
    await uploadAttachment(ticket.value.id, file)
    ElMessage.success('上传成功')
    await loadAttachments()
  } catch (err) {
    // 错误提示由拦截器处理
  } finally {
    uploading.value = false
  }
}

const onDownload = async (a) => {
  try {
    await downloadAttachment(ticket.value.id, a.id, a.filename)
  } catch (err) {
    ElMessage.error(err.message || '下载失败')
  }
}

const onDeleteAttachment = async (a) => {
  try {
    await deleteAttachment(ticket.value.id, a.id)
    ElMessage.success('已删除')
    await loadAttachments()
  } catch (err) {
    // 错误提示由拦截器处理
  }
}

const formatSize = (bytes) => {
  const n = Number(bytes) || 0
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  return `${(n / 1024 / 1024).toFixed(1)} MB`
}

// 相似度：后端给的是 0~1 的余弦值，展示成百分比更易比较；异常值原样兜底
const formatScore = (value) => {
  const n = Number(value)
  if (!Number.isFinite(n)) {
    return '-'
  }
  return n <= 1 ? `${Math.round(n * 100)}%` : String(n)
}

// 相似历史工单 —— JSON 字符串解析
const similarTickets = computed(() => {
  try {
    return JSON.parse(ticket.value?.similarTickets || '[]')
  } catch (e) {
    return []
  }
})

// 知识库参考 —— JSON 字符串解析
const similarKnowledge = computed(() => {
  try {
    return JSON.parse(ticket.value?.similarKnowledge || '[]')
  } catch (e) {
    return []
  }
})

// AI 分析轮询定时器
// alive：组件卸载后不再续期定时器（原来卸载只清一次 timer，正在飞行中的请求回来后又续了一个）
let pollTimer = null
let alive = true
let pollFailures = 0
const stopPoll = () => {
  if (pollTimer) {
    clearTimeout(pollTimer)
    pollTimer = null
  }
}

// 异步模式下轮询分析进度（轻量端点，只拿 {id, aiStatus, aiError}），
// 到达终态后再拉一次完整详情，避免每 2 秒传输整单数据
const pollAi = async () => {
  if (!alive || !ticket.value) return
  if (!['QUEUED', 'RUNNING'].includes(ticket.value.aiStatus)) return
  try {
    const latest = await getAiStatus(ticket.value.id)
    if (!alive) return
    pollFailures = 0
    if (['DONE', 'FAILED', 'SKIPPED'].includes(latest.aiStatus)) {
      ticket.value = { ...ticket.value, aiStatus: latest.aiStatus, aiError: latest.aiError }
      await load({ keepPolling: false })
      return
    }
    ticket.value = { ...ticket.value, aiStatus: latest.aiStatus }
    pollTimer = setTimeout(pollAi, 2000)
  } catch (e) {
    // 轮询失败不再是「每 3 秒弹一次错」：连续失败 5 次就停，交给用户手动刷新
    if (!alive || ++pollFailures >= 5) return
    pollTimer = setTimeout(pollAi, 3000)
  }
}

// 加载详情
const load = async ({ keepPolling = true } = {}) => {
  loading.value = true
  errorMsg.value = ''
  stopPoll()
  pollFailures = 0
  try {
    ticket.value = await getTicket(route.params.id)
    resolution.value = ticket.value.resolution || ''
    loadAttachments()
    if (keepPolling) pollAi()
  } catch (e) {
    // 保留原因用于错误态；具体提示仍由拦截器弹出
    ticket.value = null
    errorMsg.value = e?.response?.data?.msg || e?.message || '请稍后重试'
  } finally {
    loading.value = false
  }
}

// 监听路由 id —— 支持详情页之间切换时重载
watch(() => route.params.id, (v) => {
  if (v) load()
}, { immediate: true })

onBeforeUnmount(() => {
  alive = false
  stopPoll()
})

// 保存 —— 按变更字段分别提交（真正的增量更新），带上读取时的版本号：
// 若期间被他人修改，后端返回 409，提示刷新而不是静默覆盖
const savePatch = async (patch, successTip = '已保存') => {
  try {
    const updated = await updateTicket(ticket.value.id, { ...patch, version: ticket.value.version })
    if (updated) {
      ticket.value = { ...ticket.value, ...updated }
      resolution.value = updated.resolution ?? resolution.value
    }
    ElMessage.success(successTip)
  } catch (e) {
    const status = e.response?.status
    if (status === 409) {
      // 409 有两种原因：版本冲突、状态机不允许的流转。后端 msg 已写明，直接透出；
      // 刷新是为了把下拉框/输入框拉回数据库真实状态，避免界面停在「以为改了」的值上
      ElMessage.warning(e.response?.data?.msg || '工单状态已变化，正在刷新最新内容')
      load()
    } else if (status === 400) {
      load()
    }
    // 其他错误（含 403 无权限）提示由拦截器统一处理
  }
}

// 管理员：状态下拉变更
const onStatusChange = (status) => savePatch({ status })

// 管理员：处理结果失焦保存（空值不提交，避免把已有结果覆盖成空）
const onResolutionBlur = () => {
  const next = (resolution.value || '').trim()
  if (!next || next === (ticket.value.resolution || '')) return
  savePatch({ resolution: next })
}

// 提交人：对「已解决」的工单确认关闭（后端字段级策略允许的唯一员工流转）
const confirmClose = () => savePatch({ status: 'CLOSED' }, '已确认关闭')

// 跳转到 AI 助手并带上当前工单：Agent 会优先围绕这张工单查询 / 申请修改
const askAi = () => router.push({ path: '/chat', query: { ticketId: ticket.value.id } })

// 重新分析入口：仅分析失败 / 已跳过的工单可点（后端还会再校验一次权限与状态）
const canRetryAi = computed(() => ['FAILED', 'SKIPPED'].includes(ticket.value?.aiStatus))
const retrying = ref(false)
const onRetryAi = async () => {
  retrying.value = true
  try {
    await retryAi(ticket.value.id)
    ElMessage.success('已重新提交分析')
    await load()
  } catch (e) {
    // 403 / 409 等错误提示由拦截器统一处理
  } finally {
    retrying.value = false
  }
}
</script>

<style scoped>
.error-state {
  padding: var(--spacing-3xl) var(--spacing-xl);
  text-align: center;
}

.error-state__title {
  margin-bottom: var(--spacing-sm);
  font-size: var(--text-subtitle);
  font-weight: 500;
  color: var(--text-primary);
}

.error-state__desc {
  margin: 0 0 var(--spacing-lg);
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.detail-head__crumb {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  margin-bottom: var(--spacing-xs);
}

.detail-head__sep {
  color: var(--text-tertiary);
}

.detail-head__title {
  margin: 0;
  font-size: var(--text-title);
  font-weight: 600;
  line-height: var(--leading-title);
  color: var(--text-primary);
  word-break: break-word;
}

.detail-head__meta {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  margin-top: var(--spacing-sm);
  flex-wrap: wrap;
}

/* 主区 + 右栏：右栏 320px，随滚动吸附 */
.detail-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: var(--spacing-lg);
  align-items: start;
}

.detail-main {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-lg);
  min-width: 0;
}

.detail-side {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-lg);
  position: sticky;
  top: 0;
}

/* 正文：保留换行、行长适中，提升长文本可读性 */
.prose {
  margin: 0;
  font-size: var(--text-body);
  line-height: 1.75;
  color: var(--text-primary);
  white-space: pre-wrap;
  word-break: break-word;
}

/* 区块标题在 panel__head 里时不需要额外下边距 */
.section-title--bare {
  margin-bottom: 0;
}

/* 参考条目：列表式而非卡片套卡片，密度更高、便于比较 */
/* 附件列表：一行一条，操作在右侧；长文件名省略 */
.attach-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.attach-item {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) 0;
}

.attach-item + .attach-item {
  border-top: 1px solid var(--border-split);
}

.attach-item__name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: var(--text-body);
  color: var(--text-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.attach-item__meta {
  flex-shrink: 0;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

/* 隐藏但保留可聚焦性：上传由可见按钮触发，input 只做文件选择 */
.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

.ref-item {
  padding: var(--spacing-md) 0;
}

.ref-item + .ref-item {
  border-top: 1px solid var(--border-split);
}

.ref-item__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--spacing-md);
  margin-bottom: var(--spacing-xs);
}

.ref-item__title {
  font-size: var(--text-body);
  font-weight: 500;
  color: var(--text-primary);
  min-width: 0;
}

.ref-item__score {
  flex-shrink: 0;
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.ref-item__body {
  display: -webkit-box;
  margin: 0;
  overflow: hidden;
  font-size: var(--text-caption);
  line-height: 1.7;
  color: var(--text-secondary);
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
}

@media (max-width: 1100px) {
  .detail-body {
    grid-template-columns: minmax(0, 1fr);
  }

  .detail-side {
    position: static;
  }
}
</style>
