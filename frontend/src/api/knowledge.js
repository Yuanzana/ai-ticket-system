import request from '../utils/request'

// 新增知识 —— 后端自动向量化存入 Milvus
export function addKnowledge(data) {
    return request.post('/knowledge', data)
}

// 知识列表
export function listKnowledge(params) {
    return request.get('/knowledge', { params })
}

// 删除知识
export function deleteKnowledge(id) {
    return request.delete(`/knowledge/${id}`)
}