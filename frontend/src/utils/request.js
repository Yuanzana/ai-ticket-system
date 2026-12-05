import axios from 'axios'
import { ElMessage } from 'element-plus'

// localStorage key —— 与开发文档保持一致（下划线）
const TOKEN_KEY = 'ticket_token'
const USER_KEY = 'ticket_user'

// 创建实例 —— charset=UTF-8 防后端中文乱码
// timeout 保持「后端 < Nginx < 前端」的严格顺序：后端对话读超时 120s、Nginx 150s、前端 180s，
// 这样慢请求先由后端降级返回，用户看到的是提示文案而不是浏览器/代理的硬超时
// baseURL 固定为同源 /api：开发期由 vite 代理转给 8080，生产由 Nginx 反向代理
const request = axios.create({
    baseURL: '/api',
    timeout: 180000,
    headers: { 'Content-Type': 'application/json;charset=UTF-8' }
})

// 清除本地登录状态
export function clearLogin() {
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
}

// 回到登录页（动态 import 避免与 router 循环依赖）
const redirectToLogin = () => {
    import('../router').then(r => {
        if (r.default.currentRoute.value.path !== '/login') {
            r.default.push('/login')
        }
    })
}

// 请求拦截器 —— 只注入登录令牌（后端 Sa-Token 认 Authorization: Bearer）
// 不再附带 X-User-Id / X-User-Role 身份头：身份只能由令牌决定，任何可伪造的头都是越权入口
request.interceptors.request.use(function (config) {
    const token = localStorage.getItem(TOKEN_KEY)
    if (token) {
        config.headers['Authorization'] = 'Bearer ' + token
    }
    return config
}, function (error) {
    return Promise.reject(error)
})

// 响应拦截器 —— 统一解包 Result 格式
request.interceptors.response.use(function (response) {
    const data = response.data
    // 业务码 200：直接返回解包后的业务数据
    if (data.code === 200) {
        return data.data
    }
    // 未登录 / 令牌失效：只认 HTTP 401 或业务码 401（不依赖中文文案匹配）
    if (response.status === 401 || data.code === 401) {
        clearLogin()
        redirectToLogin()
    }
    // 非 200：弹错并 reject，让页面走 catch（config.silent 的请求静默失败）
    if (!response.config?.silent) {
        ElMessage.error(data.msg || '请求失败')
    }
    return Promise.reject(new Error(data.msg || '请求失败'))
}, function (error) {
    const status = error.response?.status
    const code = error.response?.data?.code
    const msg = error.response?.data?.msg
    // 401：登录失效，清状态回登录页，处理完直接返回避免二次弹错
    if (status === 401 || code === 401) {
        clearLogin()
        ElMessage.error(msg || '登录过期，请重新登录')
        redirectToLogin()
        return Promise.reject(error)
    }
    // 其他网络/HTTP 错误（silent 请求不弹错）
    if (!error.config?.silent) {
        if (status === 429) {
            // 限流是「稍后再试」而不是故障，提示要说清等多久
            ElMessage.warning(msg || '操作过于频繁，请稍后再试')
        } else if (status === 403) {
            ElMessage.error(msg || '当前账号无此操作权限')
        } else {
            ElMessage.error(msg || '网络异常')
        }
    }
    return Promise.reject(error)
})

export default request
