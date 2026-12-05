<!--
  提交工单：左侧表单（分两段：故障分类 / 问题描述）+ 右侧流程说明。

  表单规范（design-tokens 第 10 节）：
  - 标签 88px 定宽、必填项带红星、提交时校验、错误就地提示；
  - 长文本给字数上限与实时计数，避免超出后端限制才报错；
  - 底部操作右对齐，主按钮唯一；重置走 el-form 的 resetFields，连校验态一起清。
-->
<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2 class="page-head__title">提交工单</h2>
        <p class="page-head__desc">描述越具体，AI 给出的分类与处理建议越准确</p>
      </div>
    </div>

    <div class="submit-body">
      <div class="panel">
        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-width="88px"
          class="submit-form"
          v-loading="loading"
          @submit.prevent
        >
          <h3 class="section-title">故障分类</h3>
          <el-form-item label="优先级" prop="priority">
            <el-radio-group v-model="form.priority">
              <el-radio-button value="LOW">低</el-radio-button>
              <el-radio-button value="MEDIUM">中</el-radio-button>
              <el-radio-button value="HIGH">高</el-radio-button>
              <el-radio-button value="URGENT">紧急</el-radio-button>
            </el-radio-group>
            <div class="field-hint">优先级决定解决时限（SLA）：紧急 4 小时 / 高 12 小时 / 中 24 小时 / 低 48 小时</div>
          </el-form-item>
          <el-form-item label="故障类型" prop="faultType">
            <el-select v-model="form.faultType" clearable placeholder="不确定可不选，AI 会自动识别" style="width: 260px">
              <el-option label="网络" value="network" />
              <el-option label="硬件" value="hardware" />
              <el-option label="软件" value="software" />
              <el-option label="账号" value="account" />
              <el-option label="其他" value="other" />
            </el-select>
          </el-form-item>

          <h3 class="section-title section-title--spaced">问题描述</h3>
          <el-form-item label="标题" prop="title">
            <el-input
              v-model="form.title"
              maxlength="200"
              show-word-limit
              placeholder="一句话概括现象，如：电脑无法连接公司内网"
            />
          </el-form-item>
          <el-form-item label="故障描述" prop="description">
            <el-input
              v-model="form.description"
              type="textarea"
              :rows="7"
              maxlength="10000"
              show-word-limit
              placeholder="请写明：现象、出现时间、影响范围、已尝试过的操作"
            />
          </el-form-item>

          <div class="form-footer">
            <el-button @click="onReset">重置</el-button>
            <el-button type="primary" :loading="loading" @click="onSubmit">提交工单</el-button>
          </div>
        </el-form>
      </div>

      <!-- 右侧说明：降低「提交后没反应」的困惑，纯文字不占用主流程 -->
      <aside class="panel panel--tight submit-side">
        <h3 class="panel__title">提交后会发生什么</h3>
        <ol class="flow">
          <li>
            <span class="flow__index num">1</span>
            <div>
              <div class="flow__title">立即建单</div>
              <p class="flow__desc">工单先落库并返回编号，页面自动跳转详情</p>
            </div>
          </li>
          <li>
            <span class="flow__index num">2</span>
            <div>
              <div class="flow__title">异步分析</div>
              <p class="flow__desc">Agent 在后台识别故障类型、生成建议并检索相似工单，通常数秒内完成</p>
            </div>
          </li>
          <li>
            <span class="flow__index num">3</span>
            <div>
              <div class="flow__title">跟进处理</div>
              <p class="flow__desc">管理员流转状态并填写处理结果，你可在「已解决」后确认关闭</p>
            </div>
          </li>
        </ol>
      </aside>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { submitTicket } from '../api/ticket'

const router = useRouter()

// 表单数据 —— faultType 为用户自选类型（可空），后端先落库便于排队期间展示
const form = ref({ title: '', description: '', faultType: '', priority: 'MEDIUM' })
const formRef = ref(null)
const loading = ref(false)

const rules = {
  title: [
    { required: true, message: '请填写工单标题', trigger: 'blur' },
    { max: 200, message: '标题不能超过 200 字', trigger: 'blur' }
  ],
  description: [
    { required: true, message: '请填写故障描述', trigger: 'blur' },
    { min: 10, message: '描述至少 10 个字，便于 AI 判断', trigger: 'blur' }
  ]
}

// 幂等键 —— 一次提交尝试复用同一个 key，成功后再生成新的；
// 网络失败后用户重试不会产生重复工单
const idemKey = ref('')
const newIdemKey = () => (globalThis.crypto?.randomUUID
  ? globalThis.crypto.randomUUID()
  : 'k-' + Date.now() + '-' + Math.random().toString(16).slice(2))

// 提交后直接进入详情页：异步模式下提交秒回（QUEUED），
// AI 进度轮询与结果展示统一由详情页负责，不在提交页重复轮询
const onSubmit = async () => {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  loading.value = true
  if (!idemKey.value) {
    idemKey.value = newIdemKey()
  }
  try {
    const ticket = await submitTicket({
      title: form.value.title,
      description: form.value.description,
      faultType: form.value.faultType || '',
      priority: form.value.priority
    }, idemKey.value)
    // 本次提交已完成，下一次提交使用新的幂等键
    idemKey.value = ''
    ElMessage.success(ticket?.aiStatus === 'QUEUED' ? '工单已提交，AI 分析中' : '工单已提交')
    router.push(`/ticket/${ticket.id}`)
  } catch (e) {
    // 错误提示由拦截器统一处理
  } finally {
    loading.value = false
  }
}

// 重置：走 el-form 的 resetFields，连校验状态一起清掉
const onReset = () => {
  formRef.value?.resetFields()
  form.value = { title: '', description: '', faultType: '', priority: 'MEDIUM' }
}
</script>

<style scoped>
.submit-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: var(--spacing-lg);
  align-items: start;
}

.field-hint {
  margin-top: var(--spacing-xs);
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

.submit-form :deep(.el-form-item) {
  margin-bottom: var(--spacing-lg);
}

.section-title--spaced {
  margin-top: var(--spacing-xl);
}

.form-footer {
  display: flex;
  justify-content: flex-end;
  gap: var(--spacing-sm);
  padding-top: var(--spacing-lg);
  border-top: 1px solid var(--border-split);
}

/* 右侧流程说明：纯文字 + 序号，不使用彩色图标 */
.submit-side {
  position: sticky;
  top: 0;
}

.flow {
  margin: var(--spacing-lg) 0 0;
  padding: 0;
  list-style: none;
}

.flow li {
  display: flex;
  gap: var(--spacing-md);
  padding-bottom: var(--spacing-lg);
}

.flow li:last-child {
  padding-bottom: 0;
}

.flow__index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  flex-shrink: 0;
  border-radius: 50%;
  background: var(--color-info-bg);
  color: var(--color-info-text);
  font-size: var(--text-caption);
  line-height: 1;
}

.flow__title {
  font-size: var(--text-body);
  color: var(--text-primary);
  margin-bottom: 2px;
}

.flow__desc {
  margin: 0;
  font-size: var(--text-caption);
  line-height: 1.7;
  color: var(--text-secondary);
}

@media (max-width: 1100px) {
  .submit-body {
    grid-template-columns: minmax(0, 1fr);
  }

  .submit-side {
    position: static;
  }
}
</style>
