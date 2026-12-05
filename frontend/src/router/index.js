import { createRouter, createWebHistory } from 'vue-router'

// 路由懒加载：按页面拆分 chunk，避免首屏一次性加载全部视图
const MainLayout = () => import('../layout/MainLayout.vue')
const Login = () => import('../views/Login.vue')
const TicketList = () => import('../views/TicketList.vue')
const TicketSubmit = () => import('../views/TicketSubmit.vue')
const TicketDetail = () => import('../views/TicketDetail.vue')
const KnowledgeManage = () => import('../views/KnowledgeManage.vue')
const ChatWindow = () => import('../views/ChatWindow.vue')
const AuditLogs = () => import('../views/AuditLogs.vue')
const RolePermissions = () => import('../views/RolePermissions.vue')

// 路由表 —— meta.requiresAuth 需登录；meta.adminOnly 仅管理员
const routes = [
    {
        path: '/login',
        component: Login,
        meta: { title: '登录' }
    },
    {
        path: '/',
        component: MainLayout,
        redirect: '/ticket/list',
        meta: { requiresAuth: true },
        children: [
            // 注意：/ticket/list、/ticket/submit 必须写在 /ticket/:id 之前，避免被动态路由抢先匹配
            // meta.title 是顶部标题与菜单文案的单一事实源（MainLayout 读取）
            { path: 'ticket/list', component: TicketList, meta: { title: '工单列表' } },
            { path: 'ticket/submit', component: TicketSubmit, meta: { title: '提交工单' } },
            { path: 'ticket/:id', component: TicketDetail, props: true, meta: { title: '工单详情' } },
            { path: 'knowledge', component: KnowledgeManage, meta: { title: '知识库管理', adminOnly: true } },
            { path: 'chat', component: ChatWindow, meta: { title: 'AI 助手' } },
            // 第二阶段：治理类页面，仅管理员（后端另有权限点校验）
            { path: 'audit', component: AuditLogs, meta: { title: '审计日志', adminOnly: true } },
            { path: 'rbac', component: RolePermissions, meta: { title: '角色权限', adminOnly: true } }
        ]
    }
]

const router = createRouter({
    routes,
    history: createWebHistory()
})

// 全局守卫 —— 只是体验优化，真正的鉴权由后端完成（不合法请求一律拒绝）
router.beforeEach((to) => {
    const token = localStorage.getItem('ticket_token')
    // 需登录页面且无 token → 去登录页
    if (to.meta.requiresAuth && !token) {
        return '/login'
    }
    // 已登录访问登录页 → 直接进工单列表
    if (to.path === '/login' && token) {
        return '/ticket/list'
    }
    // 仅管理员页面校验角色
    if (to.meta.adminOnly) {
        const user = JSON.parse(localStorage.getItem('ticket_user') || 'null')
        if (!user || user.role !== 'admin') {
            return '/ticket/list'
        }
    }
    return true
})

export default router