<!--
  知识库管理：左侧新增表单（窄栏、常驻）+ 右侧知识列表（主区）。

  结构决策：新增是低频操作，适合放窄栏而不是占满整屏；
  列表是高频查看对象，占主区。用 1px 分割线分区，不再用 el-divider 硬切。
-->
<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2 class="page-head__title">知识库管理</h2>
        <p class="page-head__desc">新增内容会自动向量化写入 Milvus，作为 AI 助手的检索依据</p>
      </div>
    </div>

    <div class="knowledge-body">
      <!-- 新增表单 -->
      <section class="panel panel--tight knowledge-form">
        <div class="panel__head">
          <h3 class="panel__title">新增知识</h3>
        </div>
        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent>
          <el-form-item label="标题" prop="title">
            <el-input v-model="form.title" maxlength="120" show-word-limit placeholder="如：打印机脱机排查步骤" />
          </el-form-item>
          <el-form-item label="分类" prop="category">
            <el-select v-model="form.category" clearable placeholder="选填" style="width: 100%">
              <el-option label="网络" value="network" />
              <el-option label="硬件" value="hardware" />
              <el-option label="软件" value="software" />
              <el-option label="账号" value="account" />
              <el-option label="其他" value="other" />
            </el-select>
          </el-form-item>
          <el-form-item label="内容" prop="content">
            <el-input
              v-model="form.content"
              type="textarea"
              :rows="6"
              maxlength="20000"
              show-word-limit
              placeholder="写明现象、判断依据、操作步骤与验证方式"
            />
          </el-form-item>
          <div class="form-footer">
            <el-button :loading="submitting" type="primary" @click="onAdd">添加</el-button>
          </div>
        </el-form>
      </section>

      <!-- 列表 -->
      <section class="panel">
        <div class="panel__head">
          <div>
            <h3 class="panel__title">知识条目</h3>
            <p class="panel__desc">向量化由后台任务异步完成，可随时刷新状态</p>
          </div>
          <div class="toolbar__actions">
            <span class="text-caption">共 {{ list.length }} 条</span>
            <el-button :icon="Refresh" @click="load">刷新</el-button>
          </div>
        </div>

        <el-table :data="list" v-loading="loading" class="knowledge-table" row-key="id">
          <!-- 标题 + 内容摘要合并成「知识」列：主信息在上、摘要在下，
               既省列宽（窄屏不横向滚动），也比截断的纯标题更好判断内容 -->
          <el-table-column label="知识" :min-width="isPhone ? 180 : 240">
            <template #default="{ row }">
              <div class="cell-main">
                <span class="cell-main__title" :title="row.title">{{ row.title }}</span>
                <span class="cell-main__meta num">#{{ row.id }} · {{ row.content }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column v-if="!isNarrow" label="分类" width="84">
            <template #default="{ row }">
              <span v-if="row.category" class="kind-tag">{{ categoryLabel[row.category] || row.category }}</span>
              <span v-else class="text-secondary">-</span>
            </template>
          </el-table-column>
          <el-table-column label="向量化" width="110">
            <template #default="{ row }">
              <!-- vectorId 由后台 Worker 异步写入：为空表示仍在排队/处理中 -->
              <!-- 列宽有限，标签用 3 个字（完整说明在面板描述里），避免被省略号截断 -->
              <StatusTag :type="row.vectorId ? 'success' : 'warning'">
                {{ row.vectorId ? '已同步' : '排队中' }}
              </StatusTag>
            </template>
          </el-table-column>
          <el-table-column v-if="!isPhone" label="创建时间" width="130" align="right">
            <template #default="{ row }">
              <span class="num text-caption">{{ formatDateTime(row.createTime) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="72" fixed="right">
            <template #default="{ row }">
              <el-popconfirm title="删除后 AI 将不再引用该条内容，确定删除？" width="240" @confirm="onDelete(row.id)">
                <template #reference>
                  <el-button link type="danger">删除</el-button>
                </template>
              </el-popconfirm>
            </template>
          </el-table-column>

          <template #empty>
            <div class="empty-state">
              <div class="empty-state__title">暂无知识条目</div>
              <div>在左侧添加第一条运维知识</div>
            </div>
          </template>
        </el-table>
      </section>
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { addKnowledge, deleteKnowledge, listKnowledge } from '../api/knowledge'
import { formatDateTime } from '../utils/format'
import { useNarrow } from '../utils/responsive'
import StatusTag from '../components/StatusTag.vue'

const list = ref([])
const form = ref({ title: '', content: '', category: '' })
const formRef = ref(null)
const loading = ref(false)
const submitting = ref(false)

// 窄屏隐藏次要列，保证「知识 / 向量化 / 操作」三列可见不重叠
const isNarrow = useNarrow(1100)
// 手机再收掉创建时间，并把标题列压到 180，三列刚好落在 390px 屏内
const isPhone = useNarrow(768)

const categoryLabel = {
  network: '网络',
  hardware: '硬件',
  software: '软件',
  account: '账号',
  other: '其他'
}

const rules = {
  title: [{ required: true, message: '请填写标题', trigger: 'blur' }],
  content: [{ required: true, message: '请填写内容', trigger: 'blur' }]
}

// 加载列表 —— 兼容数组或 { list } 两种返回结构
const load = async () => {
  loading.value = true
  try {
    const res = await listKnowledge()
    list.value = Array.isArray(res) ? res : (res.list || [])
  } catch (e) {
    // 错误提示由拦截器统一处理
  } finally {
    loading.value = false
  }
}

// 添加 —— 后端只落库并投递向量化任务，Worker 异步写入 Milvus；
// 列表「向量化」列会显示进度，可点「刷新」查看最新结果
const onAdd = async () => {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  submitting.value = true
  try {
    await addKnowledge(form.value)
    ElMessage.success('已添加，向量化中')
    form.value = { title: '', content: '', category: '' }
    formRef.value?.clearValidate()
    load()
  } catch (e) {
    // 错误提示由拦截器统一处理
  } finally {
    submitting.value = false
  }
}

// 删除 —— 成功后刷新列表
const onDelete = async (id) => {
  try {
    await deleteKnowledge(id)
    ElMessage.success('已删除')
    load()
  } catch (e) {
    // 错误提示由拦截器统一处理
  }
}

onMounted(load)
</script>

<style scoped>
.knowledge-body {
  display: grid;
  grid-template-columns: 380px minmax(0, 1fr);
  gap: var(--spacing-lg);
  align-items: start;
}

.knowledge-form {
  position: sticky;
  top: 0;
}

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
  overflow: hidden;
  font-size: var(--text-caption);
  color: var(--text-tertiary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.knowledge-form :deep(.el-form-item) {
  margin-bottom: var(--spacing-md);
}

.knowledge-form :deep(.el-form-item__label) {
  padding-bottom: var(--spacing-xs);
}

.form-footer {
  display: flex;
  justify-content: flex-end;
  padding-top: var(--spacing-sm);
}

@media (max-width: 1200px) {
  .knowledge-body {
    grid-template-columns: minmax(0, 1fr);
  }

  .knowledge-form {
    position: static;
  }
}
</style>
