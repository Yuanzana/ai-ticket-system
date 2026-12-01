import { createApp } from 'vue'
// 样式重置 —— 最先引入，早于其他样式
import './reset.css'
// 设计令牌 + 基础版式层：所有页面只引用这里的变量，避免字面量颜色/间距扩散
import './styles/tokens.css'
import './styles/base.css'
import App from './App.vue'
import router from './router/index.js'
// ElMessage / ElMessageBox 是函数式 API，组件按需插件不会带出它们的样式，需显式引入
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'

const app = createApp(App)

app.use(router)
app.mount('#app')
