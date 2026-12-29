import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { ElMessage } from 'element-plus'
import { computed, onMounted, onScopeDispose, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { saveSystemSettings } from '@/api/modules/settings'
import { actionDialog } from '@/ui/components/ActionDialog'
import { printTemplateLayout } from '@/utils/archive-print-template'
import { getRawRequestErrorMessage, getRequestErrorStatus } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import {
  createDefaultSystemSettings,
  loadEffectiveSystemSettings,
  parseSystemSettings,
  serializeSystemSettings,
} from '@/utils/system-settings'
import { describeSettingChanges, expectedValues, formatSettingValue, sectionKeys } from '../settings-changes'
import { settingsValidationError } from '../settings-validation'

export type SettingsSection = 'system' | 'login-support' | 'documentation' | 'archive' | 'print' | 'ocr' | 'security' | 'runtime' | 'developer' | 'department' | 'external-links' | 'appearance'

export const settingsNavItems = [
  { key: 'system', title: '系统信息', description: '名称、机构与系统简介', icon: 'i-lucide:info' },
  { key: 'login-support', title: '登录与支持', description: '登录展示与管理员联系', icon: 'i-lucide:headset' },
  { key: 'documentation', title: '帮助与文档', description: '用户、开发与运维文档链接', icon: 'i-lucide:book-open' },
  { key: 'archive', title: '档案浏览', description: '图片来源与加载策略', icon: 'i-lucide:image' },
  { key: 'print', title: '打印与导出', description: 'A4 模板与导出限制', icon: 'i-lucide:printer' },
  { key: 'ocr', title: 'OCR 与智能分类', description: '引擎、词库与分类安全阈值', icon: 'i-lucide:scan' },
  { key: 'security', title: '访问安全', description: '水印、身份证与 IP 限制', icon: 'i-lucide:shield-check' },
  { key: 'runtime', title: '运行参数', description: '限流阈值、会话与日志留存', icon: 'i-lucide:layout-dashboard' },
  { key: 'developer', title: '开发者模式', description: '旧接口与可信来源', icon: 'i-lucide:code-xml' },
  { key: 'department', title: '科室档案袋配色', description: '档案袋颜色规则', icon: 'i-lucide:palette' },
  { key: 'external-links', title: '外部链接', description: '维护“其他”导航入口', icon: 'i-lucide:link-2' },
  { key: 'appearance', title: '界面外观', description: '主题、导航与页面样式', icon: 'i-lucide:layout-dashboard' },
] as const

export function useUnifiedSettings() {
  const route = useRoute()
  const router = useRouter()
  const activeSection = ref<SettingsSection>('system')
  const canManage = computed(() => hasPermission('system:manage'))
  const loading = ref(false)
  const saving = ref(false)
  const confirmingOtherAction = ref(false)
  const actionPending = computed(() => saving.value || confirmingOtherAction.value)
  let disposed = false
  onScopeDispose(() => { disposed = true })
  /**
   * 是否已从服务器读到可保存的基线。读取成功前表单里只有默认值（或上一次成功读取的值），
   * 既不算修改，也不能作为条件写入的原值。
   */
  const loaded = ref(false)
  const loadError = ref('')
  const savedSnapshot = ref<Record<string, string>>({})
  const originals = ref<Record<string, string>>({})
  const needsCheck = ref(false)
  const conflicts = ref<{ key: string, label: string, before: string, server: string, mine: string }[]>([])
  const saveBlocked = computed(() => !canManage.value || needsCheck.value || conflicts.value.length > 0)
  const settings = ref<EffectiveSystemSettings>(createDefaultSystemSettings())

  const activeMeta = computed(() => settingsNavItems.find(item => item.key === activeSection.value)!)
  const isServerSettingSection = computed(() => [
    'system',
    'login-support',
    'documentation',
    'archive',
    'print',
    'security',
    'developer',
  ].includes(activeSection.value))
  const currentSnapshot = computed(() => serializeSystemSettings(settings.value))
  const changedKeys = computed(() => Object.keys(currentSnapshot.value).filter(key => currentSnapshot.value[key] !== savedSnapshot.value[key]))
  const isDirty = computed(() => loaded.value && changedKeys.value.length > 0)
  /** 保存前复核用的可读变更清单（字段中文名 + 旧值 → 新值）。 */
  const changedItems = computed(() => describeSettingChanges(
    changedKeys.value,
    currentSnapshot.value,
    savedSnapshot.value,
  ))
  const groupKeys = computed(() => sectionKeys(activeSection.value))
  const groupDirty = computed(() => changedItems.value.some(item => item.section === activeSection.value))
  const storedCount = computed(() => groupKeys.value.filter(key => originals.value[key] !== undefined).length)
  const developerModeChanged = computed(() => changedKeys.value.some(key => [
    'developerModeEnabled',
    'developerModeAllowedSources',
  ].includes(key)))
  const savedDeveloperModeEnabled = computed(() => savedSnapshot.value.developerModeEnabled === 'true')

  function isSettingsSection(value: unknown): value is SettingsSection {
    return settingsNavItems.some(item => item.key === value)
  }

  function acceptServer(settingsFromServer: EffectiveSystemSettings, raw: Record<string, string>) {
    originals.value = { ...raw }
    savedSnapshot.value = serializeSystemSettings(settingsFromServer)
    settings.value = { ...settingsFromServer }
    needsCheck.value = false
    conflicts.value = []
    loadError.value = ''
    loaded.value = true
  }

  /**
   * 放弃未保存的修改，把表单还原到最近一次保存／加载时的快照。
   * 设置页被 KeepAlive 缓存，离开再回来不会重新拉取设置，因此「放弃」必须自己回滚，
   * 否则被放弃的值会留在表单里，并可能在下一次保存时写进系统数据库。
   */
  function discardUnsavedChanges() {
    if (disposed || saving.value || loading.value || confirmingOtherAction.value) { return }
    settings.value = parseSystemSettings({ ...savedSnapshot.value })
    conflicts.value = []
  }

  async function loadSettings(showMessage = false): Promise<boolean> {
    loading.value = true
    try {
      const result = await loadEffectiveSystemSettings().catch(() => undefined)
      if (disposed) { return false }
      if (!result?.serverReachable) {
        // 回退值只供只读页面降级使用。已有服务器基线时保留当前表单与基线；首次失败由页面显示错误与重试。
        loadError.value = '系统设置读取失败'
        if (loaded.value || showMessage) { ElMessage.error('系统设置读取失败，当前内容未更新，请稍后重新加载') }
        return false
      }
      // 服务器可达但还没有任何设置（全新部署）时以默认值为基线，不采用可能来自其他会话的本地缓存。
      acceptServer(result.source === 'server' ? result.settings : createDefaultSystemSettings(), result.originals ?? {})
      if (showMessage) { ElMessage.success('设置已重新加载') }
      return true
    }
    finally {
      loading.value = false
    }
  }

  async function confirmDeveloperModeEnable() {
    if (!developerModeChanged.value || !settings.value.developerModeEnabled || savedDeveloperModeEnabled.value) { return true }
    try {
      await actionDialog.confirm(
        '启用后，只有配置的 IP 或网段才能通过本机 Nginx 以只读方式打开影像档案袋。请确认可信来源范围没有配置过大。',
        '确认启用开发者模式',
        { type: 'warning', confirmButtonText: '确认启用', cancelButtonText: '取消' },
      )
      return true
    }
    catch {
      return false
    }
  }

  function printChangeSummary() {
    if (!changedItems.value.some(item => item.section === 'print')) { return '' }
    // 未改动的另一套参数可以被独立保存，不能把旧页面上的值当作本次发布内容。
    const prefix = settings.value.archivePrintTemplate === 'double' ? 'archivePrintDouble' : 'archivePrintSingle'
    if (!changedKeys.value.some(key => key === 'archivePrintTemplate' || key.startsWith(prefix))) {
      return '本次打印设置仅调整备用打印模板，不切换全院默认模板。'
    }
    const layout = printTemplateLayout(settings.value)
    return `跟随全院的新预览将使用 A4 ${layout.perPage === 1 ? '单图' : '双图'}，${layout.orientation === 'portrait' ? '纵向' : '横向'}，四边 ${layout.margins.top} mm，${layout.autoRotate ? '自动旋转' : '不旋转'}，${layout.pageNumbers ? '显示页码' : '无页码'}。已打开的预览保持不变。`
  }

  /** 保存前列出本次修改，确认后才写入系统数据库。 */
  async function confirmSaveChanges(): Promise<boolean> {
    try {
      await actionDialog.confirm(
        `将保存下列分区的全部修改。其他终端下次读取时应用全院设置，个人阅读偏好继续保留。${printChangeSummary()}`,
        '确认保存设置',
        {
          confirmButtonText: '确认保存',
          cancelButtonText: '返回修改',
          details: changedItems.value,
          detailsCaption: `共 ${changedItems.value.length} 项修改 · ${settingsNavItems.filter(section => changedItems.value.some(item => item.section === section.key)).map(section => section.title).join('、')}`,
        },
      )
      return true
    }
    catch {
      return false
    }
  }

  // 回读真实快照，保留本地未提交的编辑，不将旧页面里的其他字段广播给全站。
  async function reconcile(submitted?: Record<string, string>, patch?: Record<string, string>): Promise<boolean> {
    const result = await loadEffectiveSystemSettings(true).catch(() => undefined)
    if (disposed) { return false }
    if (!result?.serverReachable) {
      needsCheck.value = true
      ElMessage.warning('暂时无法核对保存结果，已保留草稿。请重新核对后再操作。')
      return false
    }
    const raw = result.originals ?? {}
    const latest = result.source === 'server' ? result.settings : createDefaultSystemSettings()
    const server = serializeSystemSettings(latest)
    const saved = patch && Object.entries(patch).every(([key, value]) => raw[key] === value)
    const previous = savedSnapshot.value
    const draft = settings.value
    const live = currentSnapshot.value
    const retained = Object.keys(live).filter(key => live[key] !== previous[key] || (submitted && live[key] !== submitted[key]))
    acceptServer(latest, raw)
    for (const key of retained) {
      if (saved && submitted && live[key] === submitted[key]) { continue }
      Object.assign(settings.value, { [key]: draft[key as keyof EffectiveSystemSettings] })
    }
    if (saved) {
      window.dispatchEvent(new CustomEvent('mrr:login-page-settings-updated', {
        detail: { ...latest, systemAdminContactVisible: latest.systemAdminContactEnabled && latest.systemAdminPublicVisible },
      }))
      return true
    }
    conflicts.value = describeSettingChanges(retained, server, previous)
      .filter(item => live[item.key] !== server[item.key])
      .map(item => ({
        key: item.key,
        label: item.label,
        before: item.before,
        server: item.after,
        mine: formatSettingValue(item.key, live[item.key]),
      }))
    if (conflicts.value.length) { ElMessage.warning('其他管理员已修改相同设置，请核对差异') }
    else if (isDirty.value) { ElMessage.warning('已刷新服务器配置，保留了未保存的修改，请重新确认') }
    else { ElMessage.success('已核对，当前内容与服务器一致') }
    return false
  }

  async function checkLatest() {
    if (disposed || actionPending.value || loading.value) { return }
    loading.value = true
    try { await reconcile() }
    finally { loading.value = false }
  }

  function resolveConflict(key: string, useServer: boolean) {
    if (actionPending.value || loading.value || !conflicts.value.some(item => item.key === key)) { return }
    if (useServer) {
      const latest = parseSystemSettings(savedSnapshot.value)
      Object.assign(settings.value, { [key]: latest[key as keyof EffectiveSystemSettings] })
    }
    conflicts.value = conflicts.value.filter(item => item.key !== key)
  }

  async function handleSave(options: { confirmChanges?: boolean } = {}): Promise<boolean> {
    if (disposed || saving.value || loading.value || confirmingOtherAction.value) { return false }
    if (!loaded.value) {
      ElMessage.warning('系统设置尚未从服务器读取成功，请重新加载后再保存')
      return false
    }
    if (saveBlocked.value || !isDirty.value) { return false }
    const validationError = settingsValidationError(settings.value)
    if (validationError) {
      ElMessage.warning(validationError)
      return false
    }

    // Reserve the operation and its exact payload before either confirmation.
    const snapshot = { ...currentSnapshot.value }
    const payload = Object.fromEntries(changedKeys.value.map(key => [key, snapshot[key]]))
    const expected = expectedValues(changedKeys.value, originals.value, snapshot)
    const developerChangeRequested = developerModeChanged.value
    const unchanged = () => Object.keys(snapshot).every(key => currentSnapshot.value[key] === snapshot[key])
    saving.value = true
    try {
      if (options.confirmChanges !== false && isDirty.value && !await confirmSaveChanges()) { return false }
      if (disposed || !unchanged()) {
        if (!disposed) { ElMessage.warning('确认期间设置已变化，请重新确认后保存') }
        return false
      }
      if (!await confirmDeveloperModeEnable()) { return false }
      if (disposed || !unchanged()) {
        if (!disposed) { ElMessage.warning('确认期间设置已变化，请重新确认后保存') }
        return false
      }

      await saveSystemSettings(payload, expected)
      if (disposed || !await reconcile(snapshot, payload)) { return false }
      ElMessage.success(developerChangeRequested
        ? `开发者模式配置已保存，当前状态：${snapshot.developerModeEnabled === 'true' ? '启用' : '关闭'}`
        : '系统设置已保存')
      return true
    }
    catch (error) {
      if (disposed) { return false }
      const status = getRequestErrorStatus(error) ?? Number((error as { code?: unknown })?.code)
      if (status === 409) {
        await reconcile(snapshot)
      }
      else if (status >= 400 && status < 500 && status !== 408) {
        ElMessage.error(getRawRequestErrorMessage(error, '设置未保存，请核对后重试'))
      }
      else {
        needsCheck.value = true
        ElMessage.warning('保存结果待核实，已保留草稿。请先核对最新值。')
      }
      return false
    }
    finally {
      saving.value = false
    }
  }

  async function handleReset(mode: 'group' | 'all' | 'discard' = 'group') {
    if (disposed || !loaded.value || actionPending.value || loading.value || saveBlocked.value || !isServerSettingSection.value) { return }
    const section = activeSection.value
    const all = mode === 'all'
    const discard = mode === 'discard'
    const target = all ? '全部普通分区' : `「${activeMeta.value.title}」`
    const source = discard ? parseSystemSettings(savedSnapshot.value) : createDefaultSystemSettings()
    const keys = all ? Object.keys(source) as (keyof EffectiveSystemSettings)[] : groupKeys.value
    const details = describeSettingChanges(keys, serializeSystemSettings(source), currentSnapshot.value)
    if (!details.length) { ElMessage.info(all ? '各分区均为默认值' : '本组已是默认值'); return }
    const summary = all
      ? '将重置系统信息、登录与支持、帮助与文档、档案浏览、打印与导出、访问安全和开发者模式。目录路由等独立面板保持不变。'
      : `仅修改${target}草稿，其他分区和独立设置保持不变。`
    confirmingOtherAction.value = true
    try {
      await actionDialog.confirm(discard ? `放弃${target}未保存的修改，回到上次读取的值？` : `${summary}保存后才生效。`, discard ? '放弃本组修改' : `恢复${target}默认值`, {
        type: 'warning',
        confirmButtonText: discard ? '确认放弃' : '确认恢复',
        cancelButtonText: '取消',
        details,
        detailsCaption: `影响 ${details.length} 项`,
      })
      if (disposed || activeSection.value !== section) { return }
      Object.assign(settings.value, Object.fromEntries(keys.map(key => [key, source[key]])))
      ElMessage.info(discard ? '已放弃本组修改' : '已恢复默认值，保存后生效')
    }
    catch {
      // 取消时保留全部草稿。
    }
    finally {
      confirmingOtherAction.value = false
    }
  }

  async function handleReload() {
    if (disposed || saving.value || loading.value || confirmingOtherAction.value) { return }
    confirmingOtherAction.value = true
    try {
      if (isDirty.value) {
        try {
          await actionDialog.confirm('重新加载会丢弃当前未保存修改，是否继续？', '重新加载设置', {
            type: 'warning',
            confirmButtonText: '继续加载',
            cancelButtonText: '取消',
          })
        }
        catch { return }
      }
      if (!disposed) { await loadSettings(true) }
    }
    finally {
      confirmingOtherAction.value = false
    }
  }

  async function selectSection(section: SettingsSection) {
    activeSection.value = section
    await router.replace({ query: { ...route.query, section } })
  }

  watch(() => route.query.section, (value) => {
    if (isSettingsSection(value)) { activeSection.value = value }
  })

  onMounted(() => {
    if (isSettingsSection(route.query.section)) { activeSection.value = route.query.section }
    void loadSettings()
  })

  return {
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
    groupDirty,
    storedCount,
    groupKeys,
    canManage,
    saveBlocked,
    conflicts,
    needsCheck,
    checkLatest,
    resolveConflict,
    isDirty,
    isServerSettingSection,
    selectSection,
    printChangeSummary,
    handleSave,
    handleReload,
    handleReset,
    discardUnsavedChanges,
  }
}
