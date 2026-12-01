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

  const update = () => {
    narrow.value = window.innerWidth <= maxWidth
  }

  onMounted(() => {
    update()
    window.addEventListener('resize', update)
  })

  onBeforeUnmount(() => {
    window.removeEventListener('resize', update)
  })

  return narrow
}
