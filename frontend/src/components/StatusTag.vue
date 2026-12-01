<!--
  状态标签 —— 全站统一的状态呈现（浅底 + 深字 + 同色点）。

  为什么不用 el-tag：
  1) 规范要求「浅底 + 深字 + 同色点」这种固定形制，el-tag 的三档色阶与圆角与之一致性差；
  2) 状态语义只有 5 种，集中在一处定义，避免各页面各写一套映射导致颜色漂移。
-->
<template>
  <span :class="['status-tag', `status-tag--${type}`]">
    <slot />
  </span>
</template>

<script setup>
defineProps({
  /** success | info | warning | error | default */
  type: {
    type: String,
    default: 'default'
  }
})
</script>
