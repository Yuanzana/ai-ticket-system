<!--
  主布局：左侧浅色导航 + 顶部页面标题 + 用户菜单 + 内容区。

  设计取舍：
  - 侧栏由深色 #001529 改为白底 + 1px 分割线：企业后台以「描边 + 留白」分区，
    深色侧栏在工单这类数据密集页面会与表格争视觉权重；
  - 菜单按「工单处理 / 系统配置」分组，用 12px 灰色分组标题分隔，不再靠颜色区分；
  - 顶部标题取路由 meta.title，保证每个页面标题只有一处定义。
-->
<template>
  <el-container class="layout">
    <el-aside class="layout__sider" width="208px">
      <div class="brand">
        <span class="brand__mark">IT</span>
        <span class="brand__text">
          <span class="brand__name">运维工单</span>
          <span class="brand__sub">Service Desk</span>
        </span>
      </div>

      <div class="nav-group__title">工单处理</div>
      <el-menu class="nav" :default-active="activeMenu" router>
        <el-menu-item index="/ticket/list">
          <el-icon><Document /></el-icon>
          <span>工单列表</span>
        </el-menu-item>
        <el-menu-item index="/ticket/submit">
          <el-icon><EditPen /></el-icon>
          <span>提交工单</span>
        </el-menu-item>
        <el-menu-item index="/chat">
          <el-icon><ChatDotRound /></el-icon>
          <span>AI 助手</span>
        </el-menu-item>
      </el-menu>

      <template v-if="isAdmin">
        <div class="nav-group__title">系统配置</div>
        <el-menu class="nav" :default-active="activeMenu" router>
          <el-menu-item index="/knowledge">
            <el-icon><Reading /></el-icon>
            <span>知识库管理</span>
          </el-menu-item>
        </el-menu>
      </template>
    </el-aside>

    <el-container class="layout__body">
      <el-header class="layout__header" height="56px">
        <div class="header-crumb">
          <span class="header-crumb__root">IT 运维工单</span>
          <span class="header-crumb__sep">/</span>
          <span class="header-crumb__current">{{ pageTitle }}</span>
        </div>

        <el-dropdown trigger="click" @command="onCommand">
          <span class="user-entry">
            <span class="user-entry__avatar">{{ avatarText }}</span>
            <span class="user-entry__name">{{ user.realName || user.username }}</span>
            <el-icon class="user-entry__arrow"><ArrowDown /></el-icon>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>
                {{ user.role === 'admin' ? '管理员' : '普通员工' }} · {{ user.username }}
              </el-dropdown-item>
              <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-header>

      <el-main class="layout__main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { ArrowDown, ChatDotRound, Document, EditPen, Reading } from '@element-plus/icons-vue'
import { clearLogin } from '../utils/request'
import { logout as apiLogout } from '../api/user'

const route = useRoute()
const router = useRouter()

const user = ref(JSON.parse(localStorage.getItem('ticket_user') || '{}'))
const isAdmin = computed(() => user.value.role === 'admin')

// 菜单高亮：详情页 /ticket/:id 归到「工单列表」下，避免没有高亮项
const activeMenu = computed(() => {
  const path = route.path
  if (path.startsWith('/ticket/') && !path.startsWith('/ticket/submit')) {
    return '/ticket/list'
  }
  return path
})

// 顶部标题取自路由 meta，单一事实源
const pageTitle = computed(() => route.meta.title || '工作台')

// 头像取姓名首字，不引入额外图片资源
const avatarText = computed(() => {
  const name = user.value.realName || user.value.username || '?'
  return String(name).trim().slice(0, 1).toUpperCase()
})

const onCommand = (command) => {
  if (command !== 'logout') {
    return
  }
  ElMessageBox.confirm('退出后需要重新登录，确定继续吗？', '退出登录', {
    confirmButtonText: '退出',
    cancelButtonText: '取消',
    type: 'warning'
  })
    .then(async () => {
      try {
        await apiLogout()
      } catch (e) {
        // 后端不可用时仍允许本地退出
      }
      clearLogin()
      router.push('/login')
    })
    .catch(() => {})
}
</script>

<style scoped>
.layout {
  height: 100vh;
}

/* ---------- 侧边栏 ---------- */
.layout__sider {
  display: flex;
  flex-direction: column;
  background: var(--bg-container);
  border-right: 1px solid var(--border-split);
  overflow-y: auto;
}

.brand {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
  height: var(--layout-header-height);
  padding: 0 var(--spacing-lg);
  border-bottom: 1px solid var(--border-split);
  flex-shrink: 0;
}

.brand__mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--radius-control);
  background: var(--color-primary);
  color: #fff;
  font-size: var(--text-caption);
  font-weight: 600;
  letter-spacing: 0.5px;
}

.brand__text {
  display: flex;
  flex-direction: column;
  line-height: 1.3;
}

.brand__name {
  font-size: var(--text-body);
  font-weight: 600;
  color: var(--text-primary);
}

.brand__sub {
  font-size: 11px;
  color: var(--text-tertiary);
  letter-spacing: 0.4px;
}

.nav-group__title {
  padding: var(--spacing-lg) var(--spacing-lg) var(--spacing-sm);
  font-size: var(--text-caption);
  color: var(--text-tertiary);
}

.nav {
  background: transparent;
  padding: 0 var(--spacing-sm);
}

.nav :deep(.el-menu-item) {
  height: 38px;
  line-height: 38px;
  margin-bottom: 2px;
  padding-left: var(--spacing-md) !important;
  border-radius: var(--radius-control);
  color: var(--text-secondary);
  font-size: var(--text-body);
}

.nav :deep(.el-menu-item:hover) {
  background: var(--fill-base);
  color: var(--text-primary);
}

.nav :deep(.el-menu-item.is-active) {
  background: var(--color-info-bg);
  color: var(--color-primary);
  font-weight: 500;
}

.nav :deep(.el-menu-item .el-icon) {
  margin-right: var(--spacing-sm);
  font-size: 16px;
}

/* ---------- 顶部 ---------- */
.layout__body {
  min-width: 0;
}

.layout__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 var(--layout-content-padding);
  background: var(--bg-container);
  border-bottom: 1px solid var(--border-split);
}

.header-crumb {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  font-size: var(--text-caption);
}

.header-crumb__root,
.header-crumb__sep {
  color: var(--text-tertiary);
}

.header-crumb__current {
  color: var(--text-primary);
  font-weight: 500;
}

.user-entry {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  cursor: pointer;
  padding: var(--spacing-xs) var(--spacing-sm);
  border-radius: var(--radius-control);
  outline: none;
}

.user-entry:hover {
  background: var(--fill-base);
}

.user-entry__avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: var(--color-info-bg);
  color: var(--color-info-text);
  font-size: var(--text-caption);
  font-weight: 500;
}

.user-entry__name {
  font-size: var(--text-body);
  color: var(--text-primary);
}

.user-entry__arrow {
  color: var(--text-tertiary);
  font-size: 12px;
}

/* ---------- 内容区 ---------- */
.layout__main {
  padding: var(--layout-content-padding);
  background: var(--bg-layout);
  overflow-y: auto;
}
</style>
