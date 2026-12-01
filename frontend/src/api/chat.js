import request from '../utils/request'

// 发送消息 —— 返回 { reply, faultType, toolCalls }
// sessionId 对应服务端的对话记忆（存在 Agent 独占 Redis）：同一 sessionId 的最近若干轮会作为上下文带给模型
// ticketId 为页面关联的工单（详情页「问 AI」带过来）：Agent 会优先围绕这张工单查询或操作
// 后端会附带当前用户 ID：会话登记到本人的会话列表（最多保留 N 个），往别人的会话里写会被 400 拒绝
// toolCalls 里 needs_confirm=true 的条目是 Agent 生成的「待确认写操作」，
// 页面展示确认按钮，用户点击后调 api/ticket.updateTicket 以本人令牌执行
export function sendMessage(sessionId, message, ticketId) {
  return request.post('/chat', { sessionId, message, ticketId })
}

// 会话列表 —— 返回 { userId, sessions:[{ sessionId, title, updatedAt, messageCount }], maxSessions }
// 最近使用在前，服务端每个用户最多保留 maxSessions 个；静默请求：Agent 不可用时按无会话处理
export function getSessions() {
  return request.get('/chat/sessions', { silent: true })
}

// 拉取会话历史 —— 返回 { sessionId, messages:[{role, content}], maxRounds }
// 静默请求：Agent 不可用 / 会话不属于本人 / 已过期时返回空列表，页面保留欢迎语即可
export function getHistory(sessionId) {
  return request.get('/chat/history', { params: { sessionId }, silent: true })
}

// 删除会话（记忆 + 列表项）—— 会话列表里的删除按钮调用
export function clearHistory(sessionId) {
  return request.delete('/chat/history', { params: { sessionId }, silent: true })
}
