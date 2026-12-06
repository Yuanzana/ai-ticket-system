<!--
  登录页：左侧品牌说明 + 右侧登录表单（无渐变色块、无装饰插画）。

  企业后台上线页的职责是「让用户确认自己在正确的系统里」，不是品牌展示：
  - 左侧深色底 + 纯文字承载产品定位与能力清单，不用插画与渐变；
  - 右侧表单留白充足，标签顶对齐、必填星号、回车提交、错误就地提示；
  - 演示账号以可点击列表展示，点击仅填充表单，不改变校验与提交逻辑。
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

        <!-- 演示账号：点击仅填充上方表单，不自动提交 -->
        <section class="demo-accounts" aria-label="演示账号列表">
          <div class="demo-accounts__header">
            <span>演示账号</span>
            <span class="demo-accounts__hint">点击即可填入</span>
          </div>
          <button
            v-for="account in demoAccounts"
            :key="account.username"
            type="button"
            class="demo-account"
            :disabled="loading"
            @click="fillDemoAccount(account)"
          >
            <span class="demo-account__main">
              <span class="demo-account__name">{{ account.username }}</span>
              <span class="demo-account__password">密码：{{ account.password }}</span>
            </span>
            <span class="demo-account__role">{{ account.roleLabel }}</span>
          </button>
        </section>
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

const demoAccounts = [
  { username: 'employee', password: '123456', roleLabel: '员工' },
  { username: 'employee2', password: '123456', roleLabel: '员工' },
  { username: 'admin', password: 'admin123', roleLabel: '管理员' }
]

// 只填充表单并清除旧校验提示，登录仍由用户点击上方按钮触发。
const fillDemoAccount = (account) => {
  form.value.username = account.username
  form.value.password = account.password
  formRef.value?.clearValidate(['username', 'password'])
}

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
  min-height: 100vh;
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

.demo-accounts {
  margin-top: var(--spacing-xl);
  padding-top: var(--spacing-lg);
  border-top: 1px solid var(--border-split);
}

.demo-accounts__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--spacing-sm);
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.demo-accounts__hint {
  color: var(--text-tertiary);
}

.demo-account {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  margin-top: var(--spacing-sm);
  padding: 10px 12px;
  border: 1px solid var(--border-split);
  border-radius: var(--radius-control);
  background: var(--bg-container);
  color: var(--text-primary);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.2s, background-color 0.2s;
}

.demo-account:hover:not(:disabled) {
  border-color: var(--color-primary);
  background: var(--color-info-bg);
}

.demo-account:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

.demo-account__main {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.demo-account__name {
  font-size: var(--text-body);
  font-weight: 600;
}

.demo-account__password {
  font-size: var(--text-caption);
  color: var(--text-secondary);
}

.demo-account__role {
  flex-shrink: 0;
  margin-left: var(--spacing-sm);
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--color-info-bg);
  color: var(--color-primary);
  font-size: var(--text-caption);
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
