<script setup lang="ts">
import type { AuthRole } from '@/api/types'
import type { DialogDetail } from '@/ui/components/ActionDialog'
import type { PermissionDefinition } from '@/utils/permission'
import { ElMessage } from 'element-plus'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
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
import { PERMISSION_DEFINITIONS, PERMISSION_HIERARCHY } from '@/utils/permission'
import { getRequestErrorMessage } from '@/utils/request-error-message'

defineOptions({ name: 'PermissionsPage' })

const permissionDefs = PERMISSION_DEFINITIONS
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
const editDirectPerms = computed(() => getDirectPerms(editForm.permissions))
const editInheritedPerms = computed(() => getInheritedPerms(editForm.permissions))
const groupedOptions = computed(() => {
  const grouped = new Map<string, PermissionDefinition[]>()
  for (const def of getAvailablePerms(editForm.permissions)) {
    const options = grouped.get(def.category) ?? []
    options.push(def)
    grouped.set(def.category, options)
  }
  return Array.from(grouped.entries(), ([label, options]) => ({ label, options }))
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

function getDirectPerms(perms: string[]): string[] {
  return perms.filter(permission => !perms.some(other =>
    other !== permission && PERMISSION_HIERARCHY[other]?.includes(permission),
  ))
}

function getInheritedPerms(perms: string[]): string[] {
  const inherited = new Set<string>()
  for (const permission of perms) {
    for (const child of PERMISSION_HIERARCHY[permission] ?? []) {
      if (child !== permission && !perms.includes(child)) {
        inherited.add(child)
      }
    }
  }
  return [...inherited]
}

function getAvailablePerms(perms: string[]): PermissionDefinition[] {
  const owned = new Set(perms)
  for (const permission of perms) {
    getAllChildren(permission).forEach(child => owned.add(child))
  }
  return permissionDefs.filter(def => !owned.has(def.value))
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

function roleHasPermission(role: AuthRole, permission: string): 'direct' | 'inherited' | 'none' {
  if (isAdminRole(role.code)) {
    return 'direct'
  }
  const raw = splitPermissions(role.permissions)
  if (getDirectPerms(raw).includes(permission)) {
    return 'direct'
  }
  if (raw.some(item => PERMISSION_HIERARCHY[item]?.includes(permission))) {
    return 'inherited'
  }
  return 'none'
}

/** 含继承展开后的权限总数，与 rolePermCount 的非管理员口径一致。 */
function resolvedPermCount(perms: string[]): number {
  const resolved = new Set(perms)
  for (const permission of [...resolved]) {
    PERMISSION_HIERARCHY[permission]?.forEach(child => resolved.add(child))
  }
  return resolved.size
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

function isImpliedBy(permission: string): boolean {
  return editForm.permissions.some(existing =>
    existing !== permission && PERMISSION_HIERARCHY[existing]?.includes(permission),
  )
}

function startEdit(role: AuthRole) {
  if (saving.value || confirming.value || userStore.sessionEpoch !== pageSessionEpoch) { return }
  if (!role.editVersion) { ElMessage.error('缺少角色编辑版本，请刷新页面后重试'); return }
  editGeneration++
  editVersion.value = role.editVersion
  editBaseline = { ...role }
  editConflict.value = false
  editingCode.value = role.code ?? null
  editForm.name = role.name ?? ''
  editForm.description = role.description ?? ''
  editForm.permissions = splitPermissions(role.permissions)
}

function cancelEdit() {
  if (saving.value) { return }
  editGeneration++
  editingCode.value = null
  editVersion.value = null
  editBaseline = null
  editConflict.value = false
}

function addPermission(permission: string) {
  if (!permission || editForm.permissions.includes(permission)) {
    return
  }
  editForm.permissions.push(permission)
}

function removePermission(permission: string) {
  const removed = new Set([permission, ...getAllChildren(permission)])
  editForm.permissions = editForm.permissions.filter(item => !removed.has(item))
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
  const oldPerms = getDirectPerms(splitPermissions(role.permissions))
  const newPerms = getDirectPerms(permissions)
  const added = newPerms.filter(p => !oldPerms.includes(p)).map(permLabel)
  const removed = oldPerms.filter(p => !newPerms.includes(p)).map(permLabel)
  if (added.length) { details.push({ label: '新增直接权限', after: added.join('、') }) }
  if (removed.length) { details.push({ label: '移除直接权限', before: removed.join('、'), after: '（已移除）' }) }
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
        <div class="roles-grid">
          <el-card
            v-for="role in sortedRoles"
            :key="role.code"
            shadow="never"
            class="role-card"
            :class="{ admin: isAdminRole(role.code) }"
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
                <el-button v-if="!isAdminRole(role.code)" type="primary" link @click="startEdit(role)">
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
                  <div class="edit-fields">
                    <el-input v-model="editForm.name" size="small" placeholder="角色名称" />
                    <el-tag size="small" effect="plain">
                      {{ role.code }}
                    </el-tag>
                  </div>
                </div>
                <el-input v-model="editForm.description" size="small" placeholder="角色描述" />

                <div class="edit-section">
                  <span class="category-label">直接权限</span>
                  <div class="permission-tags">
                    <el-tag
                      v-for="permission in editDirectPerms"
                      :key="permission"
                      size="small"
                      closable
                      @close="removePermission(permission)"
                    >
                      {{ permLabel(permission) }}
                    </el-tag>
                    <span v-if="!editDirectPerms.length" class="empty-text">暂无直接权限</span>
                  </div>
                </div>

                <div v-if="editInheritedPerms.length" class="edit-section">
                  <span class="category-label">继承权限</span>
                  <div class="permission-tags">
                    <el-tag v-for="permission in editInheritedPerms" :key="permission" size="small" type="info" effect="plain">
                      {{ permLabel(permission) }}
                    </el-tag>
                  </div>
                </div>

                <el-select
                  class="permission-select"
                  placeholder="搜索或选择要添加的权限"
                  filterable
                  model-value=""
                  @change="addPermission"
                >
                  <el-option-group v-for="group in groupedOptions" :key="group.label" :label="group.label">
                    <el-option
                      v-for="option in group.options"
                      :key="option.value"
                      :value="option.value"
                      :disabled="isImpliedBy(option.value)"
                      :label="`${option.shortLabel} · ${option.value}`"
                    />
                  </el-option-group>
                </el-select>

                <div class="edit-actions">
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
          </el-card>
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
          <el-table :data="permissionDefs" stripe border>
            <el-table-column label="权限" min-width="230" fixed>
              <template #default="{ row }">
                <div class="matrix-permission">
                  <strong>{{ row.shortLabel }}</strong>
                  <span>{{ row.value }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              v-for="role in sortedRoles"
              :key="role.code"
              :label="role.name || role.code!"
              min-width="120"
              align="center"
            >
              <template #default="{ row }">
                <span
                  class="matrix-dot"
                  :class="roleHasPermission(role, row.value)"
                  :title="roleHasPermission(role, row.value) === 'direct' ? '直接授权' : roleHasPermission(role, row.value) === 'inherited' ? '继承获得' : '无权限'"
                >
                  <span v-if="roleHasPermission(role, row.value) === 'direct'">✓</span>
                  <span v-else-if="roleHasPermission(role, row.value) === 'inherited'">•</span>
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
.matrix-legend span,
.edit-fields { display: flex; align-items: center; }

.role-name-row,
.permission-tags,
.matrix-legend,
.edit-fields { gap: var(--mrr-space-2); }

.permission-views { display: grid; gap: var(--mrr-space-6); min-width: 0; }

.permission-section { display: grid; gap: var(--mrr-space-3); min-width: 0; }

.permission-section__head { display: flex; gap: var(--mrr-space-2); align-items: baseline; }

.permission-section__head h2 { margin: 0; font-size: var(--mrr-font-size-md); font-weight: 650; line-height: 1.4; color: var(--text-primary); }

.permission-section__count { font-size: var(--mrr-font-size-xs); font-variant-numeric: tabular-nums; color: var(--text-secondary); }

.roles-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); align-items: start; }

.role-card { align-self: start; border-radius: var(--mrr-radius-card); }

.role-card :deep(.el-card__body) { display: grid; gap: var(--mrr-space-3); align-content: start; }

.role-card.admin { grid-column: 1 / -1; border-color: var(--mrr-tone-primary-border); }

.role-card.admin .permission-groups { grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); }

.permission-groups section { align-content: start; min-width: 0; }

.role-edit-form { display: grid; gap: var(--mrr-space-4); }

.role-header { gap: var(--mrr-space-3); align-items: flex-start; justify-content: space-between; }

.role-name-row strong { font-size: var(--mrr-font-size-md); font-weight: 650; line-height: 1.4; color: var(--text-primary); }

.role-name-row { flex-wrap: wrap; }

.permission-count,
.category-label,
.empty-text,
.matrix-permission span { font-size: var(--mrr-font-size-xs); color: var(--mrr-muted-foreground); }

.permission-count { display: inline-flex; padding: 2px 8px; line-height: 1.4; background: var(--surface-alt); border-radius: var(--mrr-radius-pill); }

.role-description { margin: 0; font-size: var(--mrr-font-size-sm); line-height: 1.6; color: var(--text-secondary); }

.permission-groups { display: grid; gap: var(--mrr-space-3); }

.permission-groups section,
.edit-section { display: grid; gap: 6px; }

.matrix-permission { display: flex; gap: var(--mrr-space-2); align-items: baseline; white-space: nowrap; }

.permission-groups section { padding-top: var(--mrr-space-3); border-top: 1px solid var(--divider); }

.permission-tags { flex-wrap: wrap; }

.category-label { font-weight: 600; color: var(--text-secondary); letter-spacing: 0.04em; }

.edit-fields :deep(.el-input) { width: 150px; }

.edit-actions {
  display: flex;
  gap: var(--mrr-space-2);
  justify-content: flex-end;
  padding-top: var(--mrr-space-3);
  border-top: 1px solid var(--divider);
}

.edit-actions :deep(.el-button + .el-button) { margin-left: 0; }

.permission-select { width: 100%; }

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
  .roles-grid { grid-template-columns: 1fr; }
}
</style>
