<!--
  登录页：左侧品牌说明 + 右侧登录表单（无渐变色块、无装饰插画）。

  企业后台上线页的职责是「让用户确认自己在正确的系统里」，不是品牌展示：
  - 左侧深色底 + 纯文字承载产品定位与能力清单，不用插画与渐变；
  - 右侧表单留白充足，标签顶对齐、必填星号、回车提交、错误就地提示；
  - 演示账号仅在开发构建显示，生产构建不出现任何凭据暗示。
-->
<template>
  <div class="login">
    <div class="login__panel">
      <!-- 左：产品信息 -->
      <aside class="brand">
        <div class="brand__mark">IT</div>
        <h1 class="brand__title">IT 运维智能工单</h1>
        <p class="brand__desc">提交故障 → AI 自动分类与建议 → 相似工单检索 → 处理闭环</p>
        <ul class="brand__list">
          <li>异步分析，提交即返回，不阻塞填报</li>
          <li>知识库语义检索，建议可追溯到来源</li>
          <li>管理员可对话查询监控与工单统计</li>
        </ul>
      </aside>

      <!-- 右：登录表单 -->
      <section class="form-side">
        <h2 class="form-side__title">账号登录</h2>
        <p class="form-side__desc">请使用公司域账号登录</p>

        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          class="login-form"
          @submit.prevent
        >
          <el-form-item label="账号" prop="username">
            <el-input
              v-model="form.username"
              size="large"
              placeholder="请输入账号"
              autocomplete="username"
              :disabled="loading"
              @keyup.enter="onLogin"
            />
          </el-form-item>
          <el-form-item label="密码" prop="password">
            <el-input
              v-model="form.password"
              type="password"
              size="large"
              show-password
              placeholder="请输入密码"
              autocomplete="current-password"
              :disabled="loading"
              @keyup.enter="onLogin"
            />
          </el-form-item>
          <el-button type="primary" class="login-form__submit" :loading="loading" @click="onLogin">
            登录
          </el-button>
        </el-form>

        <!-- 仅开发环境提示演示账号；生产构建不渲染 -->
        <p v-if="isDev" class="form-side__tip">
          演示账号：employee / 123456 · 管理员 admin / admin123
        </p>
      </section>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login } from '../api/user'

const router = useRouter()

// 仅开发环境预填演示账号，生产构建留空，避免暗示任何凭据
const isDev = import.meta.env.DEV
const formRef = ref(null)
const loading = ref(false)
const form = ref({
  username: isDev ? 'employee' : '',
  password: isDev ? '123456' : ''
})

// 必填校验交给 el-form：错误就地显示在输入框下方，不再弹全局提示
const rules = {
  username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

const onLogin = async () => {
  if (loading.value) {
    return
  }
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  loading.value = true
  try {
    const user = await login(form.value)
    localStorage.setItem('ticket_user', JSON.stringify(user))
    localStorage.setItem('ticket_token', user.token)
    ElMessage.success('登录成功')
    router.push('/ticket/list')
  } catch (e) {
    // 错误提示由拦截器统一处理
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100vh;
  padding: var(--spacing-xl);
  background: var(--bg-layout);
}

.login__panel {
  display: grid;
  /* 左栏可压缩到 280，右栏吃剩余宽度：窄窗口下不会横向溢出 */
  grid-template-columns: minmax(280px, 360px) minmax(320px, 440px);
  width: 800px;
  max-width: 100%;
  overflow: hidden;
  background: var(--bg-container);
  border: 1px solid var(--border-split);
  border-radius: var(--radius-card);
  box-shadow: var(--shadow-card);
}

/* ---------- 左：品牌信息（深色底，纯文字） ---------- */
.brand {
  display: flex;
  flex-direction: column;
  padding: var(--spacing-2xl);
  background: #0b1f3a;
  color: rgba(255, 255, 255, 0.85);
}

.brand__mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  margin-bottom: var(--spacing-xl);
  border-radius: var(--radius-control);
  background: var(--color-primary);
  color: #fff;
  font-size: var(--text-caption);
  font-weight: 600;
  letter-spacing: 0.5px;
}

.brand__title {
  margin: 0 0 var(--spacing-sm);
  font-size: var(--text-title);
  font-weight: 600;
  line-height: var(--leading-title);
  color: #fff;
}

.brand__desc {
  margin: 0 0 var(--spacing-xl);
  font-size: var(--text-caption);
  line-height: 1.7;
  color: rgba(255, 255, 255, 0.55);
}

.brand__list {
  margin: 0;
  padding: 0;
  list-style: none;
  font-size: var(--text-caption);
  line-height: 1.9;
  color: rgba(255, 255, 255, 0.65);
}

.brand__list li {
  position: relative;
  padding-left: var(--spacing-md);
}

.brand__list li::before {
  content: '';
  position: absolute;
  left: 0;
  top: 10px;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.35);
}

/* ---------- 右：表单 ---------- */
.form-side {
  padding: var(--spacing-2xl);
}

.form-side__title {
  margin: 0;
  font-size: var(--text-title);
  font-weight: 600;
  line-height: var(--leading-title);
  color: var(--text-primary);
}

.form-side__desc {
  margin: var(--spacing-xs) 0 var(--spacing-xl);
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.login-form :deep(.el-form-item) {
  margin-bottom: var(--spacing-lg);
}

.login-form :deep(.el-form-item__label) {
  padding-bottom: var(--spacing-xs);
  color: var(--text-secondary);
}

.login-form__submit {
  width: 100%;
  height: 40px;
  margin-top: var(--spacing-sm);
}

.form-side__tip {
  margin: var(--spacing-lg) 0 0;
  font-size: var(--text-caption);
  line-height: 1.6;
  color: var(--text-tertiary);
}

@media (max-width: 680px) {
  .login__panel {
    grid-template-columns: 1fr;
  }

  .brand {
    display: none;
  }
}
</style>
