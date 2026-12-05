import request from '../utils/request'

// 操作审计检索（第二阶段）：需要 audit:read 权限
export function queryAudit(params) {
    return request.get('/audit', { params })
}
