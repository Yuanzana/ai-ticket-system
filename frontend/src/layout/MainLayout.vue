<!--
  主布局：左侧浅色导航 + 顶部面包屑 + 用户菜单 + 内容区。

  设计取舍：
  - 侧栏白底 + 1px 分割线：企业后台以「描边 + 留白」分区，深色侧栏会与数据表争视觉权重；
  - 菜单按「工单处理 / 系统配置」分组，12px 灰色分组标题分隔，不靠颜色区分；
  - 顶部标题取路由 meta.title，每个页面标题只有一处定义；
  - ≤900px 侧栏收成抽屉：手机上 208px 侧栏会把内容区压到 400px 以下，表格无法阅读；
  - 键盘可达：跳到主内容链接 + 抽屉可 Esc 关闭 + 焦点可见。
-->
<template>
  <a class="skip-link" href="#main-content">跳到主内容</a>

  <el-container class="layout">
    <!-- 移动端遮罩：点它或按 Esc 关闭抽屉 -->
    <div v-if="navOpen" class="nav-mask" @click="navOpen = false" />

    <el-aside :class="['layout__sider', { 'is-open': navOpen }]" width="208px">
      <div class="brand">
        <span class="brand__mark">IT</span>
        <span class="brand__text">
          <span class="brand__name">运维工单</span>
          <span class="brand__sub">Service Desk</span>
        </span>
      </div>

      <div class="nav-group__title">工单处理</div>
      <el-menu class="nav" :default-active="activeMenu" router @select="navOpen = false">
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
        <el-menu class="nav" :default-active="activeMenu" router @select="navOpen = false">
          <el-menu-item index="/knowledge">
            <el-icon><Reading /></el-icon>
            <span>知识库管理</span>
          </el-menu-item>
          <el-menu-item index="/rbac">
            <el-icon><Lock /></el-icon>
            <span>角色权限</span>
          </el-menu-item>
          <el-menu-item index="/audit">
            <el-icon><DocumentChecked /></el-icon>
            <span>审计日志</span>
          </el-menu-item>
        </el-menu>
      </template>
    </el-aside>

    <el-container class="layout__body">
      <el-header class="layout__header" height="56px">
        <div class="header-left">
          <el-button
            class="nav-toggle"
            link
            :icon="Expand"
            aria-label="打开导航菜单"
            @click="navOpen = true"
          />
          <div class="header-crumb">
            <span class="header-crumb__root">IT 运维工单</span>
            <span class="header-crumb__sep">/</span>
            <span class="header-crumb__current">{{ pageTitle }}</span>
          </div>
        </div>

        <div class="header-right">
          <!-- 通知铃铛（第一阶段）：站内信 + 未读角标，30s 轮询一次未读数 -->
          <el-popover placement="bottom-end" :width="340" trigger="click" @show="loadNotifications">
            <template #reference>
              <el-badge :value="unread" :hidden="!unread" :max="99" class="notify-badge">
                <el-button link :icon="Bell" aria-label="通知" />
              </el-badge>
            </template>
            <div class="notify">
              <div class="notify__head">
                <span>通知</span>
                <el-button link type="primary" :disabled="!unread" @click="onReadAll">全部已读</el-button>
              </div>
              <div v-if="!notifications.length" class="notify__empty">暂无通知</div>
              <ul v-else class="notify__list">
                <li
                  v-for="n in notifications"
                  :key="n.id"
                  :class="['notify__item', { 'is-unread': n.readFlag === 0 }]"
                  role="button"
                  tabindex="0"
                  @click="openNotification(n)"
                  @keydown.enter.prevent="openNotification(n)"
                >
                  <div class="notify__title">{{ n.title }}</div>
                  <div class="notify__content">{{ n.content }}</div>
                  <div class="notify__time">{{ formatDateTime(n.createTime) }}</div>
                </li>
              </ul>
            </div>
          </el-popover>

        <el-dropdown trigger="click" @command="onCommand">
          <!-- 用真实按钮做触发器：<span> 触发器键盘无法激活，Tab 之后按回车没反应 -->
          <el-button link class="user-entry" aria-label="用户菜单">
            <span class="user-entry__avatar">{{ avatarText }}</span>
            <span class="user-entry__name">{{ user.realName || user.username }}</span>
            <el-icon class="user-entry__arrow"><ArrowDown /></el-icon>
          </el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>
                {{ user.role === 'admin' ? '管理员' : '普通员工' }} · {{ user.username }}
              </el-dropdown-item>
              <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        </div>
      </el-header>

      <el-main id="main-content" class="layout__main" tabindex="-1">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { ArrowDown, Bell, ChatDotRound, Document, DocumentChecked, EditPen, Expand, Lock, Reading } from '@element-plus/icons-vue'
import { clearLogin } from '../utils/request'
import { logout as apiLogout } from '../api/user'
import { listNotifications, markAllRead, markRead, unreadCount } from '../api/notification'
import { formatDateTime } from '../utils/format'

const route = useRoute()
const router = useRouter()

const user = ref(JSON.parse(localStorage.getItem('ticket_user') || '{}'))
const isAdmin = computed(() => user.value.role === 'admin')

// 移动端导航抽屉
const navOpen = ref(false)

// 路由变化自动收起抽屉（否则点完菜单抽屉还盖在内容上）
watch(() => route.fullPath, () => {
  navOpen.value = false
})

// Esc 关闭抽屉
const onKeydown = (e) => {
  if (e.key === 'Escape') navOpen.value = false
}
onMounted(() => window.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))

// 菜单高亮：详情页 /ticket/:id 归到「工单列表」下，避免没有高亮项
const activeMenu = computed(() => {
  const path = route.path
  if (path.startsWith('/ticket/') && !path.startsWith('/ticket/submit')) {
    return '/ticket/list'
  }
  return path
})

const pageTitle = computed(() => route.meta.title || '工作台')

// ---------- 通知（第一阶段）----------
const unread = ref(0)
const notifications = ref([])
let notifyTimer = null

const refreshUnread = async () => {
  try {
    const res = await unreadCount()
    unread.value = res?.count || 0
  } catch (e) {
    // 静默失败：角标不准不影响主流程
  }
}

const loadNotifications = async () => {
  try {
    const res = await listNotifications(false, 1, 10)
    // 后端返回 MyBatis-Plus Page：records；兼容 list 以防将来换实现
    notifications.value = res?.records || res?.list || []
    refreshUnread()
  } catch (e) {
    // 错误提示由拦截器处理
  }
}

const openNotification = async (n) => {
  if (n.readFlag === 0) {
    await markRead(n.id).catch(() => {})
    n.readFlag = 1
    refreshUnread()
  }
  if (n.ticketId) {
    router.push(`/ticket/${n.ticketId}`)
  }
}

const onReadAll = async () => {
  await markAllRead()
  notifications.value.forEach(n => { n.readFlag = 1 })
  unread.value = 0
}

onMounted(() => {
  refreshUnread()
  notifyTimer = setInterval(refreshUnread, 30000)
})

onBeforeUnmount(() => {
  if (notifyTimer) clearInterval(notifyTimer)
})
const avatarText = computed(() => {
  const name = user.value.realName || user.value.username || '?'
  return String(name).trim().slice(0, 1).toUpperCase()
})

const onCommand = (command) => {
  if (command !== 'logout') return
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
  gap: var(--spacing-md);
  padding: 0 var(--layout-content-padding);
  background: var(--bg-container);
  border-bottom: 1px solid var(--border-split);
}

.header-left {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  min-width: 0;
}

.header-right {
  display: flex;
  align-items: center;
  gap: var(--spacing-md);
}

.notify-badge :deep(.el-badge__content) {
  top: 6px;
  right: 4px;
}

.notify__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: var(--spacing-sm);
  border-bottom: 1px solid var(--border-split);
  font-size: var(--text-body);
  font-weight: 500;
}

.notify__empty {
  padding: var(--spacing-xl) 0;
  text-align: center;
  color: var(--text-tertiary);
  font-size: var(--text-caption);
}

.notify__list {
  margin: 0;
  padding: 0;
  list-style: none;
  max-height: 360px;
  overflow-y: auto;
}

.notify__item {
  padding: var(--spacing-sm) var(--spacing-xs);
  border-bottom: 1px solid var(--border-split);
  cursor: pointer;
  border-radius: var(--radius-sm);
}

.notify__item:hover {
  background: var(--fill-base);
}

.notify__item.is-unread .notify__title::before {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 6px;
  border-radius: 50%;
  background: var(--color-error);
  vertical-align: middle;
}

.notify__title {
  font-size: var(--text-body);
  color: var(--text-primary);
}

.notify__content {
  margin-top: 2px;
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.notify__time {
  margin-top: 2px;
  font-size: 11px;
  color: var(--text-tertiary);
}

/* 汉堡按钮只在窄屏出现 */
.nav-toggle {
  display: none;
  font-size: 18px;
}

.header-crumb {
  display: flex;
  align-items: center;
  gap: var(--spacing-xs);
  font-size: var(--text-caption);
  min-width: 0;
}

.header-crumb__root,
.header-crumb__sep {
  color: var(--text-tertiary);
}

.header-crumb__current {
  color: var(--text-primary);
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-entry {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  height: auto;
  padding: var(--spacing-xs) var(--spacing-sm);
  border-radius: var(--radius-control);
  color: inherit;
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

.layout__main:focus {
  outline: none;
}

/* ---------- 移动端：侧栏变抽屉 ---------- */
.nav-mask {
  position: fixed;
  inset: 0;
  z-index: 1900;
  background: rgba(0, 0, 0, 0.35);
}

@media (max-width: 900px) {
  .nav-toggle {
    display: inline-flex;
  }

  .layout__sider {
    position: fixed;
    top: 0;
    bottom: 0;
    left: 0;
    z-index: 2000;
    transform: translateX(-100%);
    transition: transform 0.2s ease;
    box-shadow: var(--shadow-popup);
  }

  .layout__sider.is-open {
    transform: translateX(0);
  }

  .layout__main {
    padding: var(--spacing-lg);
  }

  .header-crumb__root,
  .header-crumb__sep {
    display: none;
  }
}

@media (max-width: 480px) {
  .user-entry__name,
  .user-entry__arrow {
    display: none;
  }
}
</style>
