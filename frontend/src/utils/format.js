/**
 * 展示层格式化工具。
 *
 * 后端 LocalDateTime 序列化为 ISO 形式（2026-12-01T15:22:23），直接展示会出现刺眼的 "T"，
 * 且秒对台账阅读没有意义。统一在这一处转换，避免各页面各写一遍 replace/slice。
 */

/** 日期时间：2026-12-01T15:22:23 → 2026-12-01 15:22；空值返回占位符 */
export function formatDateTime(value, placeholder = '-') {
  if (!value) {
    return placeholder
  }
  const text = String(value).replace('T', ' ')
  // 有秒则截到分钟，保留日期部分不变
  return text.length >= 16 ? text.slice(0, 16) : text
}
