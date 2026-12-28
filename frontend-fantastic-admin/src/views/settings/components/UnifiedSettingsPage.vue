<script setup lang="ts">
import type { SettingsSection } from '../composables/useUnifiedSettings'
import type { SettingsSearchResult } from '../settings-search'
import { until, useMediaQuery } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onDeactivated, onUnmounted, ref, useId, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrCommandMenu from '@/components/MrrCommandMenu/index.vue'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import AppConfigPanel from '@/features/settings/AppConfigPanel.vue'
import { actionDialog } from '@/ui/components/ActionDialog'
import { useUnifiedSettings } from '../composables/useUnifiedSettings'
import { settingsValidationError } from '../settings-validation'
import ArchiveSettings from './ArchiveSettings.vue'
import DepartmentThemeSettings from './DepartmentThemeSettings.vue'
import DeveloperSettings from './DeveloperSettings.vue'
import DocumentationSettings from './DocumentationSettings.vue'
import ExternalLinksSettings from './ExternalLinksSettings.vue'
import LoginSupportSettings from './LoginSupportSettings.vue'
import OcrClassificationSettings from './OcrClassificationSettings.vue'
import PrintSettings from './PrintSettings.vue'
import RuntimeSettings from './RuntimeSettings.vue'
import SecuritySettings from './SecuritySettings.vue'
import SettingsSearch from './SettingsSearch.vue'
import SystemInfoSettings from './SystemInfoSettings.vue'

defineOptions({ name: 'UnifiedSettingsPage' })

interface DepartmentThemeSettingsRef {
  saving: boolean
  isDirty: boolean
  saveThemes: () => Promise<void>
  syncState: string
  loaded: boolean
}

interface OcrClassificationSettingsRef {
  loaded: boolean
  loading: boolean
  loadError: string
  saving: boolean
  isDirty: boolean
  saveSettings: () => Promise<boolean>
}

interface RuntimeSettingsRef {
  canSave: boolean
  statusLabel: string
  synced: boolean
  saving: boolean
  isDirty: boolean
  saveSettings: () => Promise<boolean>
}

interface AppConfigPanelRef {
  openGroup: (group: string) => void
}

const archiveRef = ref<InstanceType<typeof ArchiveSettings>>()
const departmentThemeRef = ref<DepartmentThemeSettingsRef>()
const ocrSettingsRef = ref<OcrClassificationSettingsRef>()
const runtimeSettingsRef = ref<RuntimeSettingsRef>()
const externalLinksRef = ref<{ linkScopeDescription: string }>()
const appConfigRef = ref<AppConfigPanelRef>()
const appearanceCommandTarget = ref<HTMLElement>()
const contentRef = ref<HTMLElement>()
const layoutRef = ref<HTMLElement>()
const widthProbe = ref<HTMLElement>()
const layoutWidth = useLayoutWidth(widthProbe)
const compactFallback = useMediaQuery('(max-width: 980px)')
const narrowFallback = useMediaQuery('(max-width: 480px)')
const compactLayout = computed(() => layoutWidth.value > 0 ? layoutWidth.value < 800 : compactFallback.value)
const narrowLayout = computed(() => layoutWidth.value > 0 ? layoutWidth.value < 480 : narrowFallback.value)
const panelHeaderRef = ref<HTMLElement>()
const panelHeaderWidth = useLayoutWidth(panelHeaderRef)
const inlineHeader = computed(() => panelHeaderWidth.value >= 820)
const sectionSwitching = ref(false)
const sectionHeadingRef = ref<HTMLElement>()
const sectionHeadingId = useId()
const savedRecently = ref(false)
const departmentSavedRecently = ref(false)
const ocrSavedRecently = ref(false)
const runtimeSavedRecently = ref(false)
let saveFeedbackTimer: number | undefined
let departmentFeedbackTimer: number | undefined
let ocrFeedbackTimer: number | undefined
let runtimeFeedbackTimer: number | undefined

const {
  settingsNavItems,
  activeSection,
  activeMeta,
  loading,
  loaded,
  loadError,
  saving,
  actionPending,
  settings,
  changedKeys,
  changedItems,
  printChangeSummary,
  canManage,
  saveBlocked,
  needsCheck,
  conflicts,
  resolveConflict,
  checkLatest,
  groupDirty,
  storedCount,
  groupKeys,
  isDirty,
  isServerSettingSection,
  selectSection,
  handleSave,
  handleReload,
  handleReset,
  discardUnsavedChanges,
} = useUnifiedSettings()

const navGroups = [
  { title: '常规', keys: ['system', 'login-support', 'documentation', 'external-links'] },
  { title: '业务与档案', keys: ['archive', 'print', 'ocr', 'department'] },
  { title: '安全与运行', keys: ['security', 'runtime', 'developer'] },
  { title: '个性化', keys: ['appearance'] },
].map(group => ({ title: group.title, items: settingsNavItems.filter(item => group.keys.includes(item.key)) }))

const scopeHints: Partial<Record<SettingsSection, string>> = {
  'system': '登录页和工作区下次读取时使用新的系统标识。',
  'login-support': '登录页下次加载时更新。对外显示联系方式还需开启公开展示。',
  'documentation': '帮助中心下次读取时更新。留空表示未配置。',
  'print': '全院默认排版在下次打开打印预览时生效。本机预设保持独立。',
  'archive': '阅读默认值可被本机偏好覆盖。目录路由单独保存。',
  'security': '全院策略，具体操作仍按账号权限校验。',
  'developer': '影响后续请求，仍受部署配置和来源限制。',
}
const serverSaveStatus = computed(() => {
  if (loading.value) { return '正在读取服务器配置' }
  if (saving.value) { return '正在保存设置' }
  if (!loaded.value) { return '尚未取得服务器配置' }
  if (needsCheck.value) { return '保存结果待核实' }
  if (conflicts.value.length) { return '存在冲突，尚未保存' }
  if (!canManage.value) { return '只读 · 无系统管理权限' }
  if (loadError.value) { return isDirty.value ? '读取失败 · 修改尚未保存' : '读取失败 · 保留上次配置' }
  return isDirty.value ? '有未保存的修改' : '已与服务器同步'
})

let searchNavigationId = 0

async function openSearchResult(result: SettingsSearchResult) {
  const navigationId = ++searchNavigationId
  await requestSection(result.section)
  await nextTick()
  // 首次配置读取时表单尚未挂载，不能提前退回页标题并丢失搜索锚点。
  if (isServerSettingSection.value && !loaded.value && loading.value) {
    await until(loading).toBe(false, { timeout: 15000 })
    await nextTick()
  }
  if (result.section === 'ocr' && ocrSettingsRef.value?.loading) {
    const panel = ocrSettingsRef.value
    await until(() => panel.loading && ocrSettingsRef.value === panel).toBe(false, { timeout: 15000 })
    await nextTick()
  }
  if (navigationId !== searchNavigationId || activeSection.value !== result.section) { return }

  if (result.section === 'appearance' && result.anchor) {
    appConfigRef.value?.openGroup(result.anchor)
    await nextTick()
  }

  const content = contentRef.value
  if (!content) { return }
  const anchor = result.anchor
    ? content.querySelector<HTMLElement>(`[data-settings-search-target="${result.anchor}"]`)
    : undefined
  const target = anchor?.closest<HTMLElement>('[role="tab"]') ?? anchor ?? sectionHeadingRef.value
  if (!target?.isConnected || navigationId !== searchNavigationId) { return }

  target.focus({ preventScroll: true })
  const bounds = target.getBoundingClientRect()
  const margin = Number.parseFloat(getComputedStyle(target).scrollMarginTop) || 16
  if (bounds.top < margin || bounds.bottom > window.innerHeight - 16) {
    window.scrollTo({ top: window.scrollY + bounds.top - margin, behavior: 'auto' })
  }
}

function clearSavedFeedback() {
  savedRecently.value = false
  if (saveFeedbackTimer !== undefined) {
    window.clearTimeout(saveFeedbackTimer)
    saveFeedbackTimer = undefined
  }
}

function clearDepartmentSavedFeedback() {
  departmentSavedRecently.value = false
  if (departmentFeedbackTimer !== undefined) {
    window.clearTimeout(departmentFeedbackTimer)
    departmentFeedbackTimer = undefined
  }
}

function clearOcrSavedFeedback() {
  ocrSavedRecently.value = false
  if (ocrFeedbackTimer !== undefined) {
    window.clearTimeout(ocrFeedbackTimer)
    ocrFeedbackTimer = undefined
  }
}

function clearRuntimeSavedFeedback() {
  runtimeSavedRecently.value = false
  if (runtimeFeedbackTimer !== undefined) {
    window.clearTimeout(runtimeFeedbackTimer)
    runtimeFeedbackTimer = undefined
  }
}

function showSavedFeedback() {
  clearSavedFeedback()
  savedRecently.value = true
  saveFeedbackTimer = window.setTimeout(() => {
    savedRecently.value = false
    saveFeedbackTimer = undefined
  }, 1200)
}

function showDepartmentSavedFeedback() {
  clearDepartmentSavedFeedback()
  departmentSavedRecently.value = true
  departmentFeedbackTimer = window.setTimeout(() => {
    departmentSavedRecently.value = false
    departmentFeedbackTimer = undefined
  }, 1200)
}

function showOcrSavedFeedback() {
  clearOcrSavedFeedback()
  ocrSavedRecently.value = true
  ocrFeedbackTimer = window.setTimeout(() => {
    ocrSavedRecently.value = false
    ocrFeedbackTimer = undefined
  }, 1200)
}

function showRuntimeSavedFeedback() {
  clearRuntimeSavedFeedback()
  runtimeSavedRecently.value = true
  runtimeFeedbackTimer = window.setTimeout(() => {
    runtimeSavedRecently.value = false
    runtimeFeedbackTimer = undefined
  }, 1200)
}

async function handleServerSave() {
  clearSavedFeedback()
  if (await handleSave() && !isDirty.value) {
    showSavedFeedback()
  }
}

async function handleDepartmentSave() {
  clearDepartmentSavedFeedback()
  const panel = departmentThemeRef.value
  if (!panel) {
    return
  }
  await panel.saveThemes()
  await nextTick()
  if (!panel.isDirty && panel.syncState === 'server') {
    showDepartmentSavedFeedback()
  }
}

async function handleOcrSave() {
  clearOcrSavedFeedback()
  const panel = ocrSettingsRef.value
  if (!panel) {
    return
  }
  if (await panel.saveSettings()) {
    showOcrSavedFeedback()
  }
}

async function handleRuntimeSave() {
  clearRuntimeSavedFeedback()
  const panel = runtimeSettingsRef.value
  if (!panel) {
    return
  }
  if (await panel.saveSettings()) {
    showRuntimeSavedFeedback()
  }
}

/** 当前分类自管保存的配置面板是否有未保存修改（服务器配置区由 isDirty 统一判断）。 */
function activePanelDirty(): boolean {
  if (activeSection.value === 'archive') { return Boolean(archiveRef.value?.routing?.isDirty) }
  if (activeSection.value === 'ocr') { return Boolean(ocrSettingsRef.value?.isDirty) }
  if (activeSection.value === 'runtime') { return Boolean(runtimeSettingsRef.value?.isDirty) }
  if (activeSection.value === 'department') { return Boolean(departmentThemeRef.value?.isDirty) }
  return false
}

const hasUnsavedChanges = computed(() => isDirty.value || activePanelDirty())

/** 内容区重置令牌：递增后自管保存的面板重新挂载，草稿随之丢弃。 */
const panelResetToken = ref(0)

/**
 * 提示文案按作用域区分：切换分类只会丢当前分类面板的草稿，服务器配置区的修改会
 * 一直保留在本页；离开页面则两类修改都会丢。
 */
function unsavedSummary(context: 'section' | 'page'): string {
  if (context === 'section') { return '当前分类的配置修改尚未保存' }
  if (isDirty.value && activePanelDirty()) {
    return `当前有 ${changedKeys.value.length} 项设置修改，以及当前分类的配置修改尚未保存`
  }
  if (isDirty.value) { return `当前有 ${changedKeys.value.length} 项设置修改尚未保存` }
  return '当前分类的配置修改尚未保存'
}

async function savePanelChanges(): Promise<boolean> {
  const routing = archiveRef.value?.routing
  if (activeSection.value === 'archive' && routing?.isDirty) {
    await routing.save()
    if (routing.isDirty) { return false }
  }
  if (activeSection.value === 'ocr' && ocrSettingsRef.value?.isDirty) {
    if (!await ocrSettingsRef.value.saveSettings()) { return false }
  }
  if (activeSection.value === 'runtime' && runtimeSettingsRef.value?.isDirty) {
    if (!await runtimeSettingsRef.value.saveSettings()) { return false }
  }
  if (activeSection.value === 'department' && departmentThemeRef.value?.isDirty) {
    await departmentThemeRef.value.saveThemes()
    if (departmentThemeRef.value?.isDirty || departmentThemeRef.value?.syncState !== 'server') { return false }
  }
  return true
}

async function saveUnsavedChanges(context: 'section' | 'page'): Promise<boolean> {
  // 切换分类时服务器配置区的修改会保留，不顺手写库：这条路径没有经过变更清单确认。
  // 用户已在离开提示里确认过保存意图，页面级保存也不再重复列出清单。
  if (context === 'page' && isDirty.value && (!await handleSave({ confirmChanges: false }) || isDirty.value)) {
    return false
  }
  return savePanelChanges()
}

/**
 * 放弃修改必须真正回滚：设置页被 KeepAlive 缓存，离开再回来不会重新拉取设置，
 * 只 return true 会把被放弃的值留在表单里，下一次保存就会写进系统数据库。
 */
function discardUnsavedChangesFor(context: 'section' | 'page') {
  if (context === 'page' && isDirty.value) {
    discardUnsavedChanges()
  }
  if (activePanelDirty()) {
    panelResetToken.value += 1
  }
}

/** 离开当前内容前确认：保存后再走、放弃修改，或留在原处（取消）。 */
async function confirmLeavingUnsavedChanges(context: 'section' | 'page'): Promise<boolean> {
  const consequence = context === 'section'
    ? '切换分类后该分类的配置修改会丢失'
    : '离开本页后这些修改会丢失'
  const details = context === 'page' ? changedItems.value : undefined
  const includeSettings = context === 'page' && isDirty.value
  const issue = includeSettings && (saveBlocked.value ? '当前无法保存，请核对服务器配置' : settingsValidationError(settings.value))
  const message = `${unsavedSummary(context)}，${consequence}。`
  if (issue) {
    try {
      await actionDialog.confirm(`${message}${issue}。`, '有未保存的设置', {
        type: 'warning',
        confirmButtonText: '放弃修改',
        confirmButtonType: 'danger',
        cancelButtonText: '返回核对',
        details: changedItems.value,
      })
    }
    catch { return false }
    discardUnsavedChangesFor(context)
    return true
  }
  const choice = await actionDialog.choose(
    `${message}${includeSettings ? printChangeSummary() : ''}是否先保存？`,
    '有未保存的设置',
    {
      type: 'warning',
      confirmButtonText: context === 'section' ? '保存并继续' : '保存并离开',
      details,
      extraButtonText: '放弃修改',
      cancelButtonText: '取消',
    },
  )
  if (choice === 'cancel') { return false }
  if (choice === 'extra') {
    discardUnsavedChangesFor(context)
    return true
  }
  if (details && details !== changedItems.value) {
    ElMessage.warning('确认期间设置已变化，请重新确认后保存')
    return false
  }
  return saveUnsavedChanges(context)
}

const navigationBusy = computed(() => sectionSwitching.value || actionPending.value || (loaded.value && loading.value)
  || archiveRef.value?.routing?.busy || ocrSettingsRef.value?.saving
  || runtimeSettingsRef.value?.saving || departmentThemeRef.value?.saving)

/**
 * 切换设置分类：服务器配置共用同一份表单状态，切换分类不会丢修改，因此只在
 * 当前分类由面板自管保存且存在未保存修改时提示，避免每次换分类都弹窗。
 */
async function requestSection(section: SettingsSection) {
  if (section === activeSection.value || navigationBusy.value) { return }
  sectionSwitching.value = true
  try {
    if (activePanelDirty() && !await confirmLeavingUnsavedChanges('section')) { return }
    await selectSection(section)
  }
  finally {
    sectionSwitching.value = false
  }
}

async function navigateSection(section: SettingsSection) {
  searchNavigationId++
  const previous = activeSection.value
  const trigger = document.activeElement
  await requestSection(section)
  await nextTick()
  if (trigger instanceof HTMLButtonElement && trigger.classList.contains('settings-nav-item') && trigger.isConnected) {
    trigger.focus({ preventScroll: true })
  }
  if (previous === activeSection.value || activeSection.value !== section || !layoutRef.value) { return }
  const top = layoutRef.value.getBoundingClientRect().top
  const chrome = panelHeaderRef.value ? Number.parseFloat(getComputedStyle(panelHeaderRef.value).scrollMarginTop) || 16 : 16
  if (top < chrome) { window.scrollTo({ top: window.scrollY + top - chrome, behavior: 'auto' }) }
}

function handleNavKey(event: KeyboardEvent) {
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) { return }
  const buttons = [...(event.currentTarget as HTMLElement).querySelectorAll<HTMLButtonElement>('.settings-nav-item:not(:disabled)')]
  const index = buttons.indexOf(document.activeElement as HTMLButtonElement)
  if (index < 0 || !buttons.length) { return }
  event.preventDefault()
  const next = event.key === 'Home' ? 0 : event.key === 'End' ? buttons.length - 1 : (index + (event.key === 'ArrowDown' ? 1 : -1) + buttons.length) % buttons.length
  buttons[next].focus()
}

// 同路由的历史导航和深链接也会卸载独立面板。页内导航已经确认并设置了 activeSection。
onBeforeRouteUpdate(async (to) => {
  const target = settingsNavItems.find(item => item.key === to.query.section)?.key
  if (!target || target === activeSection.value) { return true }
  if (navigationBusy.value) { return false }
  searchNavigationId++
  if (!activePanelDirty()) { return true }
  sectionSwitching.value = true
  try { return await confirmLeavingUnsavedChanges('section') }
  finally { sectionSwitching.value = false }
})

onBeforeRouteLeave(async (to) => {
  // 会话失效后跳登录页时不拦截：此时保存请求大概率会 401，拦下来只会卡住跳转。
  if (to.name === 'login' || to.path.startsWith('/login')) { return true }
  if (navigationBusy.value) { return false }
  if (!hasUnsavedChanges.value) { return true }
  sectionSwitching.value = true
  try { return await confirmLeavingUnsavedChanges('page') }
  finally { sectionSwitching.value = false }
})

watch(isDirty, (dirty) => {
  if (dirty) {
    clearSavedFeedback()
  }
})

watch(() => departmentThemeRef.value?.isDirty, (dirty) => {
  if (dirty) {
    clearDepartmentSavedFeedback()
  }
})

watch(() => ocrSettingsRef.value?.isDirty, (dirty) => {
  if (dirty) {
    clearOcrSavedFeedback()
  }
})

watch(() => runtimeSettingsRef.value?.synced, (synced) => {
  if (!synced) { clearRuntimeSavedFeedback() }
})

watch(() => runtimeSettingsRef.value?.isDirty, (dirty) => {
  if (dirty) {
    clearRuntimeSavedFeedback()
  }
})

onDeactivated(() => { searchNavigationId++ })

onUnmounted(() => {
  searchNavigationId++
  if (saveFeedbackTimer !== undefined) {
    window.clearTimeout(saveFeedbackTimer)
  }
  if (departmentFeedbackTimer !== undefined) {
    window.clearTimeout(departmentFeedbackTimer)
  }
  if (ocrFeedbackTimer !== undefined) {
    window.clearTimeout(ocrFeedbackTimer)
  }
  if (runtimeFeedbackTimer !== undefined) {
    window.clearTimeout(runtimeFeedbackTimer)
  }
})
</script>

<template>
  <MrrPageShell class="settings-page">
    <MrrPageHeader title="系统设置" description="统一管理系统标识、业务配置、访问安全与界面外观。">
      <template #badge>
        <MrrStatusTag v-if="settings.developerModeEnabled" tone="danger" label="开发者模式已启用" />
      </template>
    </MrrPageHeader>

    <div ref="layoutRef" class="settings-layout" :class="{ 'settings-layout--compact': compactLayout, 'settings-layout--narrow': narrowLayout }">
      <!-- 表格重排会改变外框高度，断点只观察独立的等宽零高元素。 -->
      <span ref="widthProbe" class="settings-width-probe" aria-hidden="true" />
      <aside class="settings-sidebar mrr-directory-panel" aria-label="设置目录">
        <SettingsSearch @select="openSearchResult" />
        <nav class="settings-nav" aria-label="设置分类" @keydown="handleNavKey">
          <div v-for="group in navGroups" :key="group.title" class="settings-nav-group">
            <span class="settings-nav-heading">{{ group.title }}</span>
            <button
              v-for="item in group.items"
              :key="item.key"
              type="button"
              class="settings-nav-item mrr-navigation-control mrr-nav-leaf mrr-directory-nav-item"
              :class="{ active: activeSection === item.key, danger: item.key === 'developer' && settings.developerModeEnabled }"
              :aria-current="activeSection === item.key ? 'true' : undefined"
              :title="item.title" :disabled="sectionSwitching" @click="navigateSection(item.key)"
            >
              <FaIcon :name="item.icon" class="nav-icon mrr-directory-nav-icon" aria-hidden="true" />
              <strong class="nav-title mrr-directory-nav-label">{{ item.title }}</strong>
            </button>
          </div>
        </nav>

        <el-select
          :model-value="activeSection"
          class="settings-category-select mrr-single-select"
          aria-label="设置分类"
          :disabled="sectionSwitching" @change="(value: SettingsSection) => navigateSection(value)"
        >
          <el-option-group v-for="group in navGroups" :key="group.title" :label="group.title">
            <el-option v-for="item in group.items" :key="item.key" :label="item.title" :value="item.key" />
          </el-option-group>
        </el-select>
      </aside>

      <div class="settings-panel" :class="{ 'settings-panel--stacked': panelHeaderWidth < 600, 'settings-panel--wide': panelHeaderWidth >= 920 }">
        <div ref="panelHeaderRef" class="settings-panel-header" :class="{ 'settings-panel-header--inline': inlineHeader }">
          <header class="section-header">
            <div class="section-title">
              <span class="section-icon" :class="{ danger: activeSection === 'developer' && settings.developerModeEnabled }">
                <FaIcon :name="activeMeta.icon" aria-hidden="true" />
              </span>
              <div>
                <h2 :id="sectionHeadingId" ref="sectionHeadingRef" tabindex="-1">
                  {{ activeMeta.title }}
                </h2>
                <p>{{ activeMeta.description }}</p>
              </div>
            </div>
          </header>

          <div v-if="isServerSettingSection" class="settings-actions settings-actions--server" :class="{ dirty: isDirty }">
            <div class="section-save-summary" role="status" :class="{ dirty: isDirty, unavailable: loading || saving || !loaded || !!loadError }">
              <span class="status-dot" />
              <span>{{ serverSaveStatus }}</span>
              <small v-if="isDirty">{{ changedKeys.length }} 项字段待保存</small>
            </div>
            <div class="settings-command-buttons">
              <el-button :disabled="loading || saving" @click="handleReload">
                <FaIcon name="i-lucide:refresh-cw" class="mrr-icon-interactive" />重新加载
              </el-button>
              <el-button :disabled="loading || actionPending || !loaded || saveBlocked" title="仅恢复当前分区的默认值" @click="handleReset()">
                <FaIcon name="i-lucide:rotate-cw" class="mrr-icon-interactive" />恢复默认
              </el-button>
              <el-button
                :type="savedRecently ? 'success' : 'primary'"
                :loading="saving"
                :disabled="loading || actionPending || !loaded || saveBlocked || !isDirty"
                @click="handleServerSave"
              >
                <FaIcon
                  :name="savedRecently ? 'i-lucide:check' : 'i-lucide:save'"
                  class="mrr-icon-interactive"
                  :class="{ 'mrr-status-pop': savedRecently }"
                />
                {{ savedRecently ? '已保存' : '保存设置' }}
              </el-button>
            </div>
          </div>
          <div v-else-if="activeSection === 'ocr'" class="settings-actions" :class="{ dirty: ocrSettingsRef?.isDirty }">
            <div class="save-status" role="status" :class="{ dirty: ocrSettingsRef?.isDirty, unavailable: !ocrSettingsRef?.loaded || !!ocrSettingsRef?.loadError }">
              <span class="status-dot" />
              <div>
                <strong>{{ ocrSettingsRef?.loading ? '正在读取 OCR 配置' : !ocrSettingsRef?.loaded ? 'OCR 配置尚未读取' : ocrSettingsRef?.loadError ? 'OCR 配置读取失败 · 保留上次配置' : ocrSettingsRef?.isDirty ? 'OCR 配置修改待保存' : 'OCR 配置已同步' }}</strong>
                <small>{{ canManage ? '影响后续识别任务。字典与分类规则单独管理。' : '系统配置只读。字典与分类规则按独立权限管理。' }}</small>
              </div>
            </div>
            <el-button
              :type="ocrSavedRecently ? 'success' : 'primary'"
              :loading="ocrSettingsRef?.saving"
              :disabled="!canManage || !ocrSettingsRef?.isDirty"
              @click="handleOcrSave"
            >
              <FaIcon
                :name="ocrSavedRecently ? 'i-lucide:check' : 'i-lucide:save'"
                class="mrr-icon-interactive"
                :class="{ 'mrr-status-pop': ocrSavedRecently }"
              />
              {{ ocrSavedRecently ? '已保存' : '保存 OCR 配置' }}
            </el-button>
          </div>

          <div v-else-if="activeSection === 'runtime'" class="settings-actions settings-actions--runtime" :class="{ dirty: runtimeSettingsRef?.isDirty }">
            <div class="save-status" role="status" :class="{ dirty: runtimeSettingsRef?.isDirty, unavailable: !runtimeSettingsRef?.synced }">
              <span class="status-dot" />
              <div>
                <strong>{{ runtimeSettingsRef?.statusLabel || '运行参数尚未读取' }}</strong>
                <small>{{ canManage ? '可在线修改的参数保存并核对后生效。' : '只读 · 无系统管理权限' }}</small>
              </div>
            </div>
            <el-button
              :type="runtimeSavedRecently ? 'success' : 'primary'"
              :loading="runtimeSettingsRef?.saving"
              :disabled="!canManage || !runtimeSettingsRef?.canSave"
              @click="handleRuntimeSave"
            >
              <FaIcon
                :name="runtimeSavedRecently ? 'i-lucide:check' : 'i-lucide:save'"
                class="mrr-icon-interactive"
                :class="{ 'mrr-status-pop': runtimeSavedRecently }"
              />
              {{ runtimeSavedRecently ? '已保存' : '保存运行参数' }}
            </el-button>
          </div>

          <div v-else-if="activeSection === 'department'" class="settings-actions settings-actions--department" :class="{ dirty: departmentThemeRef?.isDirty }">
            <div class="save-status" role="status" :class="{ unavailable: departmentThemeRef?.syncState !== 'server' }">
              <span class="status-dot" />
              <div>
                <strong>{{ !departmentThemeRef?.loaded ? '正在读取科室配色' : departmentThemeRef?.isDirty ? '科室配色修改待保存' : departmentThemeRef?.syncState === 'server' ? '科室配色已与服务器同步' : departmentThemeRef?.syncState === 'save-failed' ? '服务器保存失败 · 已保留本地配色' : '当前仅为浏览器本地配色' }}</strong>
                <small>{{ canManage ? '配色表全院共享，是否显示由本机阅读设置决定。' : '只读 · 无系统管理权限' }}</small>
              </div>
            </div>
            <el-button
              :type="departmentSavedRecently ? 'success' : 'primary'"
              :loading="departmentThemeRef?.saving"
              :disabled="!canManage || !departmentThemeRef?.loaded || (!departmentThemeRef?.isDirty && departmentThemeRef?.syncState !== 'save-failed')"
              @click="handleDepartmentSave"
            >
              <FaIcon
                :name="departmentSavedRecently ? 'i-lucide:check' : 'i-lucide:save'"
                class="mrr-icon-interactive"
                :class="{ 'mrr-status-pop': departmentSavedRecently }"
              />
              {{ departmentSavedRecently ? '已保存' : '保存科室配色' }}
            </el-button>
          </div>

          <div v-else-if="activeSection === 'external-links'" class="settings-actions">
            <div class="save-status unavailable">
              <span class="status-dot" />
              <div>
                <strong>外链设置自动保存</strong>
                <small>{{ externalLinksRef?.linkScopeDescription || '正在读取外链配置' }}</small>
              </div>
            </div>
          </div>
          <div v-else-if="activeSection === 'appearance'" ref="appearanceCommandTarget" class="settings-actions settings-actions--appearance" />
          <div v-if="isDirty && !isServerSettingSection" class="settings-pending" role="status">
            <span>另有 {{ changedKeys.length }} 项系统配置尚未保存</span>
            <el-button link type="primary" @click="navigateSection('system')">
              返回系统信息
            </el-button>
          </div>
        </div>

        <div
          :key="`${activeSection}-${panelResetToken}`"
          ref="contentRef"
          class="settings-content"
          role="region"
          :aria-busy="isServerSettingSection ? loading : undefined"
          :aria-labelledby="sectionHeadingId"
        >
          <div v-if="isServerSettingSection" v-loading="loading" class="system-panel">
            <AppLoading v-if="loading && !loaded" type="stats" :cols="4" />
            <!-- 首次读取失败时不展示回退值表单，避免把本地缓存或默认值当作服务器配置保存（DESIGN.md §5.1）。 -->
            <AppError
              v-else-if="!loaded && loadError"
              :message="`${loadError}，表单暂不显示，以免把本地缓存或默认值当作服务器配置保存。`"
              retry-text="重新加载"
              @retry="handleReload"
            />
            <el-alert v-if="loaded && loadError" type="warning" :closable="false" show-icon title="重新读取失败，当前保留上次读取的配置及本地修改。" />
            <div v-if="loaded" class="scope-summary">
              <div>
                <strong>{{ storedCount ? `全院设置 · 本组 ${storedCount} / ${groupKeys.length} 项已配置` : '全院默认 · 本组沿用内置值' }}</strong>
                <span>{{ scopeHints[activeSection] }}<template v-if="canManage"> 恢复默认仅影响本组草稿。</template></span>
              </div>
              <div v-if="canManage && !saveBlocked" class="scope-actions">
                <el-button v-if="groupDirty" link type="primary" :disabled="loading || actionPending || saveBlocked" @click="handleReset('discard')">
                  放弃本组修改
                </el-button>
                <MrrCommandMenu :disabled="loading || actionPending || saveBlocked" @command="handleReset('all')">
                  <el-button text size="small" :disabled="loading || actionPending || saveBlocked" aria-label="更多恢复选项">
                    <FaIcon name="i-lucide:ellipsis" />
                  </el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="all">
                        恢复全部普通分区的默认值
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </MrrCommandMenu>
              </div>
            </div>
            <div v-if="needsCheck" class="setting-group verification-note" role="alert">
              <span>保存结果待核实，草稿已保留。请先核对服务器当前值。</span>
              <el-button :disabled="loading || actionPending" @click="checkLatest">
                核对最新值
              </el-button>
            </div>
            <section v-if="conflicts.length" class="setting-group conflicts" aria-label="核对设置冲突">
              <h3 role="alert">
                其他管理员已修改以下设置，请逐项选择。保留草稿后仍需保存。
              </h3>
              <div v-for="item in conflicts" :key="item.key" class="conflict-row">
                <strong>{{ item.label }}</strong>
                <dl>
                  <dt>打开时</dt>
                  <dd>{{ item.before || '空' }}</dd>
                  <dt>服务器</dt>
                  <dd>{{ item.server || '空' }}</dd>
                  <dt>我的草稿</dt>
                  <dd>{{ item.mine || '空' }}</dd>
                </dl>
                <div class="scope-actions">
                  <el-button size="small" @click="resolveConflict(item.key, true)">
                    采用服务器值
                  </el-button>
                  <el-button size="small" type="primary" @click="resolveConflict(item.key, false)">
                    保留我的草稿
                  </el-button>
                </div>
              </div>
            </section>
            <el-form v-if="loaded" :model="settings" label-position="top" :disabled="loading || actionPending || saveBlocked">
              <SystemInfoSettings v-if="activeSection === 'system'" v-model="settings" />
              <LoginSupportSettings v-else-if="activeSection === 'login-support'" v-model="settings" />
              <DocumentationSettings v-else-if="activeSection === 'documentation'" v-model="settings" />
              <ArchiveSettings v-else-if="activeSection === 'archive'" ref="archiveRef" v-model="settings" />
              <PrintSettings v-else-if="activeSection === 'print'" v-model="settings" />
              <SecuritySettings v-else-if="activeSection === 'security'" v-model="settings" />
              <DeveloperSettings v-else v-model="settings" />
            </el-form>
          </div>
          <OcrClassificationSettings v-else-if="activeSection === 'ocr'" ref="ocrSettingsRef" :read-only="!canManage" />
          <RuntimeSettings v-else-if="activeSection === 'runtime'" ref="runtimeSettingsRef" :read-only="!canManage" />
          <DepartmentThemeSettings v-else-if="activeSection === 'department'" ref="departmentThemeRef" :read-only="!canManage" />
          <ExternalLinksSettings v-else-if="activeSection === 'external-links'" ref="externalLinksRef" />
          <AppConfigPanel v-else ref="appConfigRef" :command-target="appearanceCommandTarget" />
        </div>
      </div>
    </div>
  </MrrPageShell>
</template>

<style scoped src="./unified-settings.css"></style>

<style scoped>
.settings-content :deep(.setting-section) {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
  min-width: 0;
}

.settings-content :deep(.switch-row) {
  display: flex;
  gap: var(--mrr-space-4);
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  min-height: 64px;
  padding-block: var(--mrr-space-2);
  border-bottom: 1px solid var(--mrr-border);
}

.settings-content :deep(.switch-row:last-child) { border-bottom: 0; }
.settings-content :deep(.switch-row > div) { min-width: 0; overflow-wrap: anywhere; }
.settings-content :deep(.switch-row .el-switch) { flex: none; }
.settings-content :deep(.switch-row strong) { font-size: var(--mrr-font-size-sm); font-weight: var(--mrr-font-weight-label); }
.settings-content :deep(.switch-row p) { margin: var(--mrr-space-1) 0 0; font-size: var(--mrr-font-size-xs); line-height: 1.6; color: var(--mrr-muted-foreground); }

.settings-content :deep(.setting-group) { padding: var(--settings-group-inset); }

.settings-content :deep(.control-grid:not(.identity-grid)) {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, max(240px, calc((100% - var(--mrr-space-4)) / 2))), 1fr));
}

.settings-content :deep(.control-grid .el-form-item) { margin-bottom: 0; }

.settings-panel--stacked .settings-content :deep(.control-grid),
.settings-panel--stacked .settings-content :deep(.identity-grid),
.settings-panel--stacked .settings-content :deep(.feature-editor),
.settings-panel--stacked .settings-content :deep(.developer-grid),
.settings-panel--stacked .settings-content :deep(.source-examples) {
  grid-template-columns: minmax(0, 1fr);
}

.settings-content :deep(.setting-section > .switch-list) { padding-inline: var(--settings-group-inset); }
.settings-content :deep(.number-control) { min-width: 0; max-width: 100%; }
.settings-content :deep(.number-control > .el-input-number) { min-width: 0; }
.settings-content :deep(.number-control > span) { flex: none; font-variant-numeric: tabular-nums; white-space: nowrap; }

.settings-panel--stacked .settings-content :deep(.routing-row) {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  padding-bottom: var(--mrr-space-3);
  border-bottom: 1px solid var(--mrr-border);
}

.settings-panel--stacked .settings-content :deep(.routing-actions span),
.settings-panel--stacked .settings-content :deep(.rule-toolbar > .el-select) { flex-basis: 100%; }

.settings-panel--stacked .settings-content :deep(.routing-actions > .el-button),
.settings-panel--stacked .settings-content :deep(.rule-toolbar > .el-button) { flex: 1 1 132px; }

.settings-panel--wide .settings-content :deep(.documentation-item) {
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr) auto;
}
.settings-panel--wide .settings-content :deep(.documentation-item .item-heading) { grid-column: auto; }

.settings-panel--wide .settings-content :deep(.routing-preview) {
  grid-template-columns: auto minmax(180px, 1fr) minmax(0, 2fr);
  gap: var(--mrr-space-4);
  align-items: center;
}

.settings-panel--stacked .settings-content :deep(.trusted-sources-heading) { flex-direction: column; align-items: stretch; }
.settings-layout--narrow .settings-content :deep(.theme-palette-options) { grid-template-columns: minmax(0, 1fr); }

.settings-content :deep(.control-grid .el-form-item),
.settings-content :deep(.control-grid .el-form-item__content) {
  min-width: 0;
}

.section-header h2:focus,
.settings-content :deep([data-settings-search-target]:focus) {
  outline: 2px solid var(--mrr-primary);
  outline-offset: 3px;
}

.section-header h2,
.settings-content :deep([data-settings-search-target]) {
  scroll-margin-top: calc(var(--g-header-actual-height, 0px) + var(--g-toolbar-actual-height, 0px) + var(--g-tabbar-actual-height, 0px) + var(--mrr-space-4));
}

/*
 * 分组卡标题（系统标识、登录页展示、OCR 引擎…）：此前 7 个设置分区各写一份
 * 15px 标题 + 11px 说明。统一为业务页分区卡（MrrSectionCard）同一档：14px / 650，
 * 说明 12px —— 设置页的分组卡与业务页的分区卡是同一层级，读起来应当一样。
 * 间距（margin-bottom）仍由各分区决定，部分分区有局部变体。
 */
.settings-content :deep(.group-heading strong) {
  display: block;
  font-size: var(--mrr-font-size-md);
  font-weight: 650;
  line-height: 1.4;
  color: var(--mrr-card-foreground);
}

.settings-content :deep(.group-heading p) {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}
</style>
