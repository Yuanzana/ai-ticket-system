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
