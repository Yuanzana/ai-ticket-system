import request from '../utils/request'

// 当前用户权限编码（前端据此决定菜单/按钮显隐）
export function myPermissions() {
    return request.get('/rbac/me')
}

export function listPermissions() {
    return request.get('/rbac/permissions')
}

export function listRoles() {
    return request.get('/rbac/roles')
}

export function setRolePermissions(role, codes) {
    return request.put(`/rbac/roles/${role}/permissions`, codes)
}

export function listDepartments() {
    return request.get('/rbac/departments')
}
