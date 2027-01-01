<script setup lang="ts">
import type {
  ExportCenterJob,
  IntegritySummary,
  MaintenanceStatus,
  OperationAuditEntry,
  OperationsDiagnosticRun,
  OperationsOverview,
  PermissionMatrix,
  ReadinessSnapshot,
} from '@/api/modules/operations'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  disableMaintenanceMode,
  enableMaintenanceMode,
  getDeploymentReadiness,
  getExportCenter,
  getIntegritySummary,
  getMaintenanceStatus,
  getOperationAudit,
  getOperationsDiagnosticReport,
  getOperationsOverview,
  getPermissionMatrix,
  runOperationsDiagnostics,
  savePermissionMatrixSnapshot,
} from '@/api/modules/operations'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrSegmentedTabs from '@/components/MrrSegmentedTabs/index.vue'
import MrrSummaryDialog from '@/components/MrrSummaryDialog/index.vue'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { httpStatusTone } from '@/constants/http-status'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import { databaseCheckDrainMessage } from '@/utils/database-check-drain'
import { formatDurationSeconds, formatFileSize, formatDateTime as formatTime } from '@/utils/display-format'
import { hasAnyPermission, hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import DiagnosticsTab from './components/DiagnosticsTab.vue'
import ExportTaskTable from './components/ExportTaskTable.vue'
import IntegrityPanel from './components/IntegrityPanel.vue'
import NginxConfigurationCard from './components/NginxConfigurationCard.vue'
import NginxRuntimeCard from './components/NginxRuntimeCard.vue'
import OperationsHistoryCard from './components/OperationsHistoryCard.vue'
import StorageCircuitHistoryCard from './components/StorageCircuitHistoryCard.vue'
import DeliveryStatusCard from './DeliveryStatusCard.vue'

import { useImageDiagnosis } from './use-image-diagnosis'

defineOptions({ name: 'OperationsCenterPage' })

const route = useRoute()
const router = useRouter()
const canRead = computed(() => hasPermission('system:read'))
const validTabs = new Set(['overview', 'diagnostics', 'image', 'integrity', 'tasks', 'permissions', 'maintenance', 'audit'])
function resolveTab(tab: unknown) {
  if (!canRead.value) { return 'overview' }
  if (tab === 'image' && (!hasPermission('system:manage') || !hasPermission('record:read'))) { return 'overview' }
  if (tab === 'audit' && !hasPermission('log:read')) { return 'overview' }
  if (tab === 'diagnostics' && !hasPermission('system:manage')) { return 'overview' }
  if (tab === 'tasks' && !hasPermission('record:read')) { return 'overview' }
  if (tab === 'permissions' && !hasPermission('role:read')) { return 'overview' }
  return typeof tab === 'string' && validTabs.has(tab) ? tab : 'overview'
}
const activeTab = ref(resolveTab(route.query.tab))
const maintenanceTabs = new Set(['maintenance', 'permissions'])
const isMaintenance = computed(() => maintenanceTabs.has(activeTab.value))
const workspaceOptions = [
  { value: 'diagnosis', label: '运维诊断' },
  { value: 'maintenance', label: '维护操作' },
]

const loading = reactive({
  overview: false,
  diagnostics: false,
  report: false,
  image: false,
  content: false,
  integrity: false,
  tasks: false,
  permissions: false,
  maintenance: false,
  audit: false,
})

const overview = ref<OperationsOverview>()
const overviewFailed = ref(false)
const dashboardWidthProbe = ref<HTMLElement>()
const dashboardWidth = useLayoutWidth(dashboardWidthProbe)
const compactDashboard = computed(() => dashboardWidth.value > 0 && dashboardWidth.value < 850)
const narrowDashboard = computed(() => dashboardWidth.value > 0 && dashboardWidth.value < 520)
const detailsExpanded = ref(false)
const showDetails = computed(() => activeTab.value === 'overview' && dashboardWidth.value > 0
  && (!narrowDashboard.value || detailsExpanded.value))
// Keep filters and observations when an already opened panel collapses on resize.
const detailsMounted = ref(false)
watch(showDetails, (visible) => {
  if (visible) { detailsMounted.value = true }
}, { flush: 'sync' })
const networkChanges = ref<string[]>([])
let overviewRequest: Promise<void> | undefined
const userStore = useUserStore()
const canManage = computed(() => canRead.value && hasPermission('system:manage'))
const canViewTasks = computed(() => canRead.value && hasPermission('record:read'))
const canViewLogs = computed(() => canRead.value && hasPermission('log:read'))
const storageSection = ref<HTMLElement>()
const historySection = ref<HTMLElement>()
const nginxSection = ref<HTMLElement>()
const storageSource = ref('')
const investigationLinks = computed(() => [
  { path: '/runtime-errors', label: '运行错误', description: '按错误组和请求 ID 查看异常原因' },
  { path: '/response-analysis', label: '接口性能', description: '查看耗时趋势与慢接口排行' },
  { path: '/logs', label: '访问日志', description: '按请求 ID 追溯访问记录' },
].filter((link) => {
  const permissions = router.resolve(link.path).meta.auth
  return Array.isArray(permissions) && hasAnyPermission(permissions)
}))
let investigationFrame: number | undefined
async function focusInvestigation(section: 'history' | 'storage' | 'nginx', source = '') {
  if (section === 'storage') { storageSource.value = source }
  if (narrowDashboard.value) { detailsExpanded.value = true }
  await nextTick()
  const target = { history: historySection, storage: storageSection, nginx: nginxSection }[section].value
  if (!target?.isConnected) { return }
  target.focus({ preventScroll: true })
  // 视口收窄后，前面的卡片和表格会连续多帧重排。按实际位置稳定后再定位，
  // 并保留用户期间的滚动或焦点切换。持续变化的面板也只等待有限时间。
  const initialScroll = window.scrollY
  const deadline = performance.now() + 450
  let previousTop: number | undefined
  let stableFrames = 0
  function alignWhenStable(now: number) {
    investigationFrame = undefined
    if (!target?.isConnected || document.activeElement !== target || window.scrollY !== initialScroll) { return }
    const top = Math.round(target.getBoundingClientRect().top)
    stableFrames = top === previousTop ? stableFrames + 1 : 0
    previousTop = top
    if (stableFrames >= 2 || now >= deadline) {
      target.scrollIntoView({ block: 'start' })
      return
    }
    investigationFrame = requestAnimationFrame(alignWhenStable)
  }
  if (investigationFrame !== undefined) { cancelAnimationFrame(investigationFrame) }
  investigationFrame = requestAnimationFrame(alignWhenStable)
}

const quickLinks = computed(() => (overview.value?.quickLinks || []).filter((link) => {
  const permissions = router.resolve(link.path).meta.auth
  return Array.isArray(permissions) && hasAnyPermission(permissions) && !investigationLinks.value.some(item => item.path === link.path)
}))
const diagnosticRun = ref<OperationsDiagnosticRun>()
const readiness = ref<ReadinessSnapshot>()
const maintenance = ref<MaintenanceStatus>()
const maintenanceError = ref('')
const permissionError = ref('')
const canSaveSnapshot = computed(() => canManage.value && hasPermission('role:read'))
const operationPending = ref(false)
let operationGeneration = 0
let pageActive = true
function operationContext() {
  const generation = operationGeneration
  const epoch = userStore.sessionEpoch
  return () => pageActive && canRead.value && userStore.isSessionVerified && generation === operationGeneration && epoch === userStore.sessionEpoch
}
onActivated(() => {
  if (pageActive) { return }
  pageActive = true
  activeTab.value = resolveTab(route.query.tab)
  void loadTab(activeTab.value)
})

const canDiagnose = computed(() => canManage.value && canViewTasks.value)
const { imageForm, imageDiagnosis, contentVerification, contentError, contentStatusLabels, runImageDiagnosis, runContentVerification }
  = useImageDiagnosis(activeTab, canDiagnose, loading)

const integrity = ref<IntegritySummary>()
const integrityFailed = ref(false)
const exportJobs = ref<ExportCenterJob[]>([])
const taskFailed = ref(false)
const taskWarning = computed(() => {
  if (!taskFailed.value) { return overviewFailed.value ? '全局统计刷新失败，显示上次快照' : '' }
  return exportJobs.value.length ? '任务列表刷新失败，当前数据可能已过期' : '任务列表读取失败，请重新核对权限并刷新'
})
const taskLabels: Record<string, string> = {
  PENDING: '等待中',
  PROCESSING: '处理中',
  SUCCESS: '已完成',
  FAILED: '失败',
  CANCELLED: '已取消',
  EXPIRED: '已过期',
}
const endpointKeyword = ref('')
const exportStatus = ref('')
let taskGeneration = 0
const auditError = ref('')
const auditEntries = ref<OperationAuditEntry[]>([])
const permissionMatrix = ref<PermissionMatrix>()
// Discard old reads without releasing the separate guard on pending writes.
function invalidateTabReads() {
  if (investigationFrame !== undefined) { cancelAnimationFrame(investigationFrame) }
  investigationFrame = undefined
  operationGeneration++
  overviewRequest = undefined
  loading.overview = false
  loading.integrity = false
  loading.permissions = false
  loading.maintenance = false
  loading.audit = false
  taskGeneration++
  loading.tasks = false
  exportJobs.value = []
  taskFailed.value = false
  auditEntries.value = []
  auditError.value = ''
}
function invalidateOperationContext() {
  invalidateTabReads()
  overview.value = undefined
  overviewFailed.value = false
  networkChanges.value = []
  diagnosticRun.value = undefined
  detailsExpanded.value = false
  detailsMounted.value = false
  integrity.value = undefined
  integrityFailed.value = false
  storageSource.value = ''
  endpointKeyword.value = ''
  exportStatus.value = ''
  maintenance.value = undefined
  readiness.value = undefined
  permissionMatrix.value = undefined
  maintenanceError.value = ''
  permissionError.value = ''
}
watch([canRead, () => userStore.token, () => userStore.sessionEpoch, () => userStore.isSessionVerified, canManage, canViewTasks, canViewLogs, () => hasPermission('role:read')], () => {
  invalidateOperationContext()
  activeTab.value = resolveTab(activeTab.value)
}, { flush: 'sync' })
watch(activeTab, (_, previous) => {
  invalidateTabReads()
  if (previous === 'overview') { detailsMounted.value = false }
  if (previous === 'maintenance') {
    maintenance.value = undefined
    maintenanceError.value = ''
  }
  if (previous === 'permissions') {
    permissionMatrix.value = undefined
    permissionError.value = ''
  }
}, { flush: 'sync' })
function leavePage() {
  pageActive = false
  invalidateOperationContext()
}
onDeactivated(leavePage)
onBeforeUnmount(leavePage)

const filteredEndpoints = computed(() => {
  const endpoints = permissionMatrix.value?.endpoints || []
  const keyword = endpointKeyword.value.trim().toLowerCase()
  if (!keyword) {
    return endpoints
  }
  return endpoints.filter(item => [item.key, item.operation, item.requiredPermissions.join(',')]
    .some(value => value.toLowerCase().includes(keyword)))
})

const filteredExportJobs = computed(() => {
  if (!exportStatus.value) {
    return exportJobs.value
  }
  return exportJobs.value.filter(item => item.status === exportStatus.value)
})

const circuitLabels: Record<string, string> = { OPEN: '熔断冷却', HALF_OPEN_ACTIVE: '探针进行中', HALF_OPEN_READY: '等待探针', CLOSED: '未熔断', UNOBSERVED: '尚无请求' }
const circuitPriority: Record<string, number> = { OPEN: 0, HALF_OPEN_ACTIVE: 1, HALF_OPEN_READY: 2, CLOSED: 3, UNOBSERVED: 4 }
const networkSources = computed(() => Object.entries(overview.value?.networkRuntime || {}).map(([kind, source]) => ({
  kind,
  ...source,
  nodes: [...source.nodes].sort((a, b) => (circuitPriority[a.state] ?? 5) - (circuitPriority[b.state] ?? 5) || a.ordinal - b.ordinal),
})).sort((a, b) => (circuitPriority[a.nodes[0]?.state] ?? 5) - (circuitPriority[b.nodes[0]?.state] ?? 5) || b.waiting - a.waiting))
const storageHistory = computed(() => {
  const sources = [
    { kind: 'NAS', nodes: overview.value?.nasRuntime?.nodes || [] },
    ...networkSources.value,
  ]
  const nodes = sources.flatMap(source => source.nodes.map(node => ({ kind: source.kind, ...node })))
  const totals = nodes.reduce((acc, node) => ({
    opened: acc.opened + (node.history?.opened ?? 0),
    recovered: acc.recovered + (node.history?.recovered ?? 0),
    probes: acc.probes + (node.history?.probes ?? 0),
  }), { opened: 0, recovered: 0, probes: 0 })
  const events = nodes.flatMap(node => (node.history?.events || []).map(event => ({ ...event, kind: node.kind, ordinal: node.ordinal })))
    .sort((a, b) => b.at.localeCompare(a.at) || b.sequence - a.sequence)
  const end = Date.parse(overview.value?.generatedAt || '')
  const buckets = Array.from({ length: 6 }, (_, i) => {
    const from = end - (6 - i) * 300000
    const to = from + 300000
    const items = events.filter((event) => {
      const time = Date.parse(event.at)
      return time >= from && (i === 5 ? time <= to : time < to)
    })
    return { label: `${30 - i * 5}–${25 - i * 5} 分钟前`, opened: items.filter(event => event.type === 'OPENED').length, recovered: items.filter(event => event.type === 'RECOVERED').length }
  })
  return { ...totals, events: events.slice(0, 12), buckets, available: nodes.some(node => typeof node.history?.opened === 'number') }
})
const storageEventLabels: Record<string, string> = { OPENED: '进入熔断', PROBE_STARTED: '开始半开探针', METADATA_ONLY: '仅元数据成功', RECOVERED: '节点恢复' }
const storageEventAdvice: Record<string, string> = { OPENED: '检查源站、网络和实际占用；不要强制释放未关闭资源。', PROBE_STARTED: '等待探针实际结果，避免重复回源。', METADATA_ONLY: '仍需验证正文读取，不能据此判定恢复。', RECOVERED: '继续观察许可和后续读取，确认现场恢复。' }
const overviewChecks = computed(() => overview.value?.readiness.checks || [])
const indexCapacity = computed(() => overviewChecks.value.find(check => check.code === 'scan-code-key-indexes')?.details)
function capacityValue(key: string, bytes = false) {
  const value = indexCapacity.value?.[key]
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? (bytes ? formatFileSize(value) : formatNumber(value)) : '未取得'
}
const indexState = computed(() => (({ READY: '已就绪', MISSING: '缺失或无效', BELOW_THRESHOLD: '低于建议阈值' } as Record<string, string>)[String(indexCapacity.value?.state)] || '未知'))
const failedReadinessChecks = computed(() => overviewChecks.value.filter(check => !check.passed)
  .sort((a, b) => Number(b.severity === 'CRITICAL') - Number(a.severity === 'CRITICAL')))
const criticalChecks = computed(() => failedReadinessChecks.value.filter(check => check.severity === 'CRITICAL'))
const issueTitle = computed(() => overviewFailed.value ? '上次待处理问题' : '待处理问题')
const issueTone = computed(() => {
  if (overviewFailed.value || !failedReadinessChecks.value.length) { return undefined }
  return criticalChecks.value.length ? 'danger' : 'warning'
})
const issueBreakdown = computed(() => {
  const critical = criticalChecks.value.length
  const warnings = failedReadinessChecks.value.length - critical
  return [critical && `严重 ${formatNumber(critical)}`, warnings && `警告 ${formatNumber(warnings)}`].filter(Boolean).join(' · ')
})
const taskCounts = computed(() => overview.value?.taskSummary.counts || {})
const tasksAvailable = computed(() => overview.value?.taskSummary.available === true)
function taskValue(value?: number) {
  return tasksAvailable.value && value != null ? formatNumber(value) : '不可用'
}
const taskStates = [
  { code: 'PENDING', label: '等待', status: 'warning' },
  { code: 'PROCESSING', label: '处理中', status: undefined },
  { code: 'SUCCESS', label: '成功', status: 'success' },
  { code: 'FAILED', label: '失败', status: 'exception' },
] as const
const taskTotal = computed(() => taskStates.reduce((sum, state) => sum + (taskCounts.value[state.code] || 0), 0))

const heapUsage = computed(() => {
  const { heapUsedBytes: used, heapMaxBytes: max } = overview.value?.runtime ?? {}
  if (used == null || max == null || !Number.isFinite(used) || !Number.isFinite(max) || used < 0 || max <= 0) { return undefined }
  return Math.min(100, Number(((used / max) * 100).toFixed(1)))
})

function formatNumber(value?: number) {
  return new Intl.NumberFormat('zh-CN').format(Number(value || 0))
}

function modeLabel(mode?: ReadinessSnapshot['mode']) {
  if (mode === 'READ_WRITE') {
    return '正常读写'
  }
  if (mode === 'READ_ONLY_MAINTENANCE') {
    return '主动维护只读'
  }
  return '自动只读降级'
}

function modeType(mode?: ReadinessSnapshot['mode']): 'success' | 'danger' | 'warning' {
  if (mode === 'READ_WRITE') {
    return 'success'
  }
  if (mode === 'READ_ONLY_MAINTENANCE') {
    return 'warning'
  }
  return 'danger'
}

function loadOverview() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified) { return Promise.resolve() }
  if (overviewRequest) {
    return overviewRequest
  }
  loading.overview = true
  const request: Promise<void> = getOperationsOverview()
    .then((snapshot) => {
      if (overviewRequest !== request) { return }
      const previous = overview.value?.networkRuntime
      networkChanges.value = Object.entries(snapshot.networkRuntime || {}).flatMap(([kind, source]) => {
        const before = previous?.[kind as keyof typeof previous]
        if (!before || before.nodes.length !== source.nodes.length) {
          return []
        }
        // Compare aggregate counts, not opaque ordinals across configuration changes.
        const states = ['OPEN', 'HALF_OPEN_ACTIVE', 'HALF_OPEN_READY']
        const count = (nodes: typeof source.nodes, state: string) => nodes.filter(node => node.state === state).length
        return states.some(state => count(before.nodes, state) !== count(source.nodes, state)) ? [kind] : []
      })
      overview.value = snapshot
      readiness.value = snapshot.readiness
      overviewFailed.value = false
    })
    .catch((error) => {
      if (overviewRequest !== request) { return }
      if (isSessionAccessDenied(error)) { invalidateOperationContext() }
      overviewFailed.value = true
    })
    .finally(() => {
      if (overviewRequest === request) {
        loading.overview = false
        overviewRequest = undefined
      }
    })
  overviewRequest = request
  return request
}

async function runFullDiagnostic() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || !canManage.value || loading.diagnostics || loading.overview) {
    return
  }
  const current = operationContext()
  loading.diagnostics = true
  try {
    const result = await runOperationsDiagnostics()
    if (!current() || !canManage.value) { return }
    diagnosticRun.value = result
    ElMessage.success('全面体检已完成')
    await loadOverview()
  }
  catch (error) {
    if (!current()) { return }
    if (isSessionAccessDenied(error)) { diagnosticRun.value = undefined }
    ElMessage.error('全面体检失败，请重新核对')
  }
  finally {
    loading.diagnostics = false
  }
}

async function downloadDiagnosticReport() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || !canManage.value || loading.report) { return }
  const current = operationContext()
  loading.report = true
  try {
    const report = await getOperationsDiagnosticReport()
    if (!current() || !canManage.value) { return }
    const content = JSON.stringify(report, null, 2)
    const blob = new Blob([content], { type: 'application/json;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `mrr-diagnostic-${new Date().toISOString().replace(/[:.]/g, '-')}.json`
    document.body.appendChild(link)
    try { link.click() }
    finally {
      link.remove()
      URL.revokeObjectURL(url)
    }
    ElMessage.success('诊断报告已导出')
  }
  catch (error) {
    if (!current()) { return }
    if (isSessionAccessDenied(error)) { diagnosticRun.value = undefined }
    ElMessage.error('诊断报告导出失败，请稍后重试')
  }
  finally {
    loading.report = false
  }
}

async function loadIntegrity() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || loading.integrity) { return }
  const current = operationContext()
  integrityFailed.value = false
  loading.integrity = true
  try {
    const result = await getIntegritySummary()
    if (current()) { integrity.value = result }
  }
  catch {
    if (!current()) { return }
    integrity.value = undefined
    integrityFailed.value = true
  }
  finally {
    if (current()) { loading.integrity = false }
  }
}

async function loadTasks() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || !canViewTasks.value || activeTab.value !== 'tasks') { return }
  const current = operationContext()
  const generation = ++taskGeneration
  loading.tasks = true
  try {
    const jobs = await getExportCenter(200)
    if (!current() || generation !== taskGeneration) { return }
    if (!Array.isArray(jobs)) { throw new Error('任务列表响应无效') }
    exportJobs.value = jobs
    taskFailed.value = false
    // A request started before the list refresh may describe an older state.
    overviewRequest = undefined
    await loadOverview()
  }
  catch (error) {
    if (!current() || generation !== taskGeneration) { return }
    if (isSessionAccessDenied(error)) { exportJobs.value = [] }
    taskFailed.value = true
  }
  finally {
    if (generation === taskGeneration) { loading.tasks = false }
  }
}

async function loadPermissions() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || !hasPermission('role:read') || loading.permissions || operationPending.value) { return }
  const current = operationContext()
  loading.permissions = true
  permissionError.value = ''
  try {
    const matrix = await getPermissionMatrix(true)
    if (current()) { permissionMatrix.value = matrix }
  }
  catch {
    if (current()) {
      permissionMatrix.value = undefined
      permissionError.value = '权限矩阵读取失败，请重新加载'
    }
  }
  finally {
    if (current()) { loading.permissions = false }
  }
}

async function savePermissionSnapshot() {
  if (!pageActive || !canSaveSnapshot.value || activeTab.value !== 'permissions'
    || operationPending.value || loading.permissions || !permissionMatrix.value) { return }
  const context = operationContext()
  const current = () => context() && canSaveSnapshot.value && activeTab.value === 'permissions'
  operationPending.value = true
  let saved = false
  try {
    const version = await actionDialog.prompt('请输入权限矩阵版本名称', '保存权限版本', {
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputPlaceholder: '例如 v0.7.0-before',
      inputValidator: value => Boolean(value && value.trim()) || '版本名称不能为空',
    }).then(result => result.value).catch(() => '')
    if (!version?.trim() || !current()) { return }
    await savePermissionMatrixSnapshot(version.trim())
    if (!current()) { return }
    ElMessage.success('权限矩阵快照已保存')
    saved = true
  }
  catch {
    if (current()) {
      permissionMatrix.value = undefined
      permissionError.value = '快照保存结果未核对，请刷新权限矩阵'
    }
  }
  finally {
    operationPending.value = false
  }
  if (saved && current()) { await loadPermissions() }
}

async function loadMaintenance(refresh = false) {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || operationPending.value || loading.maintenance) { return }
  const current = operationContext()
  loading.maintenance = true
  maintenanceError.value = ''
  try {
    const [maintenanceStatus, readinessStatus] = await Promise.all([
      getMaintenanceStatus(),
      getDeploymentReadiness(refresh && canManage.value),
    ])
    if (current()) {
      maintenance.value = maintenanceStatus
      readiness.value = readinessStatus
    }
  }
  catch {
    if (current()) {
      maintenance.value = undefined
      readiness.value = undefined
      maintenanceError.value = '维护状态读取失败，请重新检查'
    }
  }
  finally {
    if (current()) { loading.maintenance = false }
  }
}

function canChangeMaintenance(enabled: boolean) {
  return pageActive && userStore.isSessionVerified && canManage.value
    && activeTab.value === 'maintenance' && !operationPending.value && !loading.maintenance
    && maintenance.value?.enabled === enabled && !maintenanceError.value
}

async function enableMaintenance() {
  if (!canChangeMaintenance(false)) { return }
  const context = operationContext()
  const current = () => context() && canManage.value && activeTab.value === 'maintenance'
  operationPending.value = true
  try {
    const reason = await actionDialog.prompt('请输入本次维护原因', '进入主动维护模式', {
      confirmButtonText: '进入维护模式',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：数据库升级、批量数据修复',
      inputValidator: value => Boolean(value && value.trim()) || '维护原因不能为空',
      type: 'warning',
    }).then(result => result.value).catch(() => '')
    if (!reason?.trim() || !current() || maintenance.value?.enabled !== false) { return }
    const status = await enableMaintenanceMode(reason.trim())
    if (!current()) { return }
    if (status?.enabled !== true) { throw new Error('未确认维护状态') }
    maintenance.value = status
    ElMessage.warning('系统已进入主动维护只读模式')
    await overviewRequest
    if (current()) {
      readiness.value = undefined
      await loadOverview()
    }
  }
  catch {
    if (current()) {
      maintenance.value = undefined
      readiness.value = undefined
      maintenanceError.value = '维护操作结果未核对，请重新检查'
    }
  }
  finally {
    operationPending.value = false
  }
}

async function disableMaintenance(event: MouseEvent) {
  if (!canChangeMaintenance(true)) { return }
  const context = operationContext()
  const current = () => context() && canManage.value && activeTab.value === 'maintenance'
  const trigger = event.currentTarget instanceof HTMLElement ? event.currentTarget : null
  operationPending.value = true
  let restoreFocus = false
  try {
    try {
      await actionDialog.confirm(
        '关闭主动维护模式不会绕过数据库、磁盘、Nginx 或 OSS 故障导致的自动降级。是否继续？',
        '退出主动维护模式',
        { type: 'warning', confirmButtonText: '确认退出', cancelButtonText: '取消' },
      )
    }
    catch {
      restoreFocus = true
      return
    }
    if (!current() || maintenance.value?.enabled !== true) { return }
    const status = await disableMaintenanceMode()
    if (!current()) { return }
    if (status?.enabled !== false) { throw new Error('未确认维护状态') }
    maintenance.value = status
    ElMessage.success('主动维护模式已关闭')
    await overviewRequest
    if (current()) {
      readiness.value = undefined
      await loadOverview()
    }
  }
  catch {
    if (current()) {
      maintenance.value = undefined
      readiness.value = undefined
      maintenanceError.value = '维护操作结果未核对，请重新检查'
    }
  }
  finally {
    operationPending.value = false
    if (restoreFocus) {
      await nextTick()
      if (current() && trigger?.isConnected) { trigger.focus({ preventScroll: true }) }
    }
  }
}

async function loadAudit() {
  if (!pageActive || !canRead.value || !userStore.isSessionVerified || !canViewLogs.value || activeTab.value !== 'audit' || loading.audit) { return }
  const current = operationContext()
  loading.audit = true
  try {
    const entries = await getOperationAudit(100)
    if (!current() || !canViewLogs.value) { return }
    if (!Array.isArray(entries)) { throw new Error('审计列表响应无效') }
    auditEntries.value = entries
    auditError.value = ''
  }
  catch (error) {
    if (!current()) { return }
    if (isSessionAccessDenied(error)) { auditEntries.value = [] }
    auditError.value = auditEntries.value.length ? '操作审计刷新失败，显示上次结果' : '操作审计读取失败，请重新核对权限并刷新'
  }
  finally {
    if (current()) { loading.audit = false }
  }
}

async function navigate(path: string) {
  await router.push(path)
}

async function selectTab(tab: string) {
  if (resolveTab(tab) !== tab) { return }
  const switching = isMaintenance.value !== maintenanceTabs.has(tab)
  activeTab.value = tab
  const target = { query: { ...route.query, tab }, hash: route.hash }
  const failure = await (switching ? router.push(target) : router.replace(target))
  if (!pageActive || activeTab.value !== tab) { return }
  if (failure) {
    syncRoute()
    return
  }
  await loadTab(tab)
}

function changeWorkspace(value: string | number | boolean) {
  void selectTab(value === 'maintenance' ? 'maintenance' : 'overview')
}

async function loadTab(tab: string) {
  if (tab === 'overview' && !overview.value) {
    await loadOverview()
  }
  if (tab === 'integrity' && !integrity.value) {
    await loadIntegrity()
  }
  if (tab === 'tasks') {
    await loadTasks()
  }
  if (tab === 'permissions' && !permissionMatrix.value) {
    await loadPermissions()
  }
  if (tab === 'maintenance') {
    await loadMaintenance()
  }
  if (tab === 'audit' && auditEntries.value.length === 0) {
    await loadAudit()
  }
}

function syncRoute() {
  if (!pageActive || route.path !== '/operations-center') { return }
  const tab = resolveTab(route.query.tab)
  if (tab === activeTab.value) { return }
  activeTab.value = tab
  void loadTab(tab)
}
watch(() => [route.path, route.query.tab], syncRoute)
onMounted(() => loadTab(activeTab.value))
</script>

<template>
  <MrrPageShell compact class="operations-center">
    <MrrPageHeader
      title="运维诊断中心"
      :description="isMaintenance ? '核对维护状态与权限变化，确认后再执行操作。' : '查看运行状态、排查异常并追踪操作记录。'"
    >
      <template #badge>
        <MrrStatusTag v-if="activeTab !== 'overview' && readiness && !operationPending && (activeTab !== 'maintenance' || maintenance)" :tone="modeType(readiness.mode)" :label="modeLabel(readiness.mode)" />
        <MrrSummaryDialog
          v-if="canRead && activeTab === 'overview' && storageHistory.available"
          title="存储事件概览" description="进程内累计次数，服务重启后清空。"
          :busy="loading.overview" :message="overviewFailed ? '刷新失败，显示上次快照。' : ''"
        >
          <MrrMetricCard tone="danger" icon="i-lucide:shield-alert" label="进入熔断次数" :value="storageHistory.opened" />
          <MrrMetricCard icon="i-lucide:activity" label="半开探针次数" :value="storageHistory.probes" />
          <MrrMetricCard icon="i-lucide:refresh-cw" label="恢复次数" tone="green" :value="storageHistory.recovered" />
          <MrrMetricCard icon="i-lucide:history" label="最近展示的事件数" tone="slate" :value="storageHistory.events.length" />
          <template #note>
            最近事件最多展示 12 条。累计次数包含此前的事件，与列表条数口径不同。
          </template>
        </MrrSummaryDialog>
        <MrrSummaryDialog
          v-if="canRead && canViewTasks && activeTab === 'tasks'"
          title="后台任务概览" :description="`全局快照 · ${overview?.generatedAt ? formatTime(overview.generatedAt) : '尚无快照'}`"
          :busy="loading.tasks" :message="taskWarning"
        >
          <MrrMetricCard icon="i-lucide:list-todo" label="等待与处理中" tone="warning" :value="taskValue(overview?.taskSummary.active)" />
          <MrrMetricCard icon="i-lucide:circle-x" label="失败" tone="danger" :value="taskValue(overview?.taskSummary.failed)" />
          <MrrMetricCard icon="i-lucide:clock" label="等待" tone="amber" :value="taskValue(taskCounts.PENDING)" />
          <MrrMetricCard icon="i-lucide:activity" label="处理中" :value="taskValue(taskCounts.PROCESSING)" />
          <MrrMetricCard icon="i-lucide:circle-check" label="已完成" tone="green" :value="taskValue(taskCounts.SUCCESS)" />
          <MrrMetricCard icon="i-lucide:list" label="列表匹配任务" tone="slate" :value="taskFailed ? '不可用' : filteredExportJobs.length" />
          <template #note>
            等待与处理中为合计。列表只筛选最近 200 条任务，不影响全局统计。
          </template>
        </MrrSummaryDialog>
        <MrrSummaryDialog
          v-if="canRead && canManage && activeTab === 'diagnostics' && diagnosticRun"
          title="全面体检概览" :description="`最近完成 · ${formatTime(diagnosticRun.completedAt)}`" :busy="loading.diagnostics"
        >
          <MrrMetricCard icon="i-lucide:clipboard-check" label="检查总数" :value="diagnosticRun.summary.total" />
          <MrrMetricCard icon="i-lucide:circle-check" label="通过" tone="green" :value="diagnosticRun.summary.passed" />
          <MrrMetricCard icon="i-lucide:circle-x" label="严重故障" tone="danger" :value="diagnosticRun.summary.critical" />
          <MrrMetricCard icon="i-lucide:triangle-alert" label="警告" tone="warning" :value="diagnosticRun.summary.warnings" />
          <MrrMetricCard icon="i-lucide:list" label="未通过" tone="amber" :value="diagnosticRun.summary.failed ?? '未知'" />
          <MrrMetricCard icon="i-lucide:activity" label="体检时运行模式" compact-value :value="diagnosticRun.mode ? modeLabel(diagnosticRun.mode) : '未知'" />
          <template #note>
            本次结果对应体检完成时的快照。检查明细与处理建议保留在全面体检页。
          </template>
        </MrrSummaryDialog>
      </template>
      <template v-if="canRead" #workspace>
        <el-segmented
          data-workspace-switch="operations" aria-label="运维工作区"
          :model-value="isMaintenance ? 'maintenance' : 'diagnosis'" :options="workspaceOptions"
          @update:model-value="changeWorkspace"
        />
      </template>
      <template v-if="canRead && !isMaintenance && (canManage || activeTab === 'overview')" #actions>
        <el-button v-if="canManage" :loading="loading.report" @click="downloadDiagnosticReport">
          导出诊断报告
        </el-button>
        <el-button v-if="activeTab === 'overview'" :loading="loading.overview" :disabled="loading.diagnostics || loading.maintenance" @click="loadOverview">
          刷新看板
        </el-button>
        <el-button v-if="canManage && activeTab !== 'diagnostics'" type="primary" :loading="loading.diagnostics" :disabled="loading.overview" @click="runFullDiagnostic">
          一键全面体检
        </el-button>
      </template>
    </MrrPageHeader>
    <el-alert v-if="!canRead" type="warning" title="当前会话无运维查看权限" :closable="false" />
    <MrrSegmentedTabs v-else :key="String(isMaintenance)" :model-value="activeTab" label="运维诊断视图" class="diagnostics-tabs" sticky @update:model-value="selectTab(String($event))">
      <el-tab-pane v-if="!isMaintenance" label="运维总览" name="overview">
        <div class="overview-dashboard" :class="{ 'overview-dashboard--compact': compactDashboard, 'overview-dashboard--wide': dashboardWidth >= 1500 }" :aria-busy="loading.overview">
          <!-- 表格和滚动条改变高度时不触发宽度观察。 -->
          <span ref="dashboardWidthProbe" class="dashboard-width-probe" aria-hidden="true" />
          <el-alert
            v-if="overviewFailed && overview"
            title="刷新失败，当前为上次成功数据"
            type="warning"
            :closable="false"
            show-icon
          >
            请重试刷新看板。若服务不可达，请在服务器查看 Windows 服务日志。
          </el-alert>
          <AppLoading v-if="!overview && loading.overview" type="card" :cols="3" />
          <AppError v-else-if="!overview && overviewFailed" message="无法获取状态，请重试刷新看板。若服务不可达，请在服务器查看 Windows 服务日志。" @retry="loadOverview" />

          <template v-if="overview">
            <el-alert
              v-if="overviewFailed || overview.readiness.readOnly || overview.readiness.automaticReadOnly || overview.readiness.maintenanceReadOnly"
              :title="overviewFailed ? `上次记录：${modeLabel(overview.readiness.mode)}` : modeLabel(overview.readiness.mode)"
              :type="overviewFailed ? 'info' : overview.readiness.mode === 'READ_ONLY_DEGRADED' ? 'error' : overview.readiness.readOnly ? 'warning' : 'success'"
              :closable="false"
              show-icon
            >
              <p v-if="!overviewFailed && overview.readiness.automaticReadOnly">
                自动只读降级：{{ criticalChecks[0] ? `${criticalChecks[0].name}检查未通过` : '关键依赖状态待确认' }}。
              </p>
              <p v-if="!overviewFailed && overview.readiness.maintenanceReadOnly">
                主动维护已开启，业务写入暂停。
              </p>
            </el-alert>
            <div class="snapshot-times">
              <strong v-if="!overviewFailed && !overview.readiness.readOnly">当前允许业务写入。</strong>
              <span>总览快照 {{ formatTime(overview.generatedAt) }}</span>
              <span>依赖检查 {{ overviewChecks.length ? formatTime(overview.readiness.checkedAt) : '等待首次检查' }}</span>
            </div>

            <section class="mrr-metric-grid mrr-metric-grid--four mrr-metric-grid--mobile-compact overview-metrics" aria-label="核心指标">
              <MrrMetricCard :label="overviewFailed ? '上次运行模式' : '运行模式'" icon="i-lucide:activity" compact-value :value="modeLabel(overview.readiness.mode)" :value-tone="overviewFailed ? undefined : modeType(overview.readiness.mode)" />
              <MrrMetricCard
                :label="overviewFailed ? '上次待处理检查' : '待处理检查'"
                icon="i-lucide:clipboard-check"
                :tone="issueTone ?? 'slate'"
                :value-tone="issueTone"
                :value="overviewChecks.length ? formatNumber(failedReadinessChecks.length) : '待检查'"
                :suffix="issueBreakdown"
                :anchor="failedReadinessChecks.length ? '#operations-issues' : undefined"
              />
              <MrrMetricCard
                label="活跃导出任务"
                icon="i-lucide:list-checks"
                tone="teal"
                :value="tasksAvailable ? formatNumber(overview.taskSummary.active) : '不可用'"
                :note="tasksAvailable ? `等待 ${formatNumber(taskCounts.PENDING)} · 处理中 ${formatNumber(taskCounts.PROCESSING)}` : '暂未取得统计数据'"
              />
              <MrrMetricCard
                label="近 24 小时 5xx"
                icon="i-lucide:triangle-alert"
                :value="overview.recentServerErrorsAvailable ? formatNumber(overview.recentServerErrors) : '不可用'"
                :value-tone="!overviewFailed && overview.recentServerErrorsAvailable && overview.recentServerErrors > 0 ? 'danger' : undefined"
                :action-label="canViewLogs ? '查看日志' : undefined"
                @activate="navigate('/logs')"
              />
            </section>

            <section class="overview-priority" aria-label="当前问题与运行状态">
              <div class="two-column-layout overview-signals">
                <MrrSectionCard
                  id="operations-issues" class="investigation-region mrr-focus-surface"
                  role="region" tabindex="-1" :aria-label="issueTitle"
                  :title="issueTitle"
                  :description="overviewChecks.length ? `严重问题优先 · 检查于 ${formatTime(overview.readiness.checkedAt)}` : undefined"
                >
                  <AppEmpty
                    v-if="failedReadinessChecks.length === 0"
                    :icon="overviewChecks.length ? 'i-lucide:circle-check' : 'i-lucide:hourglass'"
                    :description="overviewChecks.length ? '最近检查无未通过项目' : '等待首次依赖检查'"
                  />
                  <div v-else class="issue-list">
                    <div v-for="check in failedReadinessChecks" :key="check.code" class="issue-row">
                      <div>
                        <strong>{{ check.name }}</strong>
                        <p>{{ check.message }}</p>
                      </div>
                      <MrrStatusTag :tone="check.severity === 'CRITICAL' ? 'danger' : 'warning'" :label="check.severity === 'CRITICAL' ? '严重' : '警告'" />
                      <el-button v-if="canManage" text type="primary" @click="selectTab('diagnostics')">
                        查看体检
                      </el-button>
                    </div>
                  </div>
                  <p v-if="failedReadinessChecks.length && !canManage" class="overview-hint">
                    请联系有运维管理权限的人员执行全面体检。
                  </p>
                </MrrSectionCard>

                <MrrSectionCard title="后端运行">
                  <dl class="runtime-facts">
                    <dt>应用版本</dt><dd>{{ overview.runtime.applicationVersion || '未知' }}</dd>
                    <dt>启动时间</dt><dd>{{ formatTime(overview.runtime.startedAt) }}</dd>
                    <dt>运行时长</dt><dd>{{ formatDurationSeconds(overview.runtime.uptimeMs == null ? undefined : overview.runtime.uptimeMs / 1000) }}</dd>

                    <dt>JVM 堆内存</dt><dd>{{ overview.runtime.heapUsedBytes == null || overview.runtime.heapUsedBytes < 0 ? '未知' : formatFileSize(overview.runtime.heapUsedBytes) }} / {{ overview.runtime.heapMaxBytes > 0 ? formatFileSize(overview.runtime.heapMaxBytes) : '上限未知' }}</dd>
                  </dl>
                  <el-progress v-if="heapUsage != null" aria-label="JVM 堆内存使用率" :percentage="heapUsage" />
                </MrrSectionCard>
              </div>

              <MrrSectionCard title="故障排查入口" description="从不同证据来源进入专用页面；时间范围及采样口径各自独立，不自动推断故障原因。">
                <div class="investigation-grid" :class="{ 'investigation-grid--narrow': narrowDashboard }">
                  <el-button v-for="link in investigationLinks" :key="link.path" text class="investigation-link" @click="navigate(link.path)">
                    <span><strong>{{ link.label }}</strong><small>{{ link.description }}</small></span>
                    <FaIcon name="i-lucide:arrow-up-right" aria-hidden="true" />
                  </el-button>
                  <el-button text class="investigation-link" @click="focusInvestigation('storage')">
                    <span><strong>存储异常</strong><small>查看已采集的熔断与恢复事件</small></span>
                    <FaIcon name="i-lucide:arrow-down" aria-hidden="true" />
                  </el-button>
                  <el-button text class="investigation-link" @click="focusInvestigation('history')">
                    <span><strong>运行历史</strong><small>比较相邻采样与运行状态变化</small></span>
                    <FaIcon name="i-lucide:arrow-down" aria-hidden="true" />
                  </el-button>
                  <el-button text class="investigation-link" @click="focusInvestigation('nginx')">
                    <span><strong>网关诊断</strong><small>检查网关配置与运行观测</small></span>
                    <FaIcon name="i-lucide:arrow-down" aria-hidden="true" />
                  </el-button>
                </div>
              </MrrSectionCard>

              <div class="two-column-layout overview-checks">
                <MrrSectionCard title="依赖检查" description="最近一次部署就绪检查">
                  <el-table :data="overviewChecks" empty-text="等待首次依赖检查">
                    <el-table-column v-bind="tableSequenceColumn()" />
                    <el-table-column prop="name" label="检查项" />
                    <el-table-column label="状态" width="100" class-name="mrr-table-status-column">
                      <template #default="{ row }">
                        <MrrStatusTag :tone="row.passed ? 'success' : row.severity === 'CRITICAL' ? 'danger' : 'warning'" :label="row.passed ? '通过' : '未通过'" />
                      </template>
                    </el-table-column>
                  </el-table>
                </MrrSectionCard>

                <MrrSectionCard title="导出任务状态" description="横条表示所列四种状态中的占比">
                  <template v-if="canViewTasks" #actions>
                    <el-button text type="primary" @click="selectTab('tasks')">
                      查看任务
                    </el-button>
                  </template>
                  <div v-if="tasksAvailable" class="overview-task-states">
                    <div v-for="state in taskStates" :key="state.code">
                      <div class="task-state-label">
                        <span>{{ state.label }}</span>
                        <strong>{{ formatNumber(taskCounts[state.code]) }}</strong>
                      </div>
                      <el-progress
                        :aria-label="`${state.label}任务占比`"
                        :percentage="taskTotal ? Math.round((taskCounts[state.code] || 0) / taskTotal * 100) : 0"
                        :show-text="false"
                        :status="state.status"
                      />
                    </div>
                  </div>
                  <p v-else>
                    暂未取得导出任务统计。
                  </p>
                </MrrSectionCard>
              </div>
            </section>

            <el-button v-if="narrowDashboard" :aria-expanded="detailsExpanded" @click="detailsExpanded = !detailsExpanded">
              {{ detailsExpanded ? '收起历史与网关详情' : '展开历史与网关详情' }}
            </el-button>
            <section v-if="detailsMounted" v-show="showDetails" ref="historySection" class="investigation-region mrr-focus-surface" tabindex="-1" aria-label="运行历史排查区">
              <OperationsHistoryCard />
            </section>
            <section v-if="detailsMounted" v-show="showDetails" ref="storageSection" class="investigation-region mrr-focus-surface" tabindex="-1" aria-label="存储事件排查区">
              <StorageCircuitHistoryCard v-model:source="storageSource" />
            </section>
            <section v-if="detailsMounted" v-show="showDetails" ref="nginxSection" class="investigation-region overview-pair mrr-focus-surface" tabindex="-1" aria-label="网关诊断区">
              <NginxConfigurationCard />
              <NginxRuntimeCard />
            </section>

            <MrrSectionCard v-if="indexCapacity" title="编号索引与容量" description="最近一次数据库目录快照 · 非服务器磁盘余量">
              <div class="mrr-metric-grid">
                <MrrMetricCard icon="i-lucide:database" label="索引状态" compact-value :value="indexState" />
                <MrrMetricCard icon="i-lucide:scan-line" label="估算扫描记录" compact-value :value="capacityValue('estimatedRows')" />
                <MrrMetricCard icon="i-lucide:hard-drive" label="扫描表及索引" compact-value :value="capacityValue('totalBytes', true)" />
                <MrrMetricCard icon="i-lucide:database" label="两索引容量参考" compact-value :value="capacityValue('twoIndexReferenceBytes', true)" />
              </div>
              <p class="overview-hint">
                容量参考按三千万合成实测换算，不是可用空间或峰值上限；部署前需在服务器核验各卷、WAL 和临时空间。
              </p>
            </MrrSectionCard>

            <div v-if="overview.nasRuntime || overview.networkRuntime" class="overview-pair">
              <MrrSectionCard v-if="overview.nasRuntime" title="NAS 节点运行状态" description="本进程被动观测 · 不主动探测网络或文件">
                <p>
                  全局许可 {{ overview.nasRuntime.inUse }} / {{ overview.nasRuntime.limit }}<template v-if="overview.nasRuntime.waiting !== undefined">
                    · 等待约 {{ overview.nasRuntime.waiting }}
                  </template>
                </p>
                <AppEmpty v-if="!overview.nasRuntime.nodes.length" description="未配置 NAS 节点" />
                <div v-else class="issue-list">
                  <div v-for="node in overview.nasRuntime.nodes" :key="node.ordinal" class="issue-row">
                    <div><strong>节点 {{ node.ordinal }}</strong><p>实际占用 {{ node.inUse }} / {{ node.limit }}</p></div>
                    <MrrStatusTag :tone="node.state === 'OPEN' ? 'danger' : node.state === 'CLOSED' ? 'info' : 'warning'" :label="({ CLOSED: '未熔断', OPEN: '熔断冷却', HALF_OPEN_READY: '等待探针', HALF_OPEN_ACTIVE: '探针进行中' })[node.state]" />
                  </div>
                </div>
                <el-button text type="primary" @click="focusInvestigation('storage', 'NAS')">
                  查看 NAS 历史事件
                </el-button>
                <p class="overview-hint">
                  编号按配置键排序，不显示节点名或路径；未熔断不等于现场可用。
                </p>
              </MrrSectionCard>

              <MrrSectionCard v-if="overview.networkRuntime" title="网络影像来源" description="异常节点优先 · 应用许可与 OSS SDK 采样分开显示">
                <template v-if="overviewFailed">
                  <el-alert title="以下为上次成功快照" type="info" :closable="false" />
                </template>
                <p v-if="!overviewFailed && networkChanges.length" class="overview-hint" role="status">
                  较上次成功快照，熔断或半开数量变化：{{ networkChanges.join('、') }}
                </p>
                <div class="issue-list">
                  <div v-for="source in networkSources" :key="source.kind" class="issue-row network-runtime-row">
                    <div>
                      <strong>{{ source.kind }}</strong>
                      <p>应用许可 {{ source.inUse }} / {{ source.limit }} · 等待约 {{ source.waiting }}</p>
                      <p v-if="!source.nodes.length">
                        未配置节点
                      </p>
                      <p v-if="source.kind === 'OSS'">
                        <template v-if="source.poolSample?.sampledAt">
                          SDK 最近采样：租用 {{ source.poolSample.leased }} / {{ source.poolSample.max }} · 可用 {{ source.poolSample.available }} · 等待 {{ source.poolSample.pending }} · {{ formatTime(source.poolSample.sampledAt) }}
                        </template>
                        <template v-else>
                          SDK 池尚无有效采样
                        </template>
                      </p>
                    </div>
                    <div class="network-node-tags">
                      <el-button text type="primary" @click="focusInvestigation('storage', source.kind)">
                        查看 {{ source.kind }} 历史事件
                      </el-button>
                      <MrrStatusTag v-for="node in source.nodes" :key="node.ordinal" :tone="node.state === 'OPEN' ? 'danger' : node.state.startsWith('HALF_OPEN') ? 'warning' : 'info'" :label="`节点 ${node.ordinal} · ${circuitLabels[node.state] || '未知'}`" />
                    </div>
                  </div>
                </div>
                <p class="overview-hint">
                  未熔断不等于现场健康。HTTP/Nginx 的 JDK 客户端不提供连接池内部实时指标，以上许可并非 TCP 连接数；OSS 为请求时采样，非实时池状态。
                </p>
                <el-button v-if="canViewLogs" text type="primary" @click="navigate('/logs')">
                  查看运行日志
                </el-button>
                <el-button v-if="canManage" text type="primary" @click="selectTab('diagnostics')">
                  查看体检
                </el-button>
              </MrrSectionCard>
            </div>

            <div class="overview-pair">
              <MrrSectionCard v-if="storageHistory.available" title="存储异常事件" description="进程内累计计数与最近事件 · 重启清空，非持久审计">
                <div v-if="storageHistory.events.length" class="storage-trend">
                  <p class="overview-hint">
                    最近 30 分钟已保留事件（每 5 分钟，非完整统计）
                  </p>
                  <div v-for="bucket in storageHistory.buckets" :key="bucket.label" class="storage-trend-row">
                    <span>{{ bucket.label }}</span>
                    <el-tag type="danger" effect="plain">
                      熔断 {{ bucket.opened }}
                    </el-tag>
                    <el-tag type="success" effect="plain">
                      恢复 {{ bucket.recovered }}
                    </el-tag>
                  </div>
                </div>
                <AppEmpty v-if="!storageHistory.events.length" description="本进程暂无熔断事件" />
                <div v-else class="issue-list">
                  <div v-for="event in storageHistory.events" :key="`${event.kind}-${event.ordinal}-${event.sequence}`" class="issue-row">
                    <div>
                      <strong>{{ event.kind }} 节点 {{ event.ordinal }} · {{ storageEventLabels[event.type] }}</strong>
                      <p>{{ formatTime(event.at) }} · {{ storageEventAdvice[event.type] }}</p>
                    </div>
                    <MrrStatusTag :tone="event.type === 'OPENED' ? 'danger' : event.type === 'RECOVERED' ? 'success' : 'warning'" :label="storageEventLabels[event.type]" />
                  </div>
                </div>
                <p class="overview-hint">
                  每节点保留最近 16 条，合计展示最近 12 条。累计次数不是故障率；重启前记录和未采样事件不可恢复。
                </p>
              </MrrSectionCard>

              <DeliveryStatusCard :mode="overview.imageDeliveryMode" :mode-stale="overviewFailed" />
            </div>

            <MrrSectionCard v-if="quickLinks.length" title="运维快捷入口">
              <div class="overview-links">
                <el-button v-for="link in quickLinks" :key="link.path" plain @click="navigate(link.path)">
                  {{ link.label }}
                </el-button>
              </div>
            </MrrSectionCard>
          </template>
        </div>
      </el-tab-pane>

      <el-tab-pane v-if="!isMaintenance && canManage" label="全面体检" name="diagnostics">
        <DiagnosticsTab
          :run="diagnosticRun"
          :can-manage="canManage"
          :running="loading.diagnostics"
          :overview-loading="loading.overview"
          @run="runFullDiagnostic"
          @navigate="navigate"
        />
      </el-tab-pane>

      <el-tab-pane v-if="!isMaintenance && canDiagnose" label="图片来源诊断" name="image">
        <!-- 条件区补标题与说明，与本页其他分区卡同一层级；原来是一张无标题的 el-card，只有三个输入框。 -->
        <MrrSectionCard title="诊断目标">
          <el-form :model="imageForm" inline class="diagnosis-form">
            <el-form-item label="病案号">
              <el-input v-model="imageForm.bah" clearable placeholder="输入病案号" />
            </el-form-item>
            <el-form-item label="上架号">
              <el-input v-model="imageForm.sjh" clearable placeholder="输入上架号" />
            </el-form-item>
            <el-form-item label="图片 ID">
              <el-input-number v-model="imageForm.imageId" :min="1" controls-position="right" />
            </el-form-item>
            <el-form-item class="diagnosis-actions">
              <el-button type="primary" :loading="loading.image" @click="runImageDiagnosis">
                开始诊断
              </el-button>
              <el-button :disabled="!imageForm.imageId || loading.image" :loading="loading.content" @click="runContentVerification">
                校验单张正文
              </el-button>
            </el-form-item>
          </el-form>
        </MrrSectionCard>
        <MrrSectionCard v-if="contentVerification || contentError" title="单张正文校验" description="最多读取 8 MiB（另读 1 字节判断超限），仅反映本次受控来源，不代表整案完整性。">
          <el-alert v-if="contentError" type="error" :title="contentError" :closable="false" />
          <template v-else-if="contentVerification">
            <MrrStatusTag :tone="contentVerification.status === 'VERIFIED' ? 'success' : 'warning'" :label="contentStatusLabels[contentVerification.status] || '未知结果'" />
            <p class="overview-hint">
              读取 {{ formatNumber(contentVerification.bytesRead) }} 字节 · {{ formatTime(contentVerification.checkedAt) }}
            </p>
          </template>
        </MrrSectionCard>
        <template v-if="imageDiagnosis">
          <p class="overview-hint" role="status">
            本次诊断目标 · {{ [imageForm.bah.trim() && `病案号 ${imageForm.bah.trim()}`, imageForm.sjh.trim() && `上架号 ${imageForm.sjh.trim()}`, imageForm.imageId && `图片 ID ${imageForm.imageId}`].filter(Boolean).join(' · ') }}
          </p>
          <section class="mrr-metric-grid mrr-metric-grid--three metric-row">
            <MrrMetricCard
              icon="i-lucide:scan-eye"
              label="诊断结果"
              compact-value
              :value="imageDiagnosis.found ? '找到图片' : '未找到图片'"
              :value-tone="imageDiagnosis.found ? 'success' : 'danger'"
            />
            <MrrMetricCard icon="i-lucide:folder-search" label="最终来源" compact-value :value="imageDiagnosis.selectedSource || '-'" />
            <MrrMetricCard icon="i-lucide:undo-2" label="回退原因" compact-value :value="imageDiagnosis.fallbackReason || '未发生回退'" />
          </section>
          <MrrSectionCard class="section-card" title="解析与回退过程">
            <el-timeline>
              <el-timeline-item v-for="step in imageDiagnosis.steps" :key="step.code" :type="step.success ? 'success' : 'danger'" :hollow="!step.success">
                <div class="timeline-title">
                  <strong>{{ step.code }}</strong><span>{{ step.message }}</span>
                </div>
                <pre v-if="Object.keys(step.details || {}).length" class="detail-json">{{ JSON.stringify(step.details, null, 2) }}</pre>
              </el-timeline-item>
            </el-timeline>
          </MrrSectionCard>
        </template>
      </el-tab-pane>

      <el-tab-pane v-if="!isMaintenance" label="病案数据完整性" name="integrity">
        <IntegrityPanel :integrity="integrity" :loading="loading.integrity" :failed="integrityFailed" @refresh="loadIntegrity" />
      </el-tab-pane>

      <el-tab-pane v-if="!isMaintenance && canViewTasks" label="后台任务" name="tasks">
        <div class="toolbar-row">
          <div class="toolbar-actions">
            <el-select id="operations-task-status" v-model="exportStatus" clearable placeholder="全部" class="export-status-filter mrr-single-select" aria-label="任务状态">
              <template #prefix>
                <label for="operations-task-status" class="mrr-filter-prefix">任务状态</label>
              </template>
              <el-option v-for="(label, status) in taskLabels" :key="status" :label="label" :value="status" />
            </el-select>
            <el-button plain @click="navigate('/oss-migration')">
              OSS 迁移管理
            </el-button>
          </div>
          <el-button :loading="loading.tasks" @click="loadTasks">
            刷新
          </el-button>
        </div>
        <el-alert v-if="taskWarning" type="warning" :closable="false" :title="taskWarning" />
        <p class="overview-hint">
          全局统计 · {{ overview?.generatedAt ? formatTime(overview.generatedAt) : '尚无快照' }} · 列表仅筛选最近 200 条任务。下载尝试按受理请求计，续传分段分别计数，断流也可能计入，不代表完整接收。只读模式或记录失败时不保证计入。
        </p>
        <ExportTaskTable v-if="!taskFailed || exportJobs.length" :jobs="filteredExportJobs" :task-labels="taskLabels" />
      </el-tab-pane>

      <el-tab-pane v-if="isMaintenance && hasPermission('role:read')" label="权限矩阵" name="permissions">
        <div class="toolbar-row">
          <el-input v-model="endpointKeyword" clearable aria-label="搜索接口、操作或权限" placeholder="接口、操作或权限" class="endpoint-filter">
            <template #prefix>
              <FaIcon name="i-lucide:search" aria-hidden="true" />
            </template>
          </el-input>
          <div class="toolbar-actions">
            <el-tag v-if="permissionMatrix?.previousVersion" type="info">
              上一版本：{{ permissionMatrix.previousVersion }}
            </el-tag>
            <el-tag v-if="permissionMatrix?.diff.available" :type="permissionMatrix.diff.changes.length ? 'warning' : 'success'">
              变化 {{ permissionMatrix.diff.changes.length }} 项
            </el-tag>
            <el-button v-if="canSaveSnapshot" :disabled="operationPending || loading.permissions || !permissionMatrix" @click="savePermissionSnapshot">
              保存版本快照
            </el-button>
            <el-button :loading="loading.permissions" :disabled="operationPending" @click="loadPermissions">
              刷新
            </el-button>
          </div>
        </div>
        <AppError v-if="permissionError" :message="permissionError" @retry="loadPermissions" />
        <el-table v-else :data="filteredEndpoints" border max-height="600">
          <el-table-column v-bind="tableSequenceColumn()" fixed />
          <el-table-column prop="method" label="方法" width="90" fixed />
          <el-table-column prop="path" label="接口" min-width="216" show-overflow-tooltip fixed />
          <el-table-column prop="operation" label="操作" min-width="144" show-overflow-tooltip />
          <el-table-column prop="policy" label="策略" width="128" />
          <el-table-column label="所需权限" min-width="148">
            <template #default="scope">
              {{ scope.row.requiredPermissions.join(', ') || '-' }}
            </template>
          </el-table-column>
          <el-table-column v-for="role in permissionMatrix?.roles || []" :key="role.code" :label="role.name || role.code" width="110" align="center" class-name="mrr-table-status-column">
            <template #default="scope">
              <el-tag :type="scope.row.roleAccess[role.code] ? 'success' : 'info'" effect="plain">
                {{ scope.row.roleAccess[role.code] ? '允许' : '拒绝' }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <MrrSectionCard v-if="permissionMatrix?.diff.available && permissionMatrix.diff.changes.length" class="section-card" title="与上一版本的差异">
          <el-table :data="permissionMatrix.diff.changes" border>
            <el-table-column v-bind="tableSequenceColumn()" />
            <el-table-column prop="type" label="变化" width="110" />
            <el-table-column prop="key" label="接口" min-width="300" />
          </el-table>
        </MrrSectionCard>
      </el-tab-pane>

      <el-tab-pane v-if="isMaintenance" label="维护模式" name="maintenance">
        <div class="toolbar-row">
          <span>主动维护用于版本升级、数据库维护和批量修复；自动降级由关键依赖检查独立控制。</span>
          <div class="toolbar-actions">
            <MrrStatusTag
              v-if="maintenance && readiness && !operationPending"
              :tone="readiness.automaticReadOnly ? 'danger' : 'success'"
              :label="readiness.automaticReadOnly ? '自动降级已触发' : '自动降级未触发'"
            />
            <el-button :loading="loading.maintenance" :disabled="operationPending" @click="loadMaintenance(true)">
              {{ canManage ? '重新检查' : '刷新状态' }}
            </el-button>
          </div>
        </div>
        <AppError v-if="maintenanceError" :message="maintenanceError" @retry="loadMaintenance(true)" />
        <AppLoading v-else-if="!maintenance && loading.maintenance" type="stats" :cols="3" />
        <AppEmpty v-else-if="!maintenance" description="维护状态尚未核对，请重新检查" />
        <el-alert
          v-else-if="maintenance"
          :title="maintenance?.enabled ? '主动维护模式已启用' : '主动维护模式未启用'"
          :type="maintenance?.enabled ? 'warning' : 'success'"
          :closable="false"
          show-icon
        >
          <template #default>
            <p>{{ loading.maintenance || operationPending ? '正在核对一键检查状态，请勿停机。' : databaseCheckDrainMessage(maintenance.databaseCheck) }}</p>
            <p v-if="maintenance?.enabled">
              原因：{{ maintenance.reason || '计划维护' }}；操作人：{{ maintenance.updatedBy || '-' }}；时间：{{ formatTime(maintenance.updatedAt) }}
            </p>
            <p v-else>
              系统是否允许写入仍取决于自动部署就绪检查。
            </p>
          </template>
        </el-alert>
        <MrrSectionCard class="section-card" title="维护操作" description="所有操作通过现有访问日志保留 requestId、用户和结果">
          <template #actions>
            <div class="toolbar-actions">
              <el-button v-if="canManage && maintenance?.enabled === false" type="warning" :disabled="operationPending || loading.maintenance" @click="enableMaintenance">
                进入维护模式
              </el-button>
              <el-button v-else-if="canManage && maintenance?.enabled === true" type="success" :disabled="operationPending || loading.maintenance" @click="disableMaintenance">
                退出主动维护
              </el-button>
            </div>
          </template>
          <el-alert v-if="readiness?.automaticReadOnly" title="当前同时存在自动只读降级。即使退出主动维护，系统仍会保持只读。" type="error" :closable="false" show-icon />
          <div class="issue-list maintenance-checks">
            <div v-for="check in readiness?.checks || []" :key="check.code" class="issue-row">
              <div><strong>{{ check.name }}</strong><p>{{ check.message }}</p></div>
              <MrrStatusTag :tone="check.passed ? 'success' : check.severity === 'CRITICAL' ? 'danger' : 'warning'" :label="check.passed ? '通过' : check.severity" />
            </div>
          </div>
        </MrrSectionCard>
      </el-tab-pane>

      <el-tab-pane v-if="!isMaintenance && canViewLogs" label="操作审计" name="audit">
        <div class="toolbar-row">
          <span>展示运维中心的写操作、失败请求和对应 requestId。</span>
          <div class="toolbar-actions">
            <el-button plain @click="navigate('/logs')">
              打开完整日志
            </el-button>
            <el-button :loading="loading.audit" @click="loadAudit">
              刷新
            </el-button>
          </div>
        </div>
        <el-alert v-if="auditError" type="warning" :title="auditError" :closable="false" />
        <el-table v-if="!auditError || auditEntries.length" :data="auditEntries" border max-height="640">
          <el-table-column v-bind="tableSequenceColumn()" />
          <el-table-column prop="access_time" label="时间" width="180">
            <template #default="scope">
              {{ formatTime(scope.row.access_time) }}
            </template>
          </el-table-column>
          <el-table-column prop="username" label="操作人" width="130" />
          <el-table-column prop="client_ip" label="来源 IP" width="150" />
          <el-table-column prop="method" label="方法" width="90" />
          <el-table-column prop="request_uri" label="运维操作" min-width="280" show-overflow-tooltip />
          <el-table-column prop="request_id" label="requestId" min-width="210" show-overflow-tooltip />
          <el-table-column prop="execute_time" label="耗时(ms)" width="110" />
          <el-table-column prop="error_message" label="错误" min-width="180" show-overflow-tooltip />
          <el-table-column label="结果" width="100" fixed="right" class-name="mrr-table-status-column">
            <template #default="scope">
              <MrrStatusTag :tone="httpStatusTone(scope.row.response_status)" :label="String(scope.row.response_status || '-')" />
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </MrrSegmentedTabs>
  </MrrPageShell>
</template>

<style scoped>
/* stylelint-disable order/properties-order, media-feature-range-notation */
.operations-center {
  min-height: 100%;
}

.toolbar-row,
.toolbar-actions,
.check-row,
.issue-row,
.check-title-line {
  display: flex;
  align-items: center;
}

.toolbar-row,
.check-row,
.issue-row {
  justify-content: space-between;
}

.toolbar-actions,
.check-title-line {
  gap: var(--mrr-space-2);
}

.toolbar-row,
.issue-row p,
.check-copy > p {
  color: var(--mrr-muted-foreground);
}

.issue-row p,
.check-copy > p {
  margin: var(--mrr-space-1) 0 0;
}

.diagnostics-tabs {
  --mrr-segmented-sticky-bg: var(--mrr-card);

  padding: var(--mrr-space-3) var(--mrr-card-inset) var(--mrr-card-inset);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  background: var(--mrr-card);
}

.diagnostics-tabs > :deep(.el-tabs__content) {
  padding-top: var(--mrr-space-4);
}

.overview-dashboard {
  position: relative;
}

.dashboard-width-probe {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 0;
  pointer-events: none;
}

.overview-dashboard,
.overview-task-states {
  display: grid;
  gap: var(--mrr-space-4);
}

.investigation-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--mrr-space-2);
}

.overview-dashboard--compact .investigation-grid {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.overview-dashboard .investigation-grid--narrow {
  grid-template-columns: minmax(0, 1fr);
}

.investigation-grid .investigation-link {
  justify-content: space-between;
  height: auto;
  min-height: 58px;
  margin: 0;
  padding: var(--mrr-space-3);
  white-space: normal;
  border: 1px solid transparent;
}

.investigation-grid .investigation-link:hover,
.investigation-grid .investigation-link:focus-visible {
  background: var(--mrr-muted);
  border-color: var(--el-color-primary);
}

.investigation-grid .investigation-link:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.investigation-link :deep(> span) {
  justify-content: space-between;
  width: 100%;
  min-width: 0;
}

.investigation-link :deep(span > span) {
  display: grid;
  gap: var(--mrr-space-1);
  min-width: 0;
  text-align: left;
}

.investigation-link small {
  font-size: var(--mrr-font-size-xs);
  font-weight: normal;
  color: var(--mrr-muted-foreground);
}

.investigation-region {
  min-width: 0;

  /* 排查入口跳转时给吸顶的 36px 标签条、上下内边距和标题留空。 */
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + 36px + var(--mrr-space-2) + var(--mrr-space-3));
}

.overview-pair {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
}

.overview-dashboard--wide {
  .overview-priority {
    grid-template-columns: minmax(0, 53fr) minmax(0, 47fr);
  }

  .overview-signals {
    grid-template-columns: minmax(0, 1.1fr) minmax(0, 0.9fr);
    align-items: stretch;
  }

  .overview-checks,
  .overview-pair > :only-child {
    grid-column: 1 / -1;
  }

  .overview-pair {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    align-items: start;
  }
}

.runtime-facts {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: var(--mrr-space-3);
  margin: 0 0 var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
}

.runtime-facts dd {
  margin: 0;
  text-align: end;
  overflow-wrap: anywhere;
}

.snapshot-times,
.runtime-facts dt {
  color: var(--el-text-color-secondary);
  font-size: var(--mrr-font-size-sm);
}

.snapshot-times strong {
  color: var(--el-text-color-regular);
  margin-inline-end: auto;
}

.snapshot-times,
.task-state-label {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-4);
}

.task-state-label {
  justify-content: space-between;
  margin-block-end: var(--mrr-space-2);
}

.overview-hint {
  margin-block-start: var(--mrr-space-3);
}

/* 指标组统一使用 MrrMetricCard，只保留与页面节奏相关的间距。 */
.metric-row {
  margin-top: var(--mrr-space-4);
}

.two-column-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) minmax(320px, 0.75fr);
  gap: var(--mrr-space-4);
  align-items: start;
}

.two-column-layout > * {
  min-width: 0;
}

.overview-priority {
  display: grid;
  gap: var(--mrr-space-4);
  align-content: start;
  min-width: 0;
}

.overview-dashboard--compact .two-column-layout {
  grid-template-columns: minmax(0, 1fr);
}

.section-card,
.diagnostic-list {
  margin-top: var(--mrr-space-4);
}

.issue-list,
.diagnostic-list {
  display: grid;
  gap: var(--mrr-space-3);
}

.issue-row {
  gap: var(--mrr-space-3);
  align-items: start;
  padding: var(--mrr-space-3) 0;
  border-bottom: 1px solid var(--mrr-border);
}

.issue-row > div {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.issue-row > .mrr-status-tag,
.issue-row > .el-button {
  flex: none;
}

.issue-row:first-child {
  padding-top: 0;
}

.issue-row:last-child {
  padding-bottom: 0;
  border-bottom: 0;
}

.overview-links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
}

.overview-links .el-button {
  margin: 0;
}

.export-status-filter.mrr-single-select {
  flex: 0 1 216px;
  width: min(100%, 216px);
}

.endpoint-filter {
  max-width: 360px;
}

.toolbar-row {
  gap: var(--mrr-space-4);
  margin-bottom: var(--mrr-space-3);
}

.toolbar-actions {
  flex-wrap: wrap;
}

.toolbar-actions > .el-button + .el-button {
  margin-left: 0;
}

/*
 * 左侧状态条按检查结果着色：原来所有检查都是同一条灰边，几十项检查里要逐张看标签才知道哪项失败。
 * 状态仍由右侧文字标签表达，色条只是辅助扫读（DESIGN.md §1：状态不只靠颜色）。宽度与本页其他强调条一致取 3px。
 */
.mrr-section-card.check-card {
  border-left: 3px solid var(--mrr-border-strong);
}

.mrr-section-card.check-card--passed {
  border-left-color: var(--mrr-tone-success);
}

.mrr-section-card.check-card--warning {
  border-left-color: var(--mrr-tone-warning);
}

.mrr-section-card.check-card--critical {
  border-left-color: var(--mrr-tone-danger);
}

.check-copy {
  min-width: 0;
  flex: 1;
}

.check-title-line code {
  padding: 2px var(--mrr-space-2);
  border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px));
  background: var(--mrr-muted);
  color: var(--mrr-muted-foreground);
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
}

.check-actions {
  display: grid;
  flex: 0 0 auto;
  gap: var(--mrr-space-2);
  justify-items: end;
}

.suggestion-box {
  display: grid;
  gap: var(--mrr-space-1);
  margin-top: var(--mrr-space-3);
  padding: var(--mrr-space-2) var(--mrr-space-3);
  border-radius: var(--mrr-radius-md);
  background: var(--mrr-muted);
  font-size: var(--mrr-font-size-sm);
}

.details-panel {
  margin-top: var(--mrr-space-3);
}

.details-panel summary {
  cursor: pointer;
  color: var(--mrr-primary);
  font-size: var(--mrr-font-size-sm);
}

.detail-json {
  max-height: 240px;
  overflow: auto;
  margin: var(--mrr-space-2) 0 0;
  padding: var(--mrr-space-3);
  border-radius: var(--mrr-radius-md);
  background: var(--mrr-muted);
  color: var(--el-text-color-regular);
  font-size: var(--mrr-font-size-xs);
  white-space: pre-wrap;
  word-break: break-all;
}

.diagnosis-form {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3) var(--mrr-space-4);
  align-items: flex-end;
}

.diagnosis-form :deep(.el-form-item) {
  margin-right: 0;
  margin-bottom: 0;
}

.timeline-title {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-1);
}

.maintenance-checks {
  margin-top: var(--mrr-space-3);
}

@media (max-width: 1100px) {
  .two-column-layout {
    grid-template-columns: 1fr;
  }
}

@media (min-width: 321px) and (max-width: 760px) {
  .overview-dashboard--compact .overview-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--mrr-space-2);
  }
}

@media (max-width: 760px) {
  .toolbar-row,
  .check-row {
    align-items: flex-start;
    flex-direction: column;
  }

  .overview-dashboard .issue-row {
    flex-wrap: wrap;
  }

  .check-actions {
    width: 100%;
    grid-auto-flow: column;
    justify-content: space-between;
    justify-items: stretch;
  }
}

.network-runtime-row {
  flex-wrap: wrap;
}

/* 许可用量与节点入口均有最小阅读宽度，空间不足时各占一行。 */
.network-runtime-row > div {
  flex: 1 1 200px;
}

.network-node-tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
}

.storage-trend {
  display: grid;
  gap: 6px;
}

.storage-trend-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;

  > span:first-child {
    min-width: 100px;
  }
}
</style>
