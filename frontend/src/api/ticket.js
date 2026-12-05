import request from '../utils/request'

// 提交工单 —— 异步模式下立即返回（aiStatus=QUEUED），AI 结果由详情页轮询获取
// idempotencyKey 用于安全重试：相同 key 不会重复创建工单
// data.faultType 可选：用户自选类型，先落库便于排队期间展示，LLM 失败时优先兜底
export function submitTicket(data, idempotencyKey) {
    const config = idempotencyKey
        ? { headers: { 'Idempotency-Key': idempotencyKey } }
        : undefined
    return request.post('/ticket', data, config)
}

// 分页查询 —— 参数：page / size / status / dateFrom / dateTo，返回 { list, total }
export function listTickets(params) {
    return request.get('/ticket', { params })
}

// 工单详情 —— 含 AI 建议、相似工单/知识（JSON 字符串）、AI 分析状态
export function getTicket(id) {
    return request.get(`/ticket/${id}`)
}

// AI 分析进度轮询 —— 轻量端点，只返回 { id, aiStatus, aiError }
// 到达终态（DONE/FAILED/SKIPPED）后再调 getTicket 刷新完整内容
// 轮询是后台行为：失败不应每 2 秒弹一次全局错误（silent），由详情页自己决定是否提示
export function getAiStatus(id) {
    return request.get(`/ticket/${id}/ai-status`, { silent: true })
}

// 更新状态 / 处理结果 / 指派 / 故障类型
// 字段级权限在后端：管理员可改全部；提交人只能对「已解决」的工单确认关闭（status=CLOSED）
// AI 对话的「待确认操作」也走这里，由用户点击确认后以本人令牌执行
export function updateTicket(id, data) {
    return request.put(`/ticket/${id}`, data)
}

// 重新分析 —— 仅「分析失败 / 已跳过」的工单，提交人或管理员可触发（后端重置 ai_attempt 后重新投递）
export function retryAi(id) {
    return request.post(`/ticket/${id}/ai-retry`)
}

// ---------- 附件（第一阶段）----------
// 上传：必须显式覆盖 Content-Type，否则实例默认的 application/json 会让后端拿不到文件
export function uploadAttachment(ticketId, file) {
    const fd = new FormData()
    fd.append('file', file)
    return request.post(`/ticket/${ticketId}/attachments`, fd, {
        headers: { 'Content-Type': 'multipart/form-data' }
    })
}

export function listAttachments(ticketId) {
    return request.get(`/ticket/${ticketId}/attachments`)
}

export function deleteAttachment(ticketId, attachmentId) {
    return request.delete(`/ticket/${ticketId}/attachments/${attachmentId}`)
}

// 下载走 fetch 而不是 axios 实例：实例的响应拦截器会按 JSON 解包，blob 会被破坏
export async function downloadAttachment(ticketId, attachmentId, filename) {
    const token = localStorage.getItem('ticket_token')
    const res = await fetch(`/api/ticket/${ticketId}/attachments/${attachmentId}/download`, {
        headers: token ? { Authorization: `Bearer ${token}` } : {}
    })
    if (!res.ok) {
        throw new Error(`下载失败（${res.status}）`)
    }
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename || 'attachment'
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
}

// ---------- 第二阶段：检索 / 批量 / 导出 ----------
export function searchTickets(q, page = 1, size = 10) {
    return request.get('/ticket/search', { params: { q, page, size } })
}

export function batchUpdateTickets(ids, payload) {
    return request.put('/ticket/batch', { ids, ...payload })
}

// 导出走 fetch：CSV 是文本流，axios 实例的解包拦截器不适用
export async function exportTicketsCsv(params = {}) {
    const qs = new URLSearchParams(params).toString()
    const token = localStorage.getItem('ticket_token')
    const res = await fetch(`/api/ticket/export${qs ? '?' + qs : ''}`, {
        headers: token ? { Authorization: `Bearer ${token}` } : {}
    })
    if (!res.ok) {
        throw new Error(`导出失败（${res.status}）`)
    }
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `tickets-${new Date().toISOString().slice(0, 10)}.csv`
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
}
