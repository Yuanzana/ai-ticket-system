<!--
  角色权限（第二阶段）。
  左侧选角色，右侧按模块分组勾选权限点，保存即覆盖授权。
  admin 角色不可改（它隐式拥有全部权限），界面上直接禁用并说明原因。
-->
<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2 class="page-head__title">角色权限</h2>
        <p class="page-head__desc">按角色授权权限点；新增的管理端接口由权限点控制，既有接口的角色校验保持不变</p>
      </div>
    </div>

    <div class="rbac-body">
      <section class="panel panel--tight rbac-roles">
        <div class="panel__head">
          <h3 class="panel__title">角色</h3>
        </div>
        <ul class="role-list">
          <li
            v-for="r in roles"
            :key="r.role"
            :class="['role-item', { 'is-active': r.role === current }]"
            role="button"
            tabindex="0"
            @click="current = r.role"
            @keydown.enter.prevent="current = r.role"
          >
            <span>{{ roleLabel(r.role) }}</span>
            <span class="text-caption num">{{ r.permissions.length }} 项</span>
          </li>
        </ul>
      </section>

      <section class="panel">
        <div class="panel__head">
          <div>
            <h3 class="panel__title">{{ roleLabel(current) }} 的权限</h3>
            <p class="panel__desc">
              {{ current === 'admin' ? 'admin 隐式拥有全部权限，不可修改' : '勾选后保存即覆盖该角色的全部授权' }}
            </p>
          </div>
          <el-button
            type="primary"
            :disabled="current === 'admin'"
            :loading="saving"
            @click="onSave"
          >保存授权</el-button>
        </div>

        <div v-for="(items, module) in grouped" :key="module" class="perm-module">
          <div class="perm-module__title">{{ moduleLabel(module) }}</div>
          <el-checkbox-group v-model="checked" :disabled="current === 'admin'">
            <el-checkbox v-for="p in items" :key="p.code" :value="p.code">
              {{ p.name }}
              <span class="perm-code">{{ p.code }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </div>
      </section>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { listPermissions, listRoles, setRolePermissions } from '../api/rbac'

const roles = ref([])
const permissions = ref([])
const current = ref('employee')
const checked = ref([])
const saving = ref(false)

const roleLabel = (r) => ({ admin: '管理员', employee: '普通员工' }[r] || r)
const moduleLabel = (m) => ({
  ticket: '工单', knowledge: '知识库', audit: '审计', rbac: '权限'
}[m] || m)

// 按模块分组，便于按业务域审阅
const grouped = computed(() => {
  const map = {}
  for (const p of permissions.value) {
    (map[p.module] = map[p.module] || []).push(p)
  }
  return map
})

const syncChecked = () => {
  const row = roles.value.find(r => r.role === current.value)
  checked.value = row ? [...row.permissions] : []
}

const load = async () => {
  try {
    const [perms, roleRows] = await Promise.all([listPermissions(), listRoles()])
    permissions.value = perms || []
    roles.value = roleRows || []
    if (!roles.value.some(r => r.role === current.value) && roles.value.length) {
      current.value = roles.value[0].role
    }
    syncChecked()
  } catch (e) {
    // 错误提示由拦截器处理（无 rbac:read 权限会 403）
  }
}

const onSave = async () => {
  saving.value = true
  try {
    await setRolePermissions(current.value, checked.value)
    ElMessage.success('授权已保存')
    await load()
  } catch (e) {
    // 错误提示由拦截器处理
  } finally {
    saving.value = false
  }
}

watch(current, syncChecked)
onMounted(load)
</script>

<style scoped>
.rbac-body {
  display: grid;
  grid-template-columns: 220px minmax(0, 1fr);
  gap: var(--spacing-lg);
  align-items: start;
}

.role-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.role-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--spacing-sm) var(--spacing-md);
  border-radius: var(--radius-control);
  cursor: pointer;
  font-size: var(--text-body);
  color: var(--text-secondary);
}

.role-item:hover {
  background: var(--fill-base);
}

.role-item.is-active {
  background: var(--color-info-bg);
  color: var(--color-primary);
  font-weight: 500;
}

.perm-module + .perm-module {
  margin-top: var(--spacing-lg);
  padding-top: var(--spacing-lg);
  border-top: 1px solid var(--border-split);
}

.perm-module__title {
  margin-bottom: var(--spacing-sm);
  font-size: var(--text-body);
  font-weight: 500;
  color: var(--text-primary);
}

.perm-code {
  margin-left: var(--spacing-xs);
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--text-tertiary);
}

@media (max-width: 900px) {
  .rbac-body {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
