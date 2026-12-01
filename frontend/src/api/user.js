import request from "../utils/request.js";

export function login(data) {
    return request.post('/user/login', data)
}

// 退出登录：后端会把当前 JWT 写入 Redis 黑名单，旧令牌立即失效
export function logout() {
    return request.post('/user/logout')
}
