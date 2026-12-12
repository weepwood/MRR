<script setup lang="ts">
import type { AuthRole } from '@/api/types'
import type { DialogDetail } from '@/ui/components/ActionDialog'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import apiUser from '@/api/modules/user'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrTooltip from '@/components/MrrTooltip/index.vue'
import { confirmDanger } from '@/composables/useDangerConfirm'
import { useUserStore } from '@/store/modules/user'
import { PERMISSION_DEFINITIONS, PERMISSION_HIERARCHY, resolvePermissions } from '@/utils/permission'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { compareGrants, directGrants as getDirectPerms, matchesPermission } from './draft'

defineOptions({ name: 'PermissionsPage' })

const permissionDefs = PERMISSION_DEFINITIONS
const roleGrid = ref<HTMLElement>()
const loading = ref(false)
const saving = ref(false)
const confirming = ref(false)
const userStore = useUserStore()
const pageSessionEpoch = userStore.sessionEpoch
let editGeneration = 0
let disposed = false
onBeforeUnmount(() => { disposed = true; editGeneration++ })
const loadError = ref('')
const roles = ref<AuthRole[]>([])
const editingCode = ref<string | null>(null)
const editVersion = ref<string | null>(null)
const editConflict = ref(false)
let editBaseline: AuthRole | null = null
const defMap = new Map(permissionDefs.map(def => [def.value, def]))
const editForm = reactive({
  name: '',
  description: '',
  permissions: [] as string[],
})

const categories = computed(() => [...new Set(permissionDefs.map(def => def.category))])
const sortedRoles = computed(() => [...roles.value]
  .sort((a, b) => (a.sortOrder ?? 99) - (b.sortOrder ?? 99)))
const editSearch = ref('')
const matrixSearch = ref('')
const filter = ref('全部')
const baselinePermissions = ref<string[]>([])
const diff = computed(() => compareGrants(baselinePermissions.value, editForm.permissions))
const locked = computed(() => saving.value || confirming.value || editConflict.value)
const matrixRows = computed(() => permissionDefs.filter(def => matchesPermission(def, matrixSearch.value)))
const legacy = computed(() => diff.value.direct.filter(key => !defMap.has(key)))
const groups = computed(() => {
  const { current, direct, changed } = diff.value
  const rows = permissionDefs.filter(def => matchesPermission(def, editSearch.value)
    && (filter.value === '全部' || (filter.value === '已变更' ? changed.has(def.value) : current.has(def.value) === (filter.value === '已授权'))))
    .map(def => ({
      ...def,
      sources: direct.filter(key => key !== def.value && PERMISSION_HIERARCHY[key]?.includes(def.value)).map(permLabel),
    }))
  return categories.value.map(category => ({ category, items: rows.filter(row => row.category === category) }))
    .filter(group => group.items.length)
})

function splitPermissions(raw: string | undefined): string[] {
  return raw?.split(',').map(item => item.trim()).filter(Boolean) ?? []
}

function isAdminRole(code: string | undefined): boolean {
  return String(code || '').toUpperCase() === 'ADMIN'
}

function getAllChildren(value: string): string[] {
  const def = defMap.get(value)
  if (!def) {
    return []
  }
  return [...new Set(def.children.flatMap(child => [child, ...getAllChildren(child)]))]
}

function collapsePermissions(perms: string[]): string[] {
  return getDirectPerms([...new Set(perms)])
}

function permsByCategory(perms: string[]) {
  return categories.value
    .map(category => [category, permissionDefs.filter(def =>
      def.category === category && perms.includes(def.value),
    )] as const)
    .filter(([, defs]) => defs.length > 0)
}

const stateLabels = { direct: '直接授权', inherited: '继承获得', none: '无权限' } as const
const matrixRoles = computed(() => sortedRoles.value.map((role) => {
  const direct = new Set(viewDirectPermsFor(role))
  const effective = new Set(resolvePermissions([...direct]))
  const states: Record<string, keyof typeof stateLabels> = {}
  for (const { value } of permissionDefs) {
    states[value] = direct.has(value) ? 'direct' : effective.has(value) ? 'inherited' : 'none'
  }
  return { role, states }
}))

function resolvedPermCount(perms: string[]): number {
  return resolvePermissions(perms).length
}

function rolePermCount(role: AuthRole): number {
  if (isAdminRole(role.code)) {
    return permissionDefs.length
  }
  return resolvedPermCount(splitPermissions(role.permissions))
}

function viewDirectPermsFor(role: AuthRole): string[] {
  return isAdminRole(role.code)
    ? permissionDefs.map(def => def.value)
    : getDirectPerms(splitPermissions(role.permissions))
}

function permLabel(value: string): string {
  return defMap.get(value)?.shortLabel ?? value
}

function startEdit(role: AuthRole) {
  if (editingCode.value || !role.code || isAdminRole(role.code) || saving.value || confirming.value || userStore.sessionEpoch !== pageSessionEpoch) { return }
  if (!role.editVersion) { ElMessage.error('缺少角色编辑版本，请刷新页面后重试'); return }
  editGeneration++
  editVersion.value = role.editVersion
  editBaseline = { ...role }
  editConflict.value = false
  editingCode.value = role.code ?? null
  editForm.name = role.name ?? ''
  editForm.description = role.description ?? ''
  baselinePermissions.value = splitPermissions(role.permissions)
  resetPermissions()
  void nextTick(() => {
    roleGrid.value?.querySelector<HTMLInputElement>('.editor-tools input')?.focus({ preventScroll: true })
  })
}

function cancelEdit() {
  if (saving.value) { return }
  const code = editingCode.value
  editGeneration++
  editingCode.value = null
  editVersion.value = null
  editBaseline = null
  editConflict.value = false
  void nextTick(() => {
    const buttons = roleGrid.value?.querySelectorAll<HTMLButtonElement>('[data-edit-role]')
    Array.from(buttons ?? []).find(button => button.dataset.editRole === code)?.focus({ preventScroll: true })
  })
}

function resetPermissions() {
  if (locked.value) { return }
  editSearch.value = ''
  filter.value = '全部'
  editForm.permissions = [...baselinePermissions.value]
}

function togglePermission(key: string) {
  if (locked.value || !editingCode.value || !defMap.has(key)) { return }
  if (diff.value.direct.includes(key)) {
    const removed = new Set([key, ...getAllChildren(key)])
    editForm.permissions = editForm.permissions.filter(item => !removed.has(item))
  }
  else if (!diff.value.current.has(key)) {
    editForm.permissions.push(key)
  }
}

async function saveEdit(code: string) {
  if (saving.value || confirming.value || editConflict.value || !editVersion.value || disposed || editingCode.value !== code || !userStore.isSessionVerified || userStore.sessionEpoch !== pageSessionEpoch) { return }
  const role = editBaseline
  if (!role || role.code !== code || isAdminRole(code)) { return }
  const expectedVersion = editVersion.value
  const generation = editGeneration
  const sessionEpoch = userStore.sessionEpoch
  const snapshot = { name: editForm.name, description: editForm.description, permissions: [...editForm.permissions] }
  const permissions = collapsePermissions(snapshot.permissions)
  const current = () => !disposed && userStore.isSessionVerified && userStore.sessionEpoch === sessionEpoch
    && editGeneration === generation && editingCode.value === code && editVersion.value === expectedVersion
  const unchanged = () => snapshot.name === editForm.name && snapshot.description === editForm.description
    && JSON.stringify(snapshot.permissions) === JSON.stringify(editForm.permissions)
  const details: DialogDetail[] = []
  if (snapshot.name !== (role.name ?? '')) {
    details.push({ label: '角色名称', before: role.name || '（未命名）', after: snapshot.name || '（未命名）' })
  }
  if (snapshot.description !== (role.description ?? '')) {
    details.push({ label: '描述', before: role.description || '（无）', after: snapshot.description || '（无）' })
  }
  details.push({
    label: '权限数量',
    before: `${rolePermCount(role)} 项`,
    after: `${resolvedPermCount(permissions)} 项`,
  })
  const changes = compareGrants(splitPermissions(role.permissions), permissions)
  if (changes.granted.length) { details.push({ label: '新增直接权限', after: changes.granted.map(permLabel).join('、') }) }
  if (changes.revoked.length) {
    details.push({
      label: '取消直接授权',
      before: changes.revoked.map(permLabel).join('、'),
      after: changes.revoked.map(key => permLabel(key) + (changes.current.has(key) ? '（转为继承）' : '（已移除）')).join('、'),
    })
  }
  if (changes.added.length) { details.push({ label: '实际新增', after: changes.added.map(permLabel).join('、') }) }
  if (changes.removed.length) { details.push({ label: '实际失去', before: changes.removed.map(permLabel).join('、'), after: '不再拥有' }) }
  confirming.value = true
  try {
    const confirmed = await confirmDanger(
      `保存后将更新角色「${snapshot.name || role.name || code}」的权限，客户端可能需要重新登录或刷新权限信息。`,
      '确认保存权限变更',
      { confirmButtonText: '确认保存', details, detailsCaption: `共 ${details.length} 项关键变更` },
    )
    if (!confirmed || !current() || !unchanged()) { return }
    saving.value = true
    await apiUser.updateRole(code, {
      expectedVersion,
      name: snapshot.name || undefined,
      description: snapshot.description,
      permissions: permissions.join(','),
    })
    if (!current()) { return }
    ElMessage.success('角色更新成功')
    editingCode.value = null
    editVersion.value = null
    editBaseline = null
    await loadPermissions()
  }
  catch (error: unknown) {
    if (current()) {
      const failure = error as { response?: { status?: number }, code?: number | string, status?: number | string }
      editConflict.value = Number(failure?.response?.status ?? failure?.code ?? failure?.status) === 409
      ElMessage.error(getRequestErrorMessage(error))
    }
  }
  finally {
    confirming.value = false
    saving.value = false
  }
}

async function reloadRoleEdit() {
  if (saving.value || confirming.value || disposed || userStore.sessionEpoch !== pageSessionEpoch) { return }
  cancelEdit()
  await loadPermissions()
}

async function loadPermissions() {
  if (disposed || userStore.sessionEpoch !== pageSessionEpoch) { return }
  loading.value = true
  loadError.value = ''
  try {
    const response = await apiUser.getRoles()
    if (disposed || userStore.sessionEpoch !== pageSessionEpoch) { return }
    roles.value = Array.isArray((response as { data?: AuthRole[] }).data)
      ? (response as { data: AuthRole[] }).data
      : []
  }
  catch (error: unknown) {
    if (disposed || userStore.sessionEpoch !== pageSessionEpoch) { return }
    const message = (error as { message?: string })?.message || '角色列表加载失败'
    loadError.value = message
    // 已有角色时（如保存后刷新失败）保留旧列表，仍用轻提示告知。
    if (roles.value.length) {
      ElMessage.error(message)
    }
  }
  finally {
    loading.value = false
  }
}

onMounted(loadPermissions)
</script>

<template>
  <MrrPageShell class="permissions-page">
    <MrrPageHeader
      title="权限管理"
      description="按业务范围分配查看、编辑、输出和系统管理权限。修改保存后，用户重新登录生效。"
    >
      <template #badge>
        <MrrInfoTip label="权限继承说明" content="上级权限会自动继承下级权限；系统查看只能读取设置和监控，不能修改设置或执行维护任务。" />
      </template>
    </MrrPageHeader>

    <!-- 加载失败与“确实没有角色”必须区分，见 DESIGN.md §5.1。 -->
    <AppError v-if="!loading && loadError && !sortedRoles.length" :message="loadError" @retry="loadPermissions" />
    <AppEmpty v-else-if="!loading && !sortedRoles.length" icon="i-lucide:shield" description="暂无角色数据" />
    <!-- 首次加载用骨架屏；保存后刷新仍保留已有角色，只叠加 v-loading。 -->
    <AppLoading v-else-if="loading && !sortedRoles.length" type="card" :cols="3" />

    <div v-else v-loading="loading" class="permission-views">
      <section class="permission-section" aria-labelledby="permission-roles-title">
        <!-- 角色卡与权限矩阵此前都没有分区标题，两大块内容直接堆叠，读者要靠内容猜「这一块是什么」。 -->
        <div class="permission-section__head">
          <h2 id="permission-roles-title">
            角色
          </h2>
          <span class="permission-section__count">{{ sortedRoles.length }} 个角色</span>
        </div>
        <div ref="roleGrid" class="roles-grid">
          <MrrSectionCard
            v-for="role in sortedRoles"
            :key="role.code"
            class="role-card"
            :class="{ admin: isAdminRole(role.code), editing: editingCode === role.code }"
          >
            <template v-if="editingCode !== role.code">
              <div class="role-header">
                <div>
                  <div class="role-name-row">
                    <strong>{{ role.name || role.code }}</strong>
                    <span class="permission-count">{{ rolePermCount(role) }} 项权限</span>
                    <el-tag size="small" effect="plain">
                      {{ role.code }}
                    </el-tag>
                    <!-- 只有管理员角色需要解释「为什么没有编辑按钮」，其余角色卡上的同一提示是噪音。 -->
                    <MrrInfoTip v-if="isAdminRole(role.code)" label="管理员权限说明" placement="top" content="管理员自动拥有全部权限，不可修改。" />
                  </div>
                </div>
                <el-button v-if="!isAdminRole(role.code)" :data-edit-role="role.code" :disabled="!!editingCode" type="primary" link @click="startEdit(role)">
                  编辑
                </el-button>
              </div>
              <p v-if="role.description" class="role-description">
                {{ role.description }}
              </p>
              <div class="permission-groups">
                <section v-for="[category, defs] in permsByCategory(viewDirectPermsFor(role))" :key="category">
                  <span class="category-label">{{ category }}</span>
                  <div class="permission-tags">
                    <MrrTooltip
                      v-for="def in defs"
                      :key="def.value"
                      :content="def.label + (def.children.length ? `；继承 ${getAllChildren(def.value).map(permLabel).join('、')}` : '')"
                    >
                      <el-tag tabindex="0" size="small" :type="def.children.length ? 'primary' : 'info'">
                        {{ def.shortLabel }}
                      </el-tag>
                    </MrrTooltip>
                  </div>
                </section>
              </div>
            </template>

            <template v-else>
              <div class="role-edit-form">
                <div class="role-header">
                  <strong>编辑角色 · {{ role.name || role.code }}</strong>
                  <el-tag effect="plain">
                    {{ role.code }}
                  </el-tag>
                </div>
                <div class="editor-fields">
                  <label>角色名称<el-input v-model="editForm.name" :disabled="locked" placeholder="角色名称" /></label>
                  <label>角色描述<el-input v-model="editForm.description" :disabled="locked" placeholder="角色描述" /></label>
                </div>
                <div class="editor-tools">
                  <el-input v-model="editSearch" clearable aria-label="搜索编辑权限" placeholder="搜索权限、业务组或代码" />
                  <el-radio-group v-model="filter" aria-label="筛选权限">
                    <el-radio-button v-for="item in ['全部', '已授权', '未授权', '已变更']" :key="item" :value="item">
                      {{ item }}
                    </el-radio-button>
                  </el-radio-group>
                </div>
                <div class="editor-list">
                  <section v-for="group in groups" :key="group.category">
                    <h3 class="category-label">
                      {{ group.category }}
                    </h3>
                    <div class="editor-items">
                      <label v-for="item in group.items" :key="item.value" class="editor-item" :class="{ selected: diff.direct.includes(item.value), inherited: item.sources.length }">
                        <input
                          type="checkbox" :aria-label="item.shortLabel"
                          :checked="diff.current.has(item.value)" :disabled="locked || !!item.sources.length"
                          @change="togglePermission(item.value)"
                        >
                        <span>
                          <strong>{{ item.shortLabel }}</strong>
                          <small v-if="item.sources.length">继承自 {{ item.sources.join('、') }}</small>
                          <small v-else-if="item.children.length">包含 {{ getAllChildren(item.value).map(permLabel).join('、') }}</small>
                          <small v-else>{{ item.label }}</small>
                        </span>
                      </label>
                    </div>
                  </section>
                  <AppEmpty v-if="!groups.length" description="没有符合条件的权限" />
                </div>
                <div class="editor-summary" role="status">
                  <strong>生效 {{ diff.current.size }} 项 · 直接 {{ diff.direct.length }} · 继承 {{ diff.current.size - diff.direct.length }}</strong>
                  <span v-if="diff.added.length">实际新增：{{ diff.added.map(permLabel).join('、') }}</span>
                  <span v-if="diff.removed.length">实际失去：{{ diff.removed.map(permLabel).join('、') }}</span>
                  <span v-if="diff.revoked.some(key => diff.current.has(key))">转为继承：{{ diff.revoked.filter(key => diff.current.has(key)).map(permLabel).join('、') }}</span>
                  <span v-if="legacy.length">目录外代码（保留）：{{ legacy.join('、') }}</span>
                </div>
                <div class="edit-actions">
                  <el-button link :disabled="locked || !diff.changed.size" @click="resetPermissions">
                    重置权限
                  </el-button>
                  <el-button v-if="editConflict" size="small" :disabled="saving || confirming" @click="reloadRoleEdit">
                    放弃修改并刷新
                  </el-button>
                  <el-button size="small" @click="cancelEdit">
                    取消
                  </el-button>
                  <el-button size="small" type="primary" :loading="saving" :disabled="confirming || editConflict" @click="saveEdit(role.code!)">
                    保存
                  </el-button>
                </div>
              </div>
            </template>
          </MrrSectionCard>
        </div>
      </section>

      <section class="permission-section">
        <MrrSectionCard
          class="matrix-card"
          title="权限矩阵"
          description="逐项对照各角色的直接授权与继承权限"
          icon="i-lucide:grid-3x3"
        >
          <!-- 图例放进卡头：读表前先知道符号含义，不必滚到表格底部。 -->
          <template #actions>
            <div class="matrix-legend" aria-label="图例">
              <span><i class="legend direct" />直接授权</span>
              <span><i class="legend inherited" />继承获得</span>
              <span><i class="legend none" />无权限</span>
            </div>
          </template>
          <div class="editor-tools">
            <el-input v-model="matrixSearch" clearable aria-label="搜索权限矩阵" placeholder="按业务组、权限或代码查找" />
            <span class="category-label">{{ matrixRows.length }} / {{ permissionDefs.length }} 项 · {{ editingCode ? '仅显示已保存权限' : '按业务分组' }}</span>
          </div>
          <el-table :data="matrixRows" stripe border empty-text="没有匹配的权限">
            <el-table-column label="权限" min-width="230" fixed>
              <template #default="{ row }">
                <div class="matrix-permission">
                  <strong>{{ row.shortLabel }}</strong>
                  <span>{{ row.category }} · {{ row.value }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              v-for="{ role, states } in matrixRoles"
              :key="role.code"
              :label="role.name || role.code!"
              min-width="120"
              align="center"
            >
              <template #default="{ row }">
                <span
                  class="matrix-dot"
                  role="img"
                  :aria-label="stateLabels[states[row.value]]"
                  :class="states[row.value]"
                  :title="stateLabels[states[row.value]]"
                >
                  <span v-if="states[row.value] === 'direct'">✓</span>
                  <span v-else-if="states[row.value] === 'inherited'">•</span>
                </span>
              </template>
            </el-table-column>
          </el-table>
        </MrrSectionCard>
      </section>
    </div>
  </MrrPageShell>
</template>

<style scoped>
.role-header,
.role-name-row,
.permission-tags,
.matrix-legend,
.matrix-legend span { display: flex; align-items: center; }

.role-name-row,
.permission-tags,
.matrix-legend { gap: var(--mrr-space-2); }

.permission-views { display: grid; gap: var(--mrr-space-6); min-width: 0; }

.permission-section { display: grid; gap: var(--mrr-space-3); min-width: 0; }

.permission-section__head { display: flex; gap: var(--mrr-space-2); align-items: baseline; }

.permission-section__head h2 { margin: 0; font-size: var(--mrr-font-size-md); font-weight: 650; line-height: 1.4; color: var(--text-primary); }

.permission-section__count { font-size: var(--mrr-font-size-xs); font-variant-numeric: tabular-nums; color: var(--text-secondary); }

.roles-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); align-items: start; }

.role-card { align-self: start; min-width: 0; overflow-wrap: anywhere; }

.role-card :deep(.el-card__body) { display: grid; gap: var(--mrr-space-3); align-content: start; }

.mrr-section-card.role-card.admin { grid-column: 1 / -1; border-color: var(--mrr-tone-primary-border); }

.role-card.admin .permission-groups { grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); }

.permission-groups section { align-content: start; min-width: 0; }

.role-edit-form { display: grid; gap: var(--mrr-space-4); }

.role-header { gap: var(--mrr-space-3); align-items: flex-start; justify-content: space-between; }

.role-name-row strong { font-size: var(--mrr-font-size-md); font-weight: 650; line-height: 1.4; color: var(--text-primary); }

.role-name-row { flex-wrap: wrap; }

.permission-count,
.category-label,
.matrix-permission span { font-size: var(--mrr-font-size-xs); color: var(--mrr-muted-foreground); }

.permission-count { display: inline-flex; padding: 2px 8px; line-height: 1.4; background: var(--surface-alt); border-radius: var(--mrr-radius-pill); }

.role-description { margin: 0; font-size: var(--mrr-font-size-sm); line-height: 1.6; color: var(--text-secondary); }

.permission-groups { display: grid; gap: var(--mrr-space-2); }

.role-card:not(.admin) .permission-groups section { grid-template-columns: 5em minmax(0, 1fr); align-items: baseline; }

.permission-groups section,
.editor-summary { display: grid; gap: 6px; }

.matrix-permission { display: grid; gap: 0; line-height: 1.45; overflow-wrap: anywhere; }

.permission-groups section { padding-top: var(--mrr-space-3); border-top: 1px solid var(--divider); }

.permission-tags { flex-wrap: wrap; }

.category-label { font-weight: 600; color: var(--text-secondary); letter-spacing: 0.04em; }

.role-card.editing { grid-column: 1 / -1; border-color: var(--mrr-tone-primary-border); }

.editor-fields { display: grid; grid-template-columns: 1fr 2fr; gap: var(--mrr-space-3); }

.editor-items { display: grid; grid-template-columns: repeat(auto-fill, minmax(min(100%, 240px), 1fr)); gap: var(--mrr-space-2); }

.editor-fields label,
.editor-item span { display: grid; gap: var(--mrr-space-1); min-width: 0; font-size: var(--mrr-font-size-sm); }

.editor-tools { display: flex; flex-wrap: wrap; gap: var(--mrr-space-3); align-items: center; justify-content: space-between; }

.editor-tools :deep(.el-input) { flex: 1 1 200px; max-width: 360px; }

.matrix-card .editor-tools { margin-bottom: var(--mrr-space-3); }

.editor-list { display: grid; gap: var(--mrr-space-4); max-height: 44vh; padding: var(--mrr-space-1); overflow-y: auto; }

.editor-list h3 { margin: 0 0 var(--mrr-space-2); }

.editor-item { display: flex; gap: var(--mrr-space-2); align-items: center; padding: var(--mrr-space-3); cursor: pointer; border: 1px solid var(--divider); border-radius: var(--mrr-radius-md); }

.editor-item.inherited { cursor: default; background: var(--surface-alt); }

.editor-item:not(.inherited):hover { border-color: var(--mrr-tone-primary-border); }

.editor-item.selected { background: hsl(var(--primary) / 6%); border-color: var(--mrr-tone-primary-border); }

.editor-item input { flex: none; width: 16px; height: 16px; margin: 0; accent-color: hsl(var(--primary)); }

.editor-item small { font-size: var(--mrr-font-size-xs); color: var(--text-secondary); }

.editor-summary { font-size: var(--mrr-font-size-sm); overflow-wrap: anywhere; }

.edit-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  justify-content: flex-end;
  padding-top: var(--mrr-space-3);
  border-top: 1px solid var(--divider);
}

.edit-actions :deep(.el-button + .el-button) { margin-left: 0; }

.edit-actions :deep(.el-button:first-child) { margin-right: auto; }

.matrix-card { min-width: 0; --mrr-table-row-height: 34px; }

.matrix-card :deep(.el-card__body) { overflow-x: auto; }

.matrix-card :deep(.el-table),
.matrix-card :deep(.el-table__inner-wrapper) { border-radius: var(--mrr-radius-md); }

.matrix-card :deep(.el-table) {
  box-sizing: border-box;
  border-block: 1px solid var(--mrr-border);
}

.matrix-card :deep(.el-table--border > .el-table__inner-wrapper::before),
.matrix-card :deep(.el-table--border > .el-table__inner-wrapper::after) { display: none; }

.matrix-card :deep(.el-table__body-wrapper tr:last-child > td.el-table__cell),
.matrix-card :deep(.el-table__fixed-body-wrapper tr:last-child > td.el-table__cell) { border-bottom: 0; }

.matrix-card :deep(.el-table td.el-table__cell) { padding-block: var(--mrr-space-1); }

.matrix-dot { display: inline-flex; align-items: center; justify-content: center; width: 22px; height: 22px; border-radius: var(--mrr-radius-md); }

.matrix-dot.direct { color: hsl(var(--primary)); background: hsl(var(--primary) / 10%); }

.matrix-dot.inherited { color: var(--text-tertiary); background: var(--surface-alt); }

.matrix-legend { flex-wrap: wrap; column-gap: var(--mrr-space-3); }

.matrix-legend span { gap: 5px; font-size: var(--mrr-font-size-xs); color: var(--text-secondary); }

.legend { width: 13px; height: 13px; border: 1px solid var(--divider); border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px)); }

.legend.direct { background: hsl(var(--primary) / 15%); border-color: hsl(var(--primary) / 30%); }

.legend.inherited { background: var(--surface-alt); }

.legend.none { background: transparent; }

@media (max-width: 760px) {
  .roles-grid,
  .editor-fields { grid-template-columns: 1fr; }
}
</style>
