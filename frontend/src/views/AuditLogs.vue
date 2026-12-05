<!--
  审计日志检索（第二阶段）。
  面向管理员的「谁在什么时候对什么做了什么」查询：按操作人 / 动作 / 结果 / 时间范围过滤。
-->
<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2 class="page-head__title">审计日志</h2>
        <p class="page-head__desc">记录登录、工单、知识库、附件、对话与权限变更；仅供追溯，不提供修改</p>
      </div>
    </div>

    <div class="panel">
      <div class="toolbar">
        <el-form :inline="true" :model="query" @submit.prevent>
          <el-form-item label="操作人">
            <el-input v-model="query.actor" placeholder="账号" clearable style="width: 140px" />
          </el-form-item>
          <el-form-item label="动作">
            <el-input v-model="query.action" placeholder="如 ticket.update" clearable style="width: 180px" />
          </el-form-item>
          <el-form-item label="结果">
            <el-select v-model="query.result" placeholder="全部" clearable style="width: 120px">
              <el-option label="成功" value="SUCCESS" />
              <el-option label="失败" value="FAIL" />
            </el-select>
          </el-form-item>
          <el-form-item label="时间">
            <el-date-picker
              v-model="query.range"
              type="datetimerange"
              value-format="YYYY-MM-DDTHH:mm:ss"
              range-separator="至"
              start-placeholder="开始"
              end-placeholder="结束"
              style="width: 340px"
            />
          </el-form-item>
        </el-form>
        <div class="toolbar__actions">
          <el-button type="primary" @click="onSearch">查询</el-button>
          <el-button @click="onReset">重置</el-button>
        </div>
      </div>

      <el-table :data="list" v-loading="loading" element-loading-text="正在加载审计日志" row-key="id">
        <el-table-column prop="createTime" label="时间" width="180" />
        <el-table-column prop="actorName" label="操作人" width="120" show-overflow-tooltip />
        <el-table-column prop="action" label="动作" width="170" show-overflow-tooltip />
        <el-table-column label="对象" width="160">
          <template #default="{ row }">
            <span class="text-secondary">{{ row.targetType || '-' }}{{ row.targetId ? ' #' + row.targetId : '' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <StatusTag :type="row.result === 'SUCCESS' ? 'success' : 'error'">
              {{ row.result === 'SUCCESS' ? '成功' : '失败' }}
            </StatusTag>
          </template>
        </el-table-column>
        <el-table-column prop="ip" label="来源 IP" width="130" show-overflow-tooltip />
        <el-table-column prop="detail" label="参数摘要" min-width="240" show-overflow-tooltip />
        <template #empty>
          <div class="empty-state">
            <div class="empty-state__title">暂无审计记录</div>
            <div>调整筛选条件后重试</div>
          </div>
        </template>
      </el-table>

      <div class="table-footer">
        <span class="table-footer__total">共 {{ total }} 条</span>
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[20, 50, 100]"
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
import { queryAudit } from '../api/audit'
import StatusTag from '../components/StatusTag.vue'

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const query = reactive({ actor: '', action: '', result: '', range: [] })

const load = async () => {
  loading.value = true
  try {
    const params = { page: page.value, size: size.value }
    if (query.actor) params.actor = query.actor
    if (query.action) params.action = query.action
    if (query.result) params.result = query.result
    if (query.range && query.range.length === 2) {
      params.from = query.range[0]
      params.to = query.range[1]
    }
    const res = await queryAudit(params)
    list.value = res.records || []
    total.value = res.total || 0
  } catch (e) {
    // 错误提示由拦截器统一处理（无权限会返回 403）
  } finally {
    loading.value = false
  }
}

const onSearch = () => {
  page.value = 1
  load()
}

const onReset = () => {
  query.actor = ''
  query.action = ''
  query.result = ''
  query.range = []
  onSearch()
}

onMounted(load)
</script>
