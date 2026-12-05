/**
 * 窄屏判定（窗口宽度驱动的响应式开关）。
 *
 * 为什么不用 CSS media query：表格列是 v-for/组件结构，无法只靠样式隐藏某一列的 <col>，
 * 硬隐藏单元格会破坏列宽对齐。企业台账的常规做法是「窄屏只保留关键列」，
 * 因此这里给一个轻量的宽度判定，模板里用 v-if 决定是否渲染次要列。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'

export function useNarrow(maxWidth = 1100) {
  const narrow = ref(false)
  let pending = 0

  const apply = () => {
    pending = 0
    narrow.value = window.innerWidth <= maxWidth
  }

  // 同一帧内合并多次 resize：跨越阈值时模板会增删表格列，
  // 不节流的话拖拽窗口时每个像素都触发一次整表重排
  const update = () => {
    if (pending) return
    pending = requestAnimationFrame(apply)
  }

  onMounted(() => {
    apply()
    window.addEventListener('resize', update, { passive: true })
  })

  onBeforeUnmount(() => {
    window.removeEventListener('resize', update)
    if (pending) cancelAnimationFrame(pending)
  })

  return narrow
}
