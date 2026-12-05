<!--
  工单列表：页面标题 + 筛选条 + 数据表格 + 分页。

  设计要点（对照 design-tokens 第 7 节）：
  - ID / 时间列右对齐 + 等宽数字，方便纵向比对；
  - 标题单行省略，hover 显示全文，不撑破列宽；
  - 状态用统一 StatusTag（浅底 + 深字 + 同色点），分类用中性 kind-tag，两者不混用；
  - 主操作（新建）在页头，表格内只放文字按钮，避免一屏出现多个主按钮。
-->
<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2 class="page-head__title">工单列表</h2>
        <p class="page-head__desc">员工仅可见本人提交的工单；管理员可见全部并负责状态流转</p>
      </div>
      <div class="page-head__actions">
        <el-button :icon="Refresh" @click="load">刷新</el-button>
        <el-button v-if="isAdmin" :icon="Download" :loading="exporting" @click="onExport">导出 CSV</el-button>
        <el-button type="primary" @click="router.push('/ticket/submit')">新建工单</el-button>
      </div>
    </div>

    <div class="panel">
      <!-- 筛选区：左筛选、右操作 -->
      <div class="toolbar">
        <el-form :inline="true" :model="query" @submit.prevent>
          <el-form-item label="关键词">
            <el-input
              v-model="query.keyword"
              placeholder="标题或描述中的词"
              clearable
              style="width: 200px"
              @keyup.enter="onSearch"
            />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="query.status" placeholder="全部" clearable style="width: 140px">
              <el-option label="待处理" value="PENDING" />
              <el-option label="处理中" value="PROCESSING" />
              <el-option label="已解决" value="RESOLVED" />
              <el-option label="已关闭" value="CLOSED" />
            </el-select>
          </el-form-item>
          <el-form-item label="提交时间">
            <el-date-picker
              v-model="query.dateRange"
              type="daterange"
              value-format="YYYY-MM-DD"
              range-separator="至"
              start-placeholder="开始日期"
              end-placeholder="结束日期"
              style="width: 260px"
            />
          </el-form-item>
        </el-form>
        <div class="toolbar__actions">
          <el-button type="primary" @click="onSearch">查询</el-button>
          <el-button @click="onReset">重置</el-button>
        </div>
      </div>

      <!-- 手机端：表格列必然溢出，改成卡片列表（信息不减少，只是重排） -->
      <div v-if="isPhone" class="ticket-cards" v-loading="loading" element-loading-text="正在加载工单">
        <article v-for="row in list" :key="row.id" class="ticket-card">
          <h3 class="ticket-card__title">{{ row.title }}</h3>
          <div class="ticket-card__meta num">#{{ row.id }} · {{ formatDateTime(row.createTime) }}</div>
          <div class="ticket-card__tags">
            <StatusTag :type="statusTagType(row.status)">{{ statusLabel[row.status] || row.status }}</StatusTag>
            <StatusTag :type="aiTagType(row.aiStatus)">{{ aiStatusLabel[row.aiStatus] || row.aiStatus || '未分析' }}</StatusTag>
            <StatusTag :type="priorityTagType(row.priority)">{{ priorityLabel[row.priority] || row.priority }}</StatusTag>
            <span v-if="row.faultType" class="kind-tag">{{ faultTypeLabel[row.faultType] || row.faultType }}</span>
          </div>
          <el-button link type="primary" @click="router.push(`/ticket/${row.id}`)">查看详情</el-button>
        </article>
        <div v-if="!list.length && !loading" class="empty-state">
          <div class="empty-state__title">暂无工单</div>
          <div>当前筛选条件下没有数据，可调整条件或新建工单</div>
        </div>
      </div>

      <!-- 批量操作条：选中后出现，只对管理员开放（后端同样校验） -->
      <div v-if="isAdmin && selected.length" class="batch-bar">
        <span>已选 {{ selected.length }} 条</span>
        <el-select v-model="batchStatus" placeholder="批量改状态" clearable size="small" style="width: 140px">
          <el-option label="处理中" value="PROCESSING" />
          <el-option label="已解决" value="RESOLVED" />
          <el-option label="已关闭" value="CLOSED" />
        </el-select>
        <el-button size="small" type="primary" :loading="batching" :disabled="!batchStatus" @click="onBatch">应用</el-button>
      </div>

      <el-table
        v-else
        :data="list"
        v-loading="loading"
        element-loading-text="正在加载工单"
        class="ticket-table"
        row-key="id"
        @selection-change="onSelectionChange"
      >
        <el-table-column v-if="isAdmin" type="selection" width="44" />
        <!-- 标题与编号/时间合并成一列：台账里标题是主信息，编号与时间作为副信息跟随，
             既省掉两列宽度（窄屏不再横向滚动），也不丢失关键字段 -->
        <el-table-column label="工单" :min-width="isNarrow ? 200 : 260">
          <template #default="{ row }">
            <div class="cell-main">
              <span class="cell-main__title" :title="row.title">{{ row.title }}</span>
              <span class="cell-main__meta num">
                #{{ row.id }} · {{ formatDateTime(row.createTime) }}
                <span v-if="row.slaBreached === 1" class="cell-main__overdue">已超时</span>
              </span>
            </div>
          </template>
        </el-table-column>
        <el-table-column v-if="!isNarrow" label="类型" width="88">
          <template #default="{ row }">
            <span v-if="row.faultType" class="kind-tag">{{ faultTypeLabel[row.faultType] || row.faultType }}</span>
            <span v-else class="text-secondary">未分类</span>
          </template>
        </el-table-column>
        <el-table-column v-if="!isNarrow" label="优先级" width="88">
          <template #default="{ row }">
            <StatusTag :type="priorityTagType(row.priority)">{{ priorityLabel[row.priority] || row.priority }}</StatusTag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <StatusTag :type="statusTagType(row.status)">{{ statusLabel[row.status] || row.status }}</StatusTag>
          </template>
        </el-table-column>
        <el-table-column v-if="!isNarrow" label="AI 分析" width="100">
          <template #default="{ row }">
            <StatusTag :type="aiTagType(row.aiStatus)">{{ aiStatusLabel[row.aiStatus] || row.aiStatus || '未分析' }}</StatusTag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="88" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/ticket/${row.id}`)">详情</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <div class="empty-state">
            <div class="empty-state__title">暂无工单</div>
            <div>当前筛选条件下没有数据，可调整条件或新建工单</div>
          </div>
        </template>
      </el-table>

      <!-- 分页：右下角，总数文案在左 -->
      <div class="table-footer">
        <span class="table-footer__total">共 {{ total }} 条</span>
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50]"
          layout="sizes, prev, pager, next"
          :total="total"
          background
          @current-change="load"
          @size-change="onSearch"
        />
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Download, Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { batchUpdateTickets, exportTicketsCsv, listTickets, searchTickets } from '../api/ticket'
import { formatDateTime } from '../utils/format'
import { useNarrow } from '../utils/responsive'
import StatusTag from '../components/StatusTag.vue'

const router = useRouter()

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)

// 窄屏（<1100）只保留关键列：类型与 AI 分析让位，避免固定操作列盖住「状态」
const isNarrow = useNarrow(1100)
// 手机（<768）整表换成卡片列表：7 列在 390px 宽下必然溢出，横向滚动查工单几乎不可用
const isPhone = useNarrow(768)



// 搜索表单：status 单选，dateRange 为 [开始日期, 结束日期]（YYYY-MM-DD）
const query = reactive({ status: '', dateRange: [], keyword: '' })

// 管理员才显示导出与批量操作（后端另有权限点校验）
const isAdmin = (() => {
  try {
    return JSON.parse(localStorage.getItem('ticket_user') || '{}').role === 'admin'
  } catch (e) {
    return false
  }
})()

const selected = ref([])
const batchStatus = ref('')
const batching = ref(false)
const exporting = ref(false)

const onSelectionChange = (rows) => {
  selected.value = rows
}

const statusLabel = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  RESOLVED: '已解决',
  CLOSED: '已关闭'
}

const faultTypeLabel = {
  network: '网络',
  hardware: '硬件',
  software: '软件',
  account: '账号',
  other: '其他'
}

// AI 分析状态：与详情页保持同一套文案与色义
const aiStatusLabel = {
  NONE: '未分析',
  QUEUED: '排队中',
  RUNNING: '分析中',
  DONE: '已完成',
  FAILED: '失败',
  SKIPPED: '已跳过'
}

// 优先级（第一阶段）：与 SLA 时限对应，紧急用错误色、低用中性色
const priorityLabel = { LOW: '低', MEDIUM: '中', HIGH: '高', URGENT: '紧急' }
const priorityTagType = (p) => ({ URGENT: 'error', HIGH: 'warning', MEDIUM: 'info', LOW: 'default' }[p] || 'default')

// 状态到语义色的映射集中在一处，避免各页面各写一套
const statusTagType = (status) => ({
  PENDING: 'warning',
  PROCESSING: 'info',
  RESOLVED: 'success',
  CLOSED: 'default'
}[status] || 'default')

const aiTagType = (aiStatus) => ({
  DONE: 'success',
  RUNNING: 'info',
  QUEUED: 'warning',
  FAILED: 'error',
  SKIPPED: 'default',
  NONE: 'default'
}[aiStatus] || 'default')

// 加载列表 —— dateRange 拆为 dateFrom / dateTo
const load = async () => {
  loading.value = true
  try {
    const params = { page: page.value, size: size.value }
    if (query.status) params.status = query.status
    if (query.dateRange && query.dateRange.length === 2) {
      params.dateFrom = query.dateRange[0]
      params.dateTo = query.dateRange[1]
    }
    // 有关键词时走全文检索（相关度排序），否则走普通列表
    const res = query.keyword
      ? await searchTickets(query.keyword, page.value, size.value)
      : await listTickets(params)
    list.value = res.list || []
    total.value = res.total || 0
  } catch (e) {
    // 错误提示由拦截器统一处理
  } finally {
    loading.value = false
  }
}

// 查询 / 切换每页条数：先回到第 1 页再显式加载。
// 注意不能指望改 page 触发 @current-change —— 程序化赋值不会触发该事件（只有 setter 才会），
// 于是「停在第 3 页点查询」时列表不刷新。
const onSearch = () => {
  page.value = 1
  load()
}

const onReset = () => {
  query.status = ''
  query.dateRange = ''
  query.keyword = ''
  onSearch()
}

// 批量改状态：逐条返回结果，失败的条目单独提示，不影响其它条目
const onBatch = async () => {
  if (!selected.value.length || !batchStatus.value) return
  batching.value = true
  try {
    const ids = selected.value.map(r => r.id)
    const results = await batchUpdateTickets(ids, { status: batchStatus.value })
    const failed = results.filter(r => !r.success)
    if (failed.length) {
      ElMessage.warning(`成功 ${results.length - failed.length} 条，失败 ${failed.length} 条：`
        + failed.slice(0, 3).map(f => `#${f.id} ${f.message}`).join('；'))
    } else {
      ElMessage.success(`已批量更新 ${results.length} 条`)
    }
    batchStatus.value = ''
    selected.value = []
    load()
  } catch (e) {
    // 错误提示由拦截器处理
  } finally {
    batching.value = false
  }
}

// 导出：沿用当前筛选条件（状态 + 日期范围）
const onExport = async () => {
  const ok = await ElMessageBox.confirm('导出当前筛选条件下的工单（最多 5000 条），继续吗？', '导出 CSV', {
    confirmButtonText: '导出',
    cancelButtonText: '取消'
  }).then(() => true).catch(() => false)
  if (!ok) return
  exporting.value = true
  try {
    const params = {}
    if (query.status) params.status = query.status
    if (query.dateRange && query.dateRange.length === 2) {
      params.dateFrom = query.dateRange[0]
      params.dateTo = query.dateRange[1]
    }
    await exportTicketsCsv(params)
  } catch (e) {
    ElMessage.error(e.message || '导出失败')
  } finally {
    exporting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
/* 手机端卡片列表：每张卡是一张工单，主信息在上、状态标签居中、操作在下 */
.batch-bar {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  margin-bottom: var(--spacing-md);
  padding: var(--spacing-sm) var(--spacing-md);
  border: 1px solid var(--color-info-bg);
  border-radius: var(--radius-control);
  background: var(--color-info-bg);
  font-size: var(--text-body);
  color: var(--text-primary);
}

.batch-bar {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  margin-bottom: var(--spacing-md);
  padding: var(--spacing-sm) var(--spacing-md);
  border: 1px solid var(--color-info-bg);
  border-radius: var(--radius-control);
  background: var(--color-info-bg);
  font-size: var(--text-body);
  color: var(--text-primary);
}

.ticket-cards {
  display: flex;
  flex-direction: column;
  gap: var(--spacing-md);
}

.ticket-card {
  padding: var(--spacing-lg);
  border: 1px solid var(--border-split);
  border-radius: var(--radius-card);
  background: var(--bg-container);
}

.ticket-card__title {
  margin: 0 0 var(--spacing-xs);
  font-size: var(--text-subtitle);
  font-weight: 500;
  line-height: 1.5;
  color: var(--text-primary);
}

.ticket-card__meta {
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

.ticket-card__tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--spacing-sm);
  margin: var(--spacing-md) 0 var(--spacing-sm);
}

/* 主信息 + 副信息两行结构：主行 14px、副行 12px 三级灰 */
.cell-main {
  min-width: 0;
}

.cell-main__title {
  display: block;
  overflow: hidden;
  font-size: var(--text-body);
  color: var(--text-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-main__meta {
  display: block;
  margin-top: 2px;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

/* 超时红标：只用语义色，不加背景，避免与状态标签抢注意力 */
.cell-main__overdue {
  margin-left: var(--spacing-xs);
  color: var(--color-error-text);
  font-weight: 500;
}
</style>
