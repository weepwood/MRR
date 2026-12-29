<script setup lang="ts">
import type { AuthRole } from '@/api/types'
import type { DialogDetail } from '@/ui/components/ActionDialog'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import apiUser from '@/api/modules/user'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTooltip from '@/components/MrrTooltip/index.vue'
import { confirmDanger } from '@/composables/useDangerConfirm'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { useUserStore } from '@/store/modules/user'
import { PERMISSION_DEFINITIONS, PERMISSION_HIERARCHY, resolvePermissions } from '@/utils/permission'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { compareGrants, directGrants as getDirectPerms, matchesPermission } from './draft'

defineOptions({ name: 'PermissionsPage' })

const permissionDefs = PERMISSION_DEFINITIONS
const adminExpanded = ref(false)
const roleGrid = ref<HTMLElement>()
const roleGridWidth = useLayoutWidth(roleGrid)
const editorBody = ref<HTMLElement>()
const editorReview = ref<HTMLElement>()
let editFocusCode: string | null = null
const loading = ref(false)
const saving = ref(false)
const confirming = ref(false)
const userStore = useUserStore()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.isSessionVerified && userStore.sessionEpoch === pageSessionEpoch && hasPermission('role:read'))
const canEdit = computed(() => canRead.value && hasPermission('role:manage'))
let loadGeneration = 0
let editGeneration = 0
let disposed = false
onBeforeUnmount(() => { disposed = true; editGeneration++ })
const loadError = ref('')
const roles = ref<AuthRole[]>([])
const editingCode = ref<string | null>(null)
const editVersion = ref<string | null>(null)
const editConflict = ref(false)
let editBaseline: AuthRole | null = null
watch(canEdit, (allowed) => {
  if (!allowed) {
    clearEdit()
  }
}, { flush: 'sync' })
watch(canRead, (allowed) => {
  if (allowed) { void loadPermissions(); return }
  loadGeneration++
  loading.value = false
  roles.value = []
  loadError.value = ''
}, { flush: 'sync' })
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
const inheritedTransitions = computed(() => diff.value.revoked.filter(key => diff.value.current.has(key)))

function focusReview() {
  editorReview.value?.focus({ preventScroll: true })
  editorReview.value?.scrollIntoView({ block: 'nearest' })
}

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
const visiblePermissionCount = computed(() => groups.value.reduce((sum, group) => sum + group.items.length, 0))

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
  if (!canEdit.value || !userStore.sharedSessionIsCurrent() || loading.value || loadError.value || editingCode.value || !role.code || isAdminRole(role.code) || saving.value || confirming.value || userStore.sessionEpoch !== pageSessionEpoch) { return }
  if (!role.editVersion || !/^[0-9a-f]{64}$/.test(role.editVersion)) { ElMessage.error('角色编辑版本缺失或无效，请刷新页面后重试'); return }
  editGeneration++
  editVersion.value = role.editVersion
  editBaseline = { ...role }
  editConflict.value = false
  editingCode.value = role.code
  editFocusCode = role.code
  editForm.name = role.name ?? ''
  editForm.description = role.description ?? ''
  baselinePermissions.value = splitPermissions(role.permissions)
  resetPermissions()
}

function focusPermissionSearch() {
  const body = editorBody.value
  if (!body || body.contains(document.activeElement)) { return }
  body.querySelector<HTMLInputElement>('.editor-tools input')?.focus({ preventScroll: true })
}

function restoreEditFocus() {
  const code = editFocusCode
  editFocusCode = null
  if (!code || editingCode.value) { return }
  void nextTick(() => {
    const buttons = roleGrid.value?.querySelectorAll<HTMLButtonElement>('[data-edit-role]')
    Array.from(buttons ?? []).find(button => button.dataset.editRole === code)?.focus({ preventScroll: true })
  })
}

function cancelEdit() {
  if (saving.value) { return }
  clearEdit()
}

function clearEdit() {
  editGeneration++
  editingCode.value = null
  editVersion.value = null
  editBaseline = null
  editConflict.value = false
  editForm.name = ''
  editForm.description = ''
  editForm.permissions = []
  baselinePermissions.value = []
  editSearch.value = ''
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

function requireRoleRefresh(message: string) {
  editConflict.value = true
  loadGeneration++
  loading.value = false
  roles.value = []
  loadError.value = message
  ElMessage.error(message)
}

async function saveEdit(code: string) {
  if (!canEdit.value || !userStore.sharedSessionIsCurrent() || saving.value || confirming.value || editConflict.value || !editVersion.value || disposed || editingCode.value !== code || !userStore.isSessionVerified || userStore.sessionEpoch !== pageSessionEpoch) { return }
  const role = editBaseline
  if (!role || role.code !== code || isAdminRole(code)) { return }
  if (!editForm.name.trim()) { ElMessage.error('角色名称不能为空'); return }
  const expectedVersion = editVersion.value
  const generation = editGeneration
  const sessionEpoch = userStore.sessionEpoch
  const snapshot = { name: editForm.name, description: editForm.description, permissions: [...editForm.permissions] }
  const permissions = collapsePermissions(snapshot.permissions)
  const current = () => canEdit.value && userStore.sharedSessionIsCurrent() && !disposed && userStore.isSessionVerified && userStore.sessionEpoch === sessionEpoch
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
    const response = await apiUser.updateRole(code, {
      expectedVersion,
      name: snapshot.name,
      description: snapshot.description,
      // Metadata edits must not remove stored grants that are also inherited.
      permissions: changes.changed.size ? permissions.join(',') : role.permissions ?? '',
    })
    if (!current()) { return }
    if (response?.data?.code !== code || !/^[0-9a-f]{64}$/.test(response.data.editVersion ?? '')) {
      requireRoleRefresh('未能确认角色保存结果，请刷新后核对')
      return
    }
    ElMessage.success('角色更新成功')
    clearEdit()
    await loadPermissions()
  }
  catch (error: unknown) {
    if (current()) {
      const failure = error as { response?: { status?: number }, code?: number | string, status?: number | string }
      const status = Number(failure?.response?.status ?? failure?.code ?? failure?.status)
      if (isSessionAccessDenied(error)) {
        clearEdit()
        roles.value = []
        loadError.value = getRequestErrorMessage(error)
      }
      else if (status === 409) {
        requireRoleRefresh('角色已被其他操作修改，请刷新后重新编辑')
      }
      else if (saving.value && (!status || status === 408 || status >= 500)) {
        requireRoleRefresh('未能确认角色保存结果，请刷新后核对')
      }
      else {
        ElMessage.error(getRequestErrorMessage(error))
      }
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
  if (disposed || !canRead.value || !userStore.sharedSessionIsCurrent()) { return }
  const request = ++loadGeneration
  const current = () => request === loadGeneration && !disposed && canRead.value && userStore.sharedSessionIsCurrent()
  loading.value = true
  loadError.value = ''
  try {
    const response = await apiUser.getRoles()
    if (!current()) { return }
    if (!Array.isArray(response?.data) || response.data.some(role => !role?.code)) {
      throw new Error('角色列表响应无效，请重试')
    }
    roles.value = response.data
  }
  catch (error: unknown) {
    if (!current()) { return }
    if (isSessionAccessDenied(error)) { clearEdit() }
    roles.value = []
    loadError.value = getRequestErrorMessage(error) || '角色列表加载失败'
  }
  finally {
    if (current()) { loading.value = false }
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
    <AppError v-if="!loading && loadError" :message="loadError" @retry="loadPermissions" />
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
          <span class="permission-section__count">{{ sortedRoles.length }} 个角色{{ canEdit ? '' : ' · 仅可查看权限' }}</span>
        </div>
        <div ref="roleGrid" class="roles-grid" :class="{ 'roles-grid--summary': !adminExpanded && roleGridWidth >= 1328 }">
          <MrrSectionCard
            v-for="role in sortedRoles"
            :key="role.code"
            class="role-card"
            :class="{ admin: isAdminRole(role.code) }"
          >
            <div class="role-header">
              <div>
                <div class="role-name-row">
                  <strong>{{ role.name || role.code }}</strong>
                  <span class="permission-count">{{ isAdminRole(role.code) ? '全部' : `直接 ${viewDirectPermsFor(role).length} · 含继承` }} {{ rolePermCount(role) }} 项</span>
                  <el-tag size="small" effect="plain">
                    {{ role.code }}
                  </el-tag>
                  <!-- 只有管理员角色需要解释「为什么没有编辑按钮」，其余角色卡上的同一提示是噪音。 -->
                  <MrrInfoTip v-if="isAdminRole(role.code)" label="管理员权限说明" placement="top" content="管理员自动拥有全部权限，不可修改。" />
                </div>
              </div>
              <el-button v-if="canEdit && !isAdminRole(role.code)" :data-edit-role="role.code" :disabled="!!editingCode" type="primary" link @click="startEdit(role)">
                编辑
              </el-button>
            </div>
            <p v-if="role.description" class="role-description">
              {{ role.description }}
            </p>
            <el-button v-if="isAdminRole(role.code)" class="role-expand-toggle" link type="primary" :aria-expanded="adminExpanded" @click="adminExpanded = !adminExpanded">
              {{ adminExpanded ? '收起权限明细' : '查看全部权限' }}
            </el-button>
            <p v-if="viewDirectPermsFor(role).some(code => !defMap.has(code))" class="unknown-permission">
              含未识别的历史权限，请核实后再编辑。原编码会保留。
            </p>
            <div v-if="!isAdminRole(role.code) || adminExpanded" class="permission-groups">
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
          </MrrSectionCard>
        </div>
      </section>

      <section class="permission-section">
        <MrrSectionCard
          class="matrix-card"
          title="权限矩阵"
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
            <el-input v-model="matrixSearch" clearable aria-label="搜索权限矩阵" placeholder="业务组、权限或代码">
              <template #prefix>
                <FaIcon name="i-lucide:search" aria-hidden="true" />
              </template>
            </el-input>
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
    <MrrDialog
      :model-value="!!editingCode"
      :title="`编辑角色 · ${editForm.name || editingCode || ''}`"
      :description="editingCode ? `角色代码：${editingCode}。修改先保留为草稿，确认后保存。` : undefined"
      width="1000px"
      sizing="detail"
      :closable="!saving && !confirming"
      :close-on-click-overlay="false"
      :close-on-press-escape="!saving && !confirming"
      @update:model-value="open => { if (!open && !confirming) cancelEdit() }"
      @opened="focusPermissionSearch"
      @closed="restoreEditFocus"
    >
      <div ref="editorBody" class="role-edit-form">
        <section class="permission-catalog" aria-labelledby="role-editor-permissions">
          <div class="editor-heading">
            <div>
              <h3 id="role-editor-permissions">
                权限选择
              </h3>
              <p>勾选直接授权；继承权限显示来源，不在这一行重复勾选。</p>
            </div>
            <el-button class="editor-review-jump" text size="small" @click="focusReview">
              核对变更
            </el-button>
          </div>
          <div class="editor-tools catalog-tools">
            <el-input v-model="editSearch" clearable aria-label="搜索编辑权限" placeholder="权限、业务组或代码">
              <template #prefix>
                <FaIcon name="i-lucide:search" aria-hidden="true" />
              </template>
            </el-input>
            <el-segmented v-model="filter" aria-label="筛选权限" :options="['全部', '已授权', '未授权', '已变更']" />
          </div>
          <p class="catalog-count">
            {{ visiblePermissionCount }} / {{ permissionDefs.length }} 项
          </p>
          <div class="editor-list">
            <section v-for="group in groups" :key="group.category" class="editor-category">
              <h4 class="editor-category-title">
                {{ group.category }}
                <span>{{ group.items.length }}</span>
              </h4>
              <div class="editor-items">
                <label v-for="item in group.items" :key="item.value" class="editor-item" :class="{ selected: diff.direct.includes(item.value), inherited: item.sources.length }">
                  <input
                    type="checkbox" :aria-label="item.shortLabel"
                    :checked="diff.current.has(item.value)" :disabled="locked || !!item.sources.length"
                    @change="togglePermission(item.value)"
                  >
                  <span class="editor-item-copy">
                    <strong>{{ item.shortLabel }}</strong>
                    <small v-if="item.sources.length">继承自 {{ item.sources.join('、') }}</small>
                    <small v-else-if="item.children.length">包含 {{ getAllChildren(item.value).map(permLabel).join('、') }}</small>
                    <small v-else>{{ item.label }}</small>
                  </span>
                  <MrrStatusTag v-if="item.sources.length" class="editor-permission-state" tone="neutral" label="继承" />
                  <MrrStatusTag v-else-if="diff.direct.includes(item.value)" class="editor-permission-state" tone="info" label="直接" />
                </label>
              </div>
            </section>
            <AppEmpty v-if="!groups.length" description="没有符合条件的权限" />
          </div>
        </section>

        <aside ref="editorReview" class="editor-review" tabindex="-1" aria-labelledby="role-editor-review">
          <section class="editor-metadata" aria-labelledby="role-editor-details">
            <h3 id="role-editor-details">
              角色信息
            </h3>
            <div class="editor-fields">
              <label>角色名称<el-input v-model="editForm.name" :disabled="locked" placeholder="角色名称" /></label>
              <label>角色描述<el-input v-model="editForm.description" :disabled="locked" placeholder="角色描述" /></label>
            </div>
          </section>
          <div class="editor-summary">
            <div class="editor-heading">
              <div>
                <h3 id="role-editor-review">
                  变更预览
                </h3>
                <p>对照已保存的实际权限。</p>
              </div>
            </div>
            <dl class="editor-totals" role="status">
              <div><dt>生效</dt><dd>{{ diff.current.size }}</dd></div>
              <div><dt>直接</dt><dd>{{ diff.direct.length }}</dd></div>
              <div><dt>继承</dt><dd>{{ diff.current.size - diff.direct.length }}</dd></div>
            </dl>
            <p v-if="!diff.changed.size" class="editor-review-note">
              暂无权限变更
            </p>
            <div v-if="diff.added.length" class="editor-change editor-change--added">
              <strong>实际新增 <span>{{ diff.added.length }}</span></strong>
              <ul>
                <li v-for="key in diff.added" :key="key">
                  {{ permLabel(key) }}
                </li>
              </ul>
            </div>
            <div v-if="diff.removed.length" class="editor-change editor-change--removed">
              <strong>实际失去 <span>{{ diff.removed.length }}</span></strong>
              <ul>
                <li v-for="key in diff.removed" :key="key">
                  {{ permLabel(key) }}
                </li>
              </ul>
            </div>
            <div v-if="inheritedTransitions.length" class="editor-change">
              <strong>转为继承 <span>{{ inheritedTransitions.length }}</span></strong>
              <ul>
                <li v-for="key in inheritedTransitions" :key="key">
                  {{ permLabel(key) }}
                </li>
              </ul>
            </div>
            <p v-if="legacy.length" class="editor-review-note">
              目录外代码（保留）：{{ legacy.join('、') }}
            </p>
          </div>
        </aside>
      </div>
      <template #footer>
        <div class="edit-actions">
          <el-button link :disabled="locked || !diff.changed.size" @click="resetPermissions">
            重置权限
          </el-button>
          <el-button v-if="editConflict" size="small" :disabled="saving || confirming" @click="reloadRoleEdit">
            放弃修改并刷新
          </el-button>
          <el-button size="small" :disabled="saving || confirming" @click="cancelEdit">
            取消
          </el-button>
          <el-button size="small" type="primary" :loading="saving" :disabled="confirming || editConflict || !editForm.name.trim()" @click="editingCode && saveEdit(editingCode)">
            保存
          </el-button>
        </div>
      </template>
    </MrrDialog>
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

/* 卡片正文是网格：按钮默认会被拉满整行并居中，显式靠左与标题、说明对齐。 */
.role-expand-toggle { justify-self: start; }

.mrr-section-card.role-card.admin { grid-column: 1 / -1; border-color: var(--mrr-tone-primary-border); }

.roles-grid--summary {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 432px), 1fr));

  .role-card { align-self: stretch; }
  .mrr-section-card.role-card.admin { grid-column: auto; }
}

.role-card.admin .permission-groups { grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); }

.permission-groups section { align-content: start; min-width: 0; }

.role-edit-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(230px, 0.48fr);
  gap: var(--mrr-space-5);
  align-items: start;
  min-width: 0;
}

.role-header { gap: var(--mrr-space-3); justify-content: space-between; }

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

.editor-fields,
.permission-catalog,
.editor-list,
.editor-review {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.editor-heading {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
}

.editor-heading h3 {
  margin: 0;
  font-size: var(--mrr-font-size-md);
  font-weight: var(--mrr-font-weight-heading);
}

.editor-heading p,
.catalog-count,
.editor-review-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.editor-heading p { margin-top: var(--mrr-space-1); }

.editor-review-jump { display: none; }

.editor-fields label,
.editor-item-copy {
  display: grid;
  gap: var(--mrr-space-1);
  min-width: 0;
  font-size: var(--mrr-font-size-sm);
}

.editor-tools { display: flex; flex-wrap: wrap; gap: var(--mrr-space-2); align-items: center; }

.editor-tools :deep(.el-input) { flex: 1 1 200px; max-width: 360px; }

.catalog-tools :deep(.el-segmented) { max-width: 100%; }

.matrix-card .editor-tools { margin-bottom: var(--mrr-space-3); }

.editor-category {
  min-width: 0;
  overflow: hidden;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.editor-category-title {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: baseline;
  padding: var(--mrr-space-2) var(--mrr-space-3);
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  font-weight: var(--mrr-font-weight-heading);
  background: var(--mrr-section-heading-bg);
}

.editor-category-title span { color: var(--mrr-muted-foreground); }

.editor-item {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: var(--mrr-space-3);
  align-items: center;
  min-width: 0;
  padding: var(--mrr-space-2) var(--mrr-space-3);
  cursor: pointer;
  border-top: 1px solid var(--mrr-border);
}

.editor-item.inherited { cursor: default; }

.editor-item:not(.inherited):hover,
.editor-item.selected { background: var(--mrr-tone-primary-soft); }

.editor-item input { width: 16px; height: 16px; margin: 0; accent-color: hsl(var(--primary)); }

.editor-item small {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.editor-review {
  position: sticky;
  top: 0;
  gap: 0;
  overflow-wrap: anywhere;
  scroll-margin-top: var(--mrr-space-3);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.editor-summary,
.editor-metadata { padding: var(--mrr-space-3); }

.editor-summary {
  gap: var(--mrr-space-3);
  border-top: 1px solid var(--mrr-border);
}

.editor-metadata h3 {
  margin: 0 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  font-weight: var(--mrr-font-weight-heading);
}

.editor-metadata .editor-fields { gap: var(--mrr-space-2); }

.editor-totals {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--mrr-space-1);
  padding: var(--mrr-space-2);
  margin: 0;
  background: var(--mrr-section-heading-bg);
  border-radius: var(--mrr-radius-sm);
}

.editor-totals > div { display: grid; justify-items: center; }

.editor-totals dt { font-size: var(--mrr-font-size-xs); color: var(--mrr-muted-foreground); }

.editor-totals dd {
  margin: 0;
  font-size: var(--mrr-font-size-lg);
  font-weight: var(--mrr-font-weight-heading);
  font-variant-numeric: tabular-nums;
}

.editor-change {
  padding-left: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  border-left: 2px solid var(--mrr-border);
}

.editor-change--added { border-color: var(--mrr-tone-success-border); }

.editor-change--removed { border-color: var(--mrr-tone-danger-border); }

.editor-change ul { padding-left: 1.2em; margin: var(--mrr-space-1) 0 0; list-style: disc; }

.edit-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  justify-content: flex-end;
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

.matrix-dot.direct { color: var(--mrr-tone-primary-ink); background: var(--mrr-tone-primary-soft); }

.matrix-dot.inherited { color: var(--text-tertiary); background: var(--surface-alt); }

.matrix-legend { flex-wrap: wrap; column-gap: var(--mrr-space-3); }

.matrix-legend span { gap: 5px; font-size: var(--mrr-font-size-xs); color: var(--text-secondary); }

.legend { width: 13px; height: 13px; border: 1px solid var(--divider); border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px)); }

.legend.direct { background: hsl(var(--primary) / 15%); border-color: hsl(var(--primary) / 30%); }

.legend.inherited { background: var(--surface-alt); }

.legend.none { background: transparent; }

@media (max-width: 900px) {
  .role-edit-form { grid-template-columns: minmax(0, 1fr); }

  .editor-review { position: static; }

  .editor-review-jump { display: inline-flex; }
}

@media (max-width: 760px) {
  .roles-grid { grid-template-columns: 1fr; gap: var(--mrr-space-2); }

  .role-card :deep(.el-card__body) { gap: var(--mrr-space-1); }

  .role-card .permission-groups section { padding-top: var(--mrr-space-1); }

  .role-card .permission-groups { gap: var(--mrr-space-1); }

  .role-header { gap: var(--mrr-space-1); }

  .role-name-row { gap: var(--mrr-space-1); }

  .editor-item { gap: var(--mrr-space-2); }
}
</style>
