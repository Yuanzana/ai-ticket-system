<!--
  应用根：全局注入 Element Plus 中文语言包。

  不注入时组件内置文案走英文默认值（分页显示 "10/page"、空表格 "No Data"、日期面板英文月份），
  与企业后台的中文语境不一致。用 ElConfigProvider 包一层即可，无需全量注册 Element。
-->
<template>
  <el-config-provider :locale="zhCn">
    <router-view />
  </el-config-provider>
</template>

<script setup>
import zhCn from 'element-plus/es/locale/lang/zh-cn'
</script>
