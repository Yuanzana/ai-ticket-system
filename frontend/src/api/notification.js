import request from '../utils/request'

// 站内通知（第一阶段）：userId 一律由后端从令牌取，前端不传
export function listNotifications(unreadOnly = false, page = 1, size = 10) {
    return request.get('/notification', { params: { unreadOnly, page, size } })
}

export function unreadCount() {
    return request.get('/notification/unread-count', { silent: true })
}

export function markRead(id) {
    return request.put(`/notification/${id}/read`)
}

export function markAllRead() {
    return request.put('/notification/read-all')
}
