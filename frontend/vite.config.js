import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// Element Plus 按需引入：
// 模板里用到的 El* 组件与 v-loading 等指令由插件自动导入并携带对应样式，
// 不再在 main.js 里全量注册，从而让未使用的组件被 tree-shaking 掉。
// 说明：ElMessage / ElMessageBox 属于函数式 API，插件不处理，
// 仍显式 import，样式在 main.js 中单独引入。
export default defineConfig({
  plugins: [
    vue(),
    Components({
      resolvers: [ElementPlusResolver()],
      dts: false
    })
  ],
  server: {
    port: 5173,
    // 开发环境 /api 前缀代理到后端，避免跨域与硬编码后端地址
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true
      }
    }
  },
  // 预览构建产物时同样需要 /api 代理，否则只能看静态页面、点不动任何接口
  preview: {
    port: 4173,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true
      }
    }
  }
})
