<script setup lang="ts">
import type {
  MigrationJob,
  MigrationJobPayload,
  MigrationReadiness,
  MigrationRecordQuery,
  MigrationScanRecord,
  OssUploadBatchResult,
} from '@/api/modules/oss'
import type { MigrationLogRecord, MigrationStatistics } from '@/api/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { ElMessage } from 'element-plus'
import {
  CircleX as CircleClose,
  FileText as Document,
  RefreshCw as Refresh,
  RotateCcw,
  Upload as UploadFilled,
  CirclePlay as VideoPlay,
} from 'lucide-vue-next'
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { getReviewImage } from '@/api/modules/classification'
import {
  cancelMigrationJob,
  createMigrationJob,
  getMigrationJob,
  getMigrationJobs,
  getMigrationLogs,
  getMigrationReadiness,
  getMigrationStatistics,
  getPendingFolders,
  getPendingManagementRecords,
  getWaitingSjhRecords,
  pauseMigrationJob,
  resumeMigrationJob,
  retryMigrationScans,
  uploadByBah,
  uploadToOss,
} from '@/api/modules/oss'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrDrawer from '@/components/MrrDrawer/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrSegmentedTabs from '@/components/MrrSegmentedTabs/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { migrationStatusTag, migrationStatusMeta as statusMeta } from '@/constants/migration-status'
import { actionDialog } from '@/ui/components/ActionDialog'
import { formatFileSize, formatNumber } from '@/utils/display-format'
import { requiresSjhForBah } from '@/utils/medical-record-code'
import { isAdminUser } from '@/utils/session'
import { pageRowOffset, tableSequenceColumn } from '@/utils/table-sequence'
import OssCapabilityDialog from '@/views/oss-browser/OssCapabilityDialog.vue'
import ArchiveMigrationHistory from './components/ArchiveMigrationHistory.vue'
import MigrationEfficiency from './components/MigrationEfficiency.vue'
import MigrationStageMetrics from './components/MigrationStageMetrics.vue'
import UploadResultDialog from './components/UploadResultDialog.vue'
import { useMigrationPolling } from './composables/useMigrationPolling'
import { ACTIVE_STATUSES, validJob } from './job-status'

defineOptions({ name: 'OssMigrationPage' })

type MigrationMode = 'pilot' | 'batch' | 'full'
type RecordTab = 'pending' | 'waiting'

interface JobFormState {
  mode: MigrationMode
  migrationUnit: 'archive' | 'scan'
  minSjh: string
  maxSjh: string
  limit: number
  folder: string
  confirmation: string
}

interface FolderSummary {
  folder: string
  cnt: number
}

interface RecordFilterState {
  folder: string
  bah: string
  sjh: string
  limit: number
}

const jobActions: MrrTableAction[] = [{
  key: 'detail',
  label: '查看任务详情',
  icon: 'i-lucide:eye',
  tone: 'primary',
  placement: 'inline',
}]
const logViewAction: MrrTableAction = {
  key: 'view-image',
  label: '查看当前影像',
  icon: 'i-lucide:image',
  tone: 'primary',
  placement: 'inline',
}
const {
  maxInlineActions: jobMaxInlineActions,
  actionColumnWidth: jobActionColumnWidth,
} = useTableActionLayout(jobActions.length, 1)
const {
  maxInlineActions: logMaxInlineActions,
  actionColumnWidth: logActionColumnWidth,
} = useTableActionLayout(1, 1)

const MODE_LABELS: Record<string, string> = {
  auto: '自动迁移',
  pilot: '试迁移',
  batch: '限定批次',
  full: '全量迁移',
  retry: '失败重试',
}

const stats = ref<MigrationStatistics>({})
const readiness = ref<MigrationReadiness>()
const folders = ref<FolderSummary[]>([])
const records = ref<MigrationScanRecord[]>([])
const recordTab = ref<RecordTab>('pending')
function selectRecordTab(value: string | number) {
  recordTab.value = value === 'waiting' ? 'waiting' : 'pending'
}
const recordReturned = ref(0)
const recordHasMore = ref(false)
const selectedRecords = ref<MigrationScanRecord[]>([])
const jobs = ref<MigrationJob[]>([])
const jobTotal = ref(0)
const jobRowOffset = ref(0)
const logRowOffset = ref(0)
const jobPage = ref(1)
const jobSize = ref(10)
const capabilityDialog = ref<InstanceType<typeof OssCapabilityDialog>>()
const currentJob = ref<MigrationJob>()
const advancedVisible = ref(false)
const controlBusy = ref(false)
const stopping = computed(() => currentJob.value?.status === 'cancelling')
const autoSession = computed(() => currentJob.value?.mode === 'auto')
const pauseReasonLabels: Record<string, string> = {
  USER: '管理员已申请暂停',
  OFFLINE_RECOVERY: '离线维护已恢复原任务；核对旧执行器已停止、在途对象已确认后再继续',
  PERMISSION: '来源或 OSS 权限异常，已停止领取',
  REPEATED_IO: '连续出现读取或上传异常，已自动暂停',
  UNCERTAIN_WRITE: '图片领取或写入结果未确认，需核对并完成离线恢复',
  EXECUTOR_BUSY: '后台执行器暂不可用',
  INTERRUPTED: '后台执行器在等待重试时中断，任务已安全暂停',
  DISK_SPACE: '本地临时存储空间不足',
  STORED_INTEGRITY: 'OSS 写入后回读不一致，已暂停；请核对对象存储与源影像',
  TEMP_UNSAFE: '迁移临时目录权限不安全，请运维检查',
  CONDITIONAL_WRITE_REJECTED: 'OSS 拒绝条件写入，请检查服务商及存储配置；不会降级为覆盖写入',
}
const autoJobRunning = computed(() => autoSession.value && ['pending', 'running', 'cancelling', 'paused'].includes(currentJob.value?.status ?? ''))
const automaticStatus = computed(() => currentJob.value?.pauseRequested && currentJob.value?.status === 'running'
  ? '正在安全暂停'
  : currentJob.value?.status === 'running' && currentJob.value.nextRetryAt
    ? '等待重试'
    : statusMeta(currentJob.value?.status).label)

const jobHistoryError = ref(false)
const jobHistoryPage = ref<number>()
const jobDetail = ref<MigrationJob>()
const jobDetailId = ref<number>()
const jobDetailError = ref(false)
let historyGeneration = 0
let detailGeneration = 0
let recordGeneration = 0
let logGeneration = 0
let pageGeneration = 0
let readinessGeneration = 0
let jobReadsSuspended = false
let jobReadsDisposed = false
let resumeHistory = false
let resumeRecords = false
let resumeLogs = false
const jobDrawerVisible = ref(false)
const logs = ref<MigrationLogRecord[]>([])
const logTotal = ref(0)
const logPage = ref(1)
const logSize = ref(20)
const logStatus = ref('')
const logScanId = ref<number>()
const selectedLogs = ref<MigrationLogRecord[]>([])
const retryFeedback = ref<{ type: 'success' | 'warning' | 'error', message: string }>()
let retryActive = true
let retryAttempt: { submitted: boolean, cancelled: boolean } | undefined
const bahInput = ref('')
const manualSjh = ref('')
const needsManualSjh = computed(() => requiresSjhForBah(bahInput.value))
watch(bahInput, () => { manualSjh.value = '' }, { flush: 'sync' })
const uploadResult = ref<OssUploadBatchResult>()
const uploadResultVisible = ref(false)
const autoRefresh = ref(true)
const lastUpdatedAt = ref<Date>()
const pollingActive = ref(true)
const { pollFailed, startPolling, startOverviewRefresh, stopOverviewRefresh } = useMigrationPolling(
  currentJob,
  refreshAll,
  () => refreshOverview(true),
  pollingActive,
)

onDeactivated(() => { pollingActive.value = false })

const loading = reactive({
  page: false,
  overview: false,
  readiness: false,
  records: false,
  jobs: false,
  logs: false,
  start: false,
  cancel: false,
  manual: false,
  bah: false,
  retry: false,
  detail: false,
})

/** 首次整页读取是否已结束。之后的整页刷新（操作完成后）保留内容，只叠加遮罩。 */
const initialLoadDone = ref(false)

const jobForm = reactive<JobFormState>({
  mode: 'batch',
  migrationUnit: 'archive',
  minSjh: '',
  maxSjh: '',
  limit: 100,
  folder: '',
  confirmation: '',
})

const recordFilters = reactive<RecordFilterState>({
  folder: '',
  bah: '',
  sjh: '',
  limit: 100,
})

// The backend counts migrated and eligible records as disjoint subsets of
// uploaded scans. Retry and missing-shelf status counts can overlap; do not sum them.
const unavailableCount = computed(() => {
  const { totalCount, migratedCount, pendingCount } = stats.value
  if (totalCount == null || migratedCount == null || pendingCount == null) {
    return undefined
  }
  const remaining = totalCount - migratedCount - pendingCount
  return remaining >= 0 ? remaining : undefined
})

const summaryCards = computed(() => ([
  {
    label: '总图片记录',
    icon: 'i-lucide:images',
    value: stats.value.totalCount ?? 0,
    note: 'uploadflag 有效的扫描图片',
    tone: 'blue',
  },
  {
    label: '已迁移',
    icon: 'i-lucide:cloud-check',
    value: stats.value.migratedCount ?? 0,
    note: `整体完成 ${stats.value.percentage ?? 0}%`,
    tone: 'green',
  },
  {
    label: '当前可领取',
    icon: 'i-lucide:list-checks',
    value: stats.value.pendingCount ?? 0,
    note: '上架号完整且已到重试时间',
    tone: 'amber',
  },
  {
    label: '暂不可领取',
    icon: 'i-lucide:list-filter',
    value: unavailableCount.value,
    note: `尚未迁移且当前不可领取的记录数（总记录 − 已迁移 − 当前可领取）。状态明细：等待上架号 ${formatNumber(stats.value.waitingSjhCount)}，等待重试 ${formatNumber(stats.value.retryWaitCount)}，正在迁移 ${formatNumber(stats.value.migratingCount)}，永久失败 ${formatNumber(stats.value.failedCount)}。状态可能重叠，不能直接相加；已到期的重试记录可能属于当前可领取。`,
    tone: (stats.value.failedCount ?? 0) > 0 ? 'danger' : 'amber',
  },
] as const))

const isMigrationStarted = computed(() => (stats.value.migratedCount ?? 0) > 0)
const hasActiveJob = computed(() => Boolean(
  currentJob.value && ACTIVE_STATUSES.has(currentJob.value.status ?? ''),
))
const canStartJob = computed(() => Boolean(!loading.readiness && readiness.value?.ready && !hasActiveJob.value))
const autoCanStart = computed(() => Boolean(canStartJob.value))
const startDisabledReason = computed(() => {
  if (hasActiveJob.value) {
    return '已有迁移任务正在运行'
  }
  if (loading.readiness) { return '正在检查迁移条件' }
  if (!readiness.value) { return '请重新执行迁移前检查' }
  if (!readiness.value.ossConfigured) {
    return 'OSS 配置未通过'
  }
  if (!readiness.value?.sourcePathReadable) {
    return 'Nginx 抽样读取未通过'
  }
  if ((readiness.value?.pendingCount ?? 0) <= 0) {
    return '当前没有可领取记录'
  }
  return ''
})
const selectedPendingIds = computed(() => selectedRecords.value
  .map(item => item.id)
  .filter((id): id is number => id != null))
const failedLogScanIds = computed(() => Array.from(new Set(
  selectedLogs.value
    .filter(item => item.migrationStatus === 'failed' && item.scanId != null)
    .map(item => item.scanId as number),
)))
const jobPercentage = computed(() => Math.min(100, Number(currentJob.value?.rate || 0)))
const currentRecordTitle = computed(() => recordTab.value === 'pending'
  ? '当前可领取记录'
  : '等待补齐上架号')
const currentRecordDescription = computed(() => recordTab.value === 'pending'
  ? '仅显示当前满足领取条件的记录，可用于小规模手工验证。'
  : '这些记录不会上传、不会失败；上架号补齐后会自动进入待迁移集合。')

const archiveMode = computed(() => jobForm.mode === 'batch' && jobForm.migrationUnit === 'archive')
watch(() => [jobForm.mode, jobForm.migrationUnit] as const, ([mode]) => {
  jobForm.confirmation = ''
  jobForm.limit = archiveMode.value ? 100 : mode === 'pilot' ? 500 : 10000
  if (archiveMode.value) { jobForm.folder = '' }
})
function unitLabel(job?: MigrationJob) { return job?.migrationUnit === 'archive' ? '本' : '张' }
function jobScope(job?: MigrationJob) {
  if (job?.mode === 'auto') { return '快照内可领取病案 · 上架号降序' }
  if (job?.migrationUnit !== 'archive') { return job?.scopeValue || '全部目录' }
  return job.minSjh || job.maxSjh ? `${job.minSjh || '不限'} – ${job.maxSjh || '不限'}` : '全部上架号'
}
function archiveImagePercent(job: MigrationJob) {
  return job.currentArchiveTotal ? Math.min(100, Math.round((job.currentArchiveMigrated ?? 0) * 100 / job.currentArchiveTotal)) : 0
}

watch(recordTab, () => {
  selectedRecords.value = []
  void loadRecords()
})

watch(autoRefresh, (enabled) => {
  if (enabled) {
    startOverviewRefresh()
  }
  else {
    stopOverviewRefresh()
  }
})

function modeLabel(mode?: string) {
  return MODE_LABELS[mode ?? ''] ?? mode ?? '-'
}

function formatDate(value?: string | Date | null) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN')
}

function errorMessage(error: unknown, fallback: string) {
  return error instanceof Error && error.message ? error.message : fallback
}

function normalizeUploadResult(response: Awaited<ReturnType<typeof uploadToOss>>) {
  if (response.data) {
    return response.data
  }
  return {
    results: response.results ?? [],
    total: response.total,
    success: response.success,
    written: response.written,
    reused: response.reused,
    registered: response.registered,
    confirmed: response.confirmed,
    deferred: response.deferred,
    failed: response.failed,
    waitingSjh: response.waitingSjh,
    bah: response.bah,
  }
}

function handleRecordSelection(selection: MigrationScanRecord[]) {
  selectedRecords.value = selection
}

function handleLogSelection(selection: MigrationLogRecord[]) {
  selectedLogs.value = selection
}

function logSelectable(row: MigrationLogRecord) {
  return row.migrationStatus === 'failed' && row.scanId != null
}

async function loadStats() {
  const response = await getMigrationStatistics()
  stats.value = response.data ?? {}
}

async function loadReadiness(showMessage = false) {
  if (jobReadsSuspended || jobReadsDisposed) { return }
  const page = pageGeneration
  const request = ++readinessGeneration
  const observed = currentJob.value
  const isCurrent = () => pageStillActive(page) && request === readinessGeneration && currentJob.value === observed
  loading.readiness = true
  try {
    const response = await getMigrationReadiness(100)
    if (!isCurrent()) { return }
    const active = response.data?.activeJob
    if (active && (active.id == null || !validJob(active, active.id) || !ACTIVE_STATUSES.has(active.status ?? ''))) {
      throw new Error('活动任务状态无效，请重新刷新')
    }
    readiness.value = response.data
    if (active) {
      currentJob.value = active
      if (currentJob.value.status !== 'paused') { startPolling() }
    }
    else if (hasActiveJob.value && observed?.id != null) {
      // A missing active job alone cannot confirm how the last task ended.
      const id = observed.id
      const current = await getMigrationJob(id)
      if (!isCurrent()) { return }
      if (!validJob(current.data, id)) { throw new Error('未确认原任务状态，请重新刷新') }
      currentJob.value = current.data
      if (hasActiveJob.value && current.data.status !== 'paused') { startPolling() }
    }
    if (showMessage) {
      ElMessage.success('迁移前检查已重新执行')
    }
  }
  catch (error) {
    if (!isCurrent()) { return }
    readiness.value = undefined
    if (!showMessage) { throw error }
    ElMessage.error(errorMessage(error, '迁移前检查失败，请重试'))
  }
  finally {
    if (request === readinessGeneration) { loading.readiness = false }
  }
}

async function loadFolders() {
  const response = await getPendingFolders()
  folders.value = response.data ?? []
}

function recordQuery(): MigrationRecordQuery {
  return {
    limit: recordFilters.limit,
    folder: recordFilters.folder || undefined,
    bah: recordFilters.bah.trim() || undefined,
    sjh: recordFilters.sjh.trim() || undefined,
  }
}

async function loadRecords() {
  if (jobReadsSuspended || jobReadsDisposed) { return }
  const generation = ++recordGeneration
  loading.records = true
  try {
    const response = recordTab.value === 'pending'
      ? await getPendingManagementRecords(recordQuery())
      : await getWaitingSjhRecords(recordQuery())
    if (generation !== recordGeneration) { return }
    records.value = response.data?.list ?? []
    recordReturned.value = response.data?.returned ?? records.value.length
    recordHasMore.value = Boolean(response.data?.hasMore)
    selectedRecords.value = []
  }
  catch (error: unknown) {
    if (generation === recordGeneration) { ElMessage.error(errorMessage(error, '加载迁移记录失败')) }
  }
  finally {
    if (generation === recordGeneration) { loading.records = false }
  }
}

function resetRecordFilters() {
  recordFilters.folder = ''
  recordFilters.bah = ''
  recordFilters.sjh = ''
  recordFilters.limit = 100
  void loadRecords()
}

async function loadJobs() {
  if (jobReadsSuspended || jobReadsDisposed) { return }
  const generation = ++historyGeneration
  const requestedPage = jobPage.value
  const requestedSize = jobSize.value
  loading.jobs = true
  jobHistoryError.value = false
  try {
    const response = await getMigrationJobs({ page: requestedPage, size: requestedSize })
    if (generation !== historyGeneration) { return }
    if (!response.data || !Array.isArray(response.data.list)) {
      throw new Error('任务列表响应为空')
    }
    jobs.value = response.data.list
    jobRowOffset.value = pageRowOffset(response.data.page ?? requestedPage, response.data.size ?? requestedSize)
    jobTotal.value = response.data.total ?? 0
    jobHistoryPage.value = requestedPage
    // A history page cannot establish whether a global active job exists.
    // Readiness and the existing job polling own currentJob.
  }
  catch {
    if (generation === historyGeneration) {
      jobHistoryError.value = true
    }
  }
  finally {
    if (generation === historyGeneration) { loading.jobs = false }
  }
}

async function loadLogs() {
  if (jobReadsSuspended || jobReadsDisposed) { return }
  const generation = ++logGeneration
  loading.logs = true
  try {
    const params = {
      status: logStatus.value || undefined,
      scanId: logScanId.value,
      page: logPage.value,
      size: logSize.value,
    }
    const response = await getMigrationLogs(params)
    if (generation !== logGeneration) { return }
    logs.value = response.data?.list ?? []
    logRowOffset.value = pageRowOffset(response.data?.page ?? params.page, response.data?.size ?? params.size)
    logTotal.value = response.data?.total ?? 0
    selectedLogs.value = []
  }
  catch (error: unknown) {
    if (generation === logGeneration) { ElMessage.error(errorMessage(error, '加载迁移日志失败')) }
  }
  finally {
    if (generation === logGeneration) { loading.logs = false }
  }
}

async function refreshOverview(silent = false) {
  if (!silent) {
    loading.overview = true
  }
  try {
    await Promise.all([loadStats(), loadReadiness(), loadJobs()])
    lastUpdatedAt.value = new Date()
  }
  catch (error: unknown) {
    if (!silent) {
      ElMessage.error(errorMessage(error, '刷新迁移概览失败'))
    }
  }
  finally {
    loading.overview = false
  }
}

async function refreshAll() {
  loading.page = true
  try {
    await Promise.all([
      loadStats(),
      loadReadiness(),
      loadFolders(),
      loadRecords(),
      loadJobs(),
      loadLogs(),
    ])
    lastUpdatedAt.value = new Date()
  }
  catch (error: unknown) {
    ElMessage.error(errorMessage(error, '加载 OSS 迁移管理数据失败'))
  }
  finally {
    loading.page = false
    initialLoadDone.value = true
  }
}

function applyRecommendedMode() {
  const mode = readiness.value?.recommendedMode
  if (mode === 'pilot' || mode === 'batch') {
    jobForm.mode = mode
  }
}

function jobActionBlocked() {
  return jobReadsSuspended || jobReadsDisposed || loading.start || loading.cancel || controlBusy.value
}

function currentBatchPayload(): MigrationJobPayload {
  return {
    mode: jobForm.mode,
    migrationUnit: archiveMode.value ? 'archive' : 'scan',
    minSjh: archiveMode.value ? jobForm.minSjh.trim() || undefined : undefined,
    maxSjh: archiveMode.value ? jobForm.maxSjh.trim() || undefined : undefined,
    folder: archiveMode.value ? undefined : jobForm.folder || undefined,
    limit: jobForm.mode === 'full' ? undefined : jobForm.limit,
    confirmation: jobForm.mode === 'full' ? jobForm.confirmation : undefined,
  }
}

async function confirmJobStart(payload: MigrationJobPayload, description: string) {
  const generation = pageGeneration
  const automatic = payload.mode === 'auto'
  loading.start = true
  try {
    try {
      await actionDialog.confirm(
        description,
        automatic ? '开始自动迁移' : '确认创建迁移任务',
        { confirmButtonText: automatic ? '开始迁移' : '创建任务', cancelButtonText: '取消', type: 'warning' },
      )
    }
    catch { return }
    if (!pageStillActive(generation)) { return }
    if (!canStartJob.value || (!automatic && JSON.stringify(payload) !== JSON.stringify(currentBatchPayload()))) {
      ElMessage.warning('迁移状态或范围已变化，请重新确认')
      return
    }
    const response = await createMigrationJob(payload)
    if (!pageStillActive(generation)) { return }
    if (!response.data?.id || !validJob(response.data, response.data.id)) {
      ElMessage.warning('未收到有效的迁移任务编号或状态，请先刷新核对，不要重复提交。')
    }
    else if (!hasActiveJob.value || currentJob.value?.id === response.data.id) {
      currentJob.value = response.data
      startPolling()
      ElMessage.success(response.message || (automatic ? '自动迁移已启动' : '迁移任务已创建'))
    }
    await refreshOverview()
  }
  catch (error) {
    if (pageStillActive(generation)) { ElMessage.error(errorMessage(error, automatic ? '启动自动迁移失败' : '创建迁移任务失败')) }
  }
  finally { loading.start = false }
}

async function handleStartAutomatic() {
  if (jobActionBlocked() || !autoCanStart.value) { return }
  await confirmJobStart(
    { mode: 'auto', migrationUnit: 'archive' },
    '系统将自动从最大的有效上架号开始，逐本处理本轮快照内可领取病案，不限批次。已迁移图片自动跳过，原始影像保留。可随时安全暂停或停止。',
  )
}

async function handleAutoControl(action: 'pause' | 'resume') {
  const jobId = currentJob.value?.id
  const generation = pageGeneration
  if (jobId == null || jobActionBlocked() || !autoJobRunning.value) { return }
  const isCurrent = () => pageStillActive(generation) && currentJob.value?.id === jobId
  const pauseReason = currentJob.value?.pauseReason
  controlBusy.value = true
  try {
    if (action === 'resume' && pauseReason && pauseReason !== 'USER') {
      try { await actionDialog.confirm('请确认已排除故障，且不存在未确认的图片领取。系统会重新校验并继续同一本病案。', '继续自动迁移', { confirmButtonText: '继续迁移', cancelButtonText: '取消', type: 'warning' }) }
      catch { return }
    }
    if (!isCurrent() || !autoJobRunning.value) { return }
    if (action === 'resume' && (currentJob.value?.status !== 'paused' || currentJob.value.pauseReason !== pauseReason)) { return }
    if (action === 'pause' && (currentJob.value?.status !== 'running' || currentJob.value.pauseRequested)) { return }
    const response = action === 'pause' ? await pauseMigrationJob(jobId) : await resumeMigrationJob(jobId)
    if (!isCurrent()) { return }
    if (!hasActiveJob.value || stopping.value) { return }
    if (validJob(response.data, jobId)) { currentJob.value = response.data; startPolling() }
    else { ElMessage.warning('未确认任务控制结果，请先刷新核对') }
    await refreshOverview()
  }
  catch (error) {
    if (isCurrent()) { ElMessage.error(errorMessage(error, '任务控制失败，请刷新状态后重试')) }
  }
  finally { controlBusy.value = false }
}

async function handleStartJob() {
  if (jobActionBlocked()) { return }
  if (!canStartJob.value) {
    ElMessage.warning(startDisabledReason.value || '迁移前检查未通过')
    return
  }
  if (jobForm.mode === 'full' && jobForm.confirmation !== '确认全量迁移') {
    ElMessage.warning('请输入完整确认短语：确认全量迁移')
    return
  }

  if (archiveMode.value) {
    const min = jobForm.minSjh.trim()
    const max = jobForm.maxSjh.trim()
    const key = (v: string) => v.replace(/^0+(?=\d)/, '')
    if ([min, max].some(v => v && !/^\d{1,64}$/.test(v)) || (min && max && (key(min).length > key(max).length || (key(min).length === key(max).length && key(min) > key(max))))) {
      ElMessage.warning('请输入有效的上架号范围，最小值不能大于最大值')
      return
    }
  }
  const scopeText = archiveMode.value ? (jobForm.minSjh || jobForm.maxSjh ? `上架号 ${jobForm.minSjh || '不限'} – ${jobForm.maxSjh || '不限'}` : '全部上架号') : jobForm.folder ? `目录 ${jobForm.folder}` : '全部待迁移记录'
  const countText = jobForm.mode === 'full' ? '当前快照内全部记录' : `最多 ${jobForm.limit} ${archiveMode.value ? '本' : '张'}`
  await confirmJobStart(
    currentBatchPayload(),
    `将创建${modeLabel(jobForm.mode)}任务，范围为${scopeText}，处理${countText}。${archiveMode.value ? '按上架号从大到小逐本处理，异常病案记录后继续下一本。' : '单个文件失败不会阻塞后续记录。'}是否开始？`,
  )
}

async function handleCancelJob() {
  const jobId = currentJob.value?.id
  if (jobId == null || jobActionBlocked() || stopping.value || !hasActiveJob.value) { return }
  const generation = pageGeneration
  const automatic = autoSession.value
  const isCurrent = () => pageStillActive(generation) && currentJob.value?.id === jobId
  loading.cancel = true
  try {
    try {
      await actionDialog.confirm(
        '停止领取新图片，等待全部在途图片处理及写入完成后停止。已成功迁移的图片不会回滚，是否继续？',
        automatic ? '停止自动迁移' : '安全取消迁移任务',
        { confirmButtonText: automatic ? '确认停止' : '安全取消', cancelButtonText: '保持现状', type: 'warning' },
      )
    }
    catch { return }
    if (!isCurrent() || stopping.value || !hasActiveJob.value || automatic !== autoSession.value) { return }
    const response = await cancelMigrationJob(jobId)
    if (!isCurrent() || !hasActiveJob.value) { return }
    if (!validJob(response.data, jobId)) {
      ElMessage.warning('未确认任务停止结果，请先刷新核对')
      return
    }
    currentJob.value = response.data
    if (response.data.status === 'cancelling') {
      ElMessage.success(automatic ? '已提交安全停止请求' : '已提交安全取消请求')
    }
    else if (response.data.status === 'cancelled') {
      ElMessage.success('任务已取消')
    }
    else {
      ElMessage.warning(response.data.status === 'completed' ? '任务已完成，请核对迁移结果' : '未确认任务停止结果，请先刷新核对')
    }
    startPolling()
  }
  catch (error: unknown) {
    if (isCurrent()) { ElMessage.error(errorMessage(error, '取消任务失败')) }
  }
  finally {
    loading.cancel = false
  }
}

function showUploadResult(result: OssUploadBatchResult) {
  uploadResult.value = result
  uploadResultVisible.value = true
  const failed = result.failed ?? 0
  const waiting = result.waitingSjh ?? 0
  if (result.deferred === undefined) {
    ElMessage.warning('旧版汇总未区分成功与跳过，请核对明细')
    return
  }
  const summary = `已登记 ${result.success ?? 0}/${result.total ?? result.results.length}（本次新写入 ${result.written ?? 0}）`
  if (failed > 0 || waiting > 0 || result.deferred > 0) {
    ElMessage.warning(`${summary}，暂缓 ${result.deferred}，等待上架号 ${waiting}，失败 ${failed}`)
  }
  else {
    ElMessage.success(summary)
  }
}

function pageStillActive(generation: number) {
  return generation === pageGeneration && !jobReadsDisposed && !jobReadsSuspended
}

async function submitManualUpload(generation: number, kind: 'archive' | 'selected', submit: () => ReturnType<typeof uploadToOss>) {
  if (!pageStillActive(generation) || hasActiveJob.value) { return }
  try {
    const response = await submit()
    if (!pageStillActive(generation)) { return }
    const result = normalizeUploadResult(response)
    if (!Array.isArray(result.results) || !result.results.length) {
      ElMessage.warning('未收到上传明细，部分影像可能已上传。请先核对迁移日志，不要重复提交。')
    }
    else {
      showUploadResult(result)
    }
  }
  catch (failure: unknown) {
    if (!pageStillActive(generation)) { return }
    const status = (failure as { response?: { status?: number } } | null)?.response?.status
    if (status === 401 || status === 403) {
      ElMessage.error('当前会话或权限不允许上传，请检查登录状态与管理权限。')
      return
    }
    if (kind === 'archive' && (status === 404 || status === 405)) {
      ElMessage.error('整份上传接口不可用，请核对后端版本。未改用旧接口。')
      return
    }
    // A later claim can fail after earlier pages have committed. Never replay the POST.
    const detail = failure instanceof Error && failure.name === 'BusinessRequestError' ? failure.message : '未确认上传结果'
    ElMessage.warning(`${detail}。部分影像可能已上传。请先核对迁移日志，不要重复提交。`)
  }
  await refreshAll()
}

async function handleManualUpload() {
  if (loading.manual || hasActiveJob.value) { return }
  const generation = pageGeneration
  const ids = selectedPendingIds.value
  if (!ids.length) {
    ElMessage.warning('请先选择当前可领取记录')
    return
  }
  loading.manual = true
  try {
    try {
      await actionDialog.confirm(
        `将立即手工上传选中的 ${ids.length} 张图片。手工上传只用于小规模验证，是否继续？`,
        '确认手工上传',
        { confirmButtonText: '开始上传', cancelButtonText: '取消', type: 'warning' },
      )
    }
    catch {
      return
    }
    await submitManualUpload(generation, 'selected', () => uploadToOss(ids))
  }
  finally {
    loading.manual = false
  }
}

async function handleBahUpload() {
  if (loading.bah || hasActiveJob.value) {
    return
  }
  const generation = pageGeneration
  const bah = bahInput.value.trim()
  const sjh = needsManualSjh.value ? manualSjh.value.trim() : undefined
  if (!/^\d{1,64}$/.test(bah) || /^0+$/.test(bah)) {
    ElMessage.warning('请输入有效病案号')
    return
  }
  if (sjh !== undefined && (!/^\d{1,64}$/.test(sjh) || /^0+$/.test(sjh))) {
    ElMessage.warning('此病案号可能对应多次住院，请输入对应上架号')
    return
  }
  loading.bah = true
  try {
    try {
      await actionDialog.confirm(
        '将上传本次住院病案的全部有效影像。请确认已核对病案号及对应上架号。',
        '确认整份上传',
        { confirmButtonText: '开始上传', cancelButtonText: '取消', type: 'warning' },
      )
    }
    catch {
      return
    }
    if (bah !== bahInput.value.trim()
      || sjh !== (needsManualSjh.value ? manualSjh.value.trim() : undefined)) {
      return
    }
    await submitManualUpload(generation, 'archive', () => uploadByBah(bah, sjh))
  }
  finally {
    loading.bah = false
  }
}

function showRetryFeedback(type: 'success' | 'warning' | 'error', message: string) {
  retryFeedback.value = { type, message }
  ElMessage[type](message)
}

function invalidateRetryAttempt() {
  retryActive = false
  if (retryAttempt) {
    retryAttempt.cancelled = true
    // An already sent write must remain guarded until its outcome settles.
    if (!retryAttempt.submitted) {
      retryAttempt = undefined
      loading.retry = false
    }
  }
}
onDeactivated(invalidateRetryAttempt)
onBeforeUnmount(invalidateRetryAttempt)
onActivated(() => { retryActive = true })

async function handleRetryFailed() {
  if (!retryActive || loading.retry) { return }
  if (hasActiveJob.value || loading.logs) {
    ElMessage.warning('请等待当前任务或日志读取结束后再操作')
    return
  }
  const ids = [...failedLogScanIds.value]
  if (!ids.length) {
    ElMessage.warning('请在迁移日志中选择永久失败记录')
    return
  }
  if (ids.length > 1000 || ids.some(id => !Number.isInteger(id) || id <= 0 || id > 2147483647)) {
    ElMessage.warning('请选择有效的失败记录，单次最多重置 1000 条')
    return
  }
  const attempt = { submitted: false, cancelled: false }
  retryAttempt = attempt
  loading.retry = true
  const isCurrent = () => retryAttempt === attempt && !attempt.cancelled && retryActive
  try {
    try {
      await actionDialog.confirm(
        `将把本次选中的 ${ids.length} 条永久失败记录重置为待迁移。本次范围已固定，刷新列表不会扩大范围。请确保已经处理原图、权限或对象冲突，是否继续？`,
        '确认重置失败记录',
        { confirmButtonText: '确认重置', cancelButtonText: '取消', type: 'warning' },
      )
    }
    catch { return }
    if (!isCurrent()) { return }
    if (hasActiveJob.value || loading.logs) {
      ElMessage.warning('任务或日志状态已变化，请刷新后重新确认')
      return
    }
    attempt.submitted = true
    retryFeedback.value = undefined
    try {
      const response = await retryMigrationScans(ids)
      if (!isCurrent()) { return }
      const updated = response.data?.updated
      if (typeof updated !== 'number' || !Number.isInteger(updated) || updated < 0 || updated > ids.length) {
        showRetryFeedback('warning', '未取得有效的重置结果，请刷新日志核对后再操作。不要直接重复提交。')
      }
      else if (updated === 0) {
        showRetryFeedback('warning', `本次 ${ids.length} 条记录均未重置，状态可能已变化，请刷新日志核对。`)
      }
      else if (updated < ids.length) {
        showRetryFeedback('warning', `已重置 ${updated}/${ids.length} 条记录，其余状态可能已变化。请核对后再执行试迁移。`)
      }
      else {
        showRetryFeedback('success', `已重置 ${updated}/${ids.length} 条记录，请重新执行试迁移。`)
      }
      await refreshAll()
    }
    catch (failure: unknown) {
      if (!isCurrent()) { return }
      const status = (failure as { response?: { status?: number } } | null)?.response?.status
      if (status === 401 || status === 403) {
        showRetryFeedback('error', '当前会话或权限不允许重置，请检查登录状态与管理权限。')
      }
      else {
        showRetryFeedback('warning', '未确认重置结果，请先刷新日志核对。请求可能已生效，不要直接重复提交。')
      }
    }
  }
  finally {
    if (retryAttempt === attempt) {
      retryAttempt = undefined
      loading.retry = false
    }
  }
}

async function showJobDetail(job: MigrationJob) {
  if (job.id == null || jobReadsSuspended || jobReadsDisposed) { return }
  jobDetailId.value = job.id
  jobDrawerVisible.value = true
  await reloadJobDetail()
}

async function reloadJobDetail() {
  const id = jobDetailId.value
  if (id == null || !jobDrawerVisible.value || jobReadsSuspended || jobReadsDisposed) { return }
  const generation = ++detailGeneration
  jobDetail.value = undefined
  jobDetailError.value = false
  loading.detail = true
  try {
    const response = await getMigrationJob(id)
    if (generation !== detailGeneration) { return }
    if (!response.data || response.data.id !== id) {
      throw new Error('任务详情不匹配')
    }
    jobDetail.value = response.data
  }
  catch {
    if (generation === detailGeneration) {
      jobDetailError.value = true
    }
  }
  finally {
    if (generation === detailGeneration) { loading.detail = false }
  }
}

function clearJobDetail() {
  detailGeneration++
  jobDetailId.value = undefined
  jobDetail.value = undefined
  jobDetailError.value = false
  loading.detail = false
}

watch(jobDrawerVisible, (visible) => {
  if (!visible) { clearJobDetail() }
}, { flush: 'sync' })

onDeactivated(() => {
  jobReadsSuspended = true
  pageGeneration++
  resumeHistory = loading.jobs
  resumeRecords = loading.records
  resumeLogs = loading.logs
  historyGeneration++
  recordGeneration++
  logGeneration++
  loading.jobs = false
  loading.records = false
  loading.logs = false
  jobDrawerVisible.value = false
  clearJobDetail()
})
onActivated(() => {
  jobReadsSuspended = false
  pollingActive.value = true
  if (resumeHistory) {
    resumeHistory = false
    if (!loading.jobs) { void loadJobs() }
  }
  if (resumeRecords) {
    resumeRecords = false
    if (!loading.records) { void loadRecords() }
  }
  if (resumeLogs) {
    resumeLogs = false
    if (!loading.logs) { void loadLogs() }
  }
})
onBeforeUnmount(() => {
  jobReadsDisposed = true
  historyGeneration++
  recordGeneration++
  logGeneration++
  clearJobDetail()
})

function resetLogFilters() {
  logStatus.value = ''
  logScanId.value = undefined
  logPage.value = 1
  void loadLogs()
}

const migrationPreviewVisible = ref(false)
const migrationPreviewUrl = ref('')
const migrationPreviewLoading = ref(false)
const migrationPreviewError = ref('')
let previewRequest: AbortController | undefined

function clearMigrationPreview() {
  previewRequest?.abort()
  previewRequest = undefined
  if (migrationPreviewUrl.value) { URL.revokeObjectURL(migrationPreviewUrl.value) }
  migrationPreviewUrl.value = ''
  migrationPreviewLoading.value = false
  migrationPreviewError.value = ''
}
onDeactivated(() => { migrationPreviewVisible.value = false; clearMigrationPreview() })
onBeforeUnmount(clearMigrationPreview)
watch(migrationPreviewVisible, (visible) => {
  if (!visible) { clearMigrationPreview() }
}, { flush: 'sync' })

function logActions(row: MigrationLogRecord): MrrTableAction[] {
  return row.migrationStatus === 'success' && Number.isSafeInteger(row.scanId) && Number(row.scanId) > 0 ? [logViewAction] : []
}

async function showMigrationPreview(scanId: number) {
  clearMigrationPreview()
  migrationPreviewVisible.value = true
  migrationPreviewLoading.value = true
  const controller = new AbortController()
  previewRequest = controller
  try {
    const blob = await getReviewImage(scanId, controller.signal)
    if (previewRequest !== controller || controller.signal.aborted) { return }
    if (!blob.type.startsWith('image/')) { throw new Error('影像格式不支持预览') }
    migrationPreviewUrl.value = URL.createObjectURL(blob)
  }
  catch {
    if (previewRequest === controller && !controller.signal.aborted) { migrationPreviewError.value = '当前影像不可读取或无访问权限' }
  }
  finally {
    if (previewRequest === controller) { migrationPreviewLoading.value = false }
  }
}

function handleJobAction(action: string, row: MigrationJob) {
  if (action === 'detail') {
    void showJobDetail(row)
  }
}

function handleLogAction(action: string, row: MigrationLogRecord) {
  if (action === 'view-image' && logActions(row).length && row.scanId) {
    void showMigrationPreview(row.scanId)
  }
}

onMounted(() => {
  void refreshAll()
  startOverviewRefresh()
})
</script>

<template>
  <MrrPageShell v-loading="loading.page && initialLoadDone" compact class="oss-migration-page">
    <MrrPageHeader
      title="OSS 迁移管理"
      description="统一通过 Nginx 获取原图，按上架号分组上传；缺少上架号的记录保留等待补齐。"
    >
      <template #actions>
        <el-button v-if="isAdminUser()" @click="capabilityDialog?.open()">
          存储能力检测
        </el-button>
        <div class="refresh-state">
          <span>最后刷新：{{ formatDate(lastUpdatedAt) }}</span>
          <el-switch
            v-model="autoRefresh"
            inline-prompt
            active-text="自动"
            inactive-text="手动"
          />
        </div>
        <el-button
          :icon="Refresh"
          :loading="loading.overview"
          @click="refreshAll"
        >
          刷新全部
        </el-button>
      </template>
    </MrrPageHeader>
    <OssCapabilityDialog v-if="isAdminUser()" ref="capabilityDialog" />

    <!-- 首次读取：页头保持可见，内容区用骨架屏，避免先显示 0 与空表格。 -->
    <AppLoading v-if="!initialLoadDone" type="stats" :cols="4" />
    <template v-else>
      <el-alert
        v-if="!isMigrationStarted"
        title="当前尚未开始正式 OSS 迁移"
        description="建议先使用 100～500 张真实图片试迁移，核对影像档案袋访问、ZIP/PDF 导出、日志与 OSS 费用后，再逐步扩大批次。"
        type="info"
        :closable="false"
        show-icon
      />

      <section class="mrr-metric-grid mrr-metric-grid--four" aria-label="迁移核心指标">
        <MrrMetricCard
          v-for="item in summaryCards"
          :key="item.label"
          :label="item.label"
          :value="item.value == null ? '—' : formatNumber(item.value)"
          :note="item.note"
          :tone="item.tone"
          :icon="item.icon"
        />
      </section>

      <MrrSectionCard v-if="currentJob" class="current-job-card" :title="`当前任务 #${currentJob.id}`" :description="`${modeLabel(currentJob.mode)} · ${jobScope(currentJob)} · 创建者 ${currentJob.createdBy || '-'}`">
        <template #actions>
          <div class="header-actions">
            <MrrStatusTag v-bind="migrationStatusTag(currentJob.status)" :label="automaticStatus" />
            <el-button v-if="autoJobRunning && currentJob.status === 'running'" :loading="controlBusy" :disabled="currentJob.pauseRequested || loading.cancel || loading.start" @click="handleAutoControl('pause')">
              暂停迁移
            </el-button>
            <el-button v-if="autoJobRunning && currentJob.status === 'paused'" type="primary" :loading="controlBusy" :disabled="loading.cancel || loading.start" @click="handleAutoControl('resume')">
              继续迁移
            </el-button>
            <el-button :icon="Document" @click="showJobDetail(currentJob)">
              查看详情
            </el-button>
            <el-button
              v-if="hasActiveJob"
              type="danger"
              plain
              :icon="CircleClose"
              :loading="loading.cancel"
              :disabled="stopping || controlBusy || loading.start"
              @click="handleCancelJob"
            >
              {{ autoSession ? '停止迁移' : '安全取消' }}
            </el-button>
          </div>
        </template>

        <el-alert v-if="pollFailed" type="warning" :closable="false" title="任务状态更新中断，当前显示上次结果。请点击「刷新全部」核对进度。" />
        <el-progress
          v-if="!autoSession || ['completed', 'completed_with_errors'].includes(currentJob.status ?? '')"
          :percentage="jobPercentage"
          :status="currentJob.status === 'failed' ? 'exception' : undefined"
          :stroke-width="18"
          text-inside
        />
        <div class="facts">
          <span v-if="!autoSession">计划 {{ formatNumber(currentJob.totalCount) }} {{ unitLabel(currentJob) }}</span>
          <span v-else>自动领取 · {{ (currentJob.retryRound ?? 0) > 0 ? `第 ${currentJob.retryRound} 轮重试` : '首次处理' }}</span>
          <span>已处理 {{ formatNumber(currentJob.processedCount) }} {{ unitLabel(currentJob) }}</span>
          <span v-if="currentJob.migrationUnit === 'archive'">完整迁移 {{ formatNumber((currentJob.processedCount ?? 0) - (currentJob.failedCount ?? 0)) }} 本</span>
          <span>{{ currentJob.migrationUnit === 'archive' ? '未完整迁移' : '未完成' }} {{ formatNumber(currentJob.failedCount) }} {{ unitLabel(currentJob) }}</span>
          <span>快照上界 ID {{ currentJob.maxScanId ?? '-' }}</span>
          <span>开始 {{ formatDate(currentJob.startedAt) }}</span>
        </div>
        <div v-if="currentJob.migrationUnit === 'archive'" class="archive-job-progress">
          <div class="facts">
            <strong>当前 / 最近病案 {{ currentJob.currentArchiveSjh || '尚未领取' }}</strong>
            <span>已迁移 {{ formatNumber(currentJob.currentArchiveMigrated ?? 0) }} / {{ formatNumber(currentJob.currentArchiveTotal ?? 0) }} 张</span>
          </div>
          <el-progress :percentage="archiveImagePercent(currentJob)" :stroke-width="8" />
          <div class="facts">
            <span>本次处理 {{ formatNumber(currentJob.processedImages ?? 0) }} 次</span>
            <span>未成功尝试 {{ formatNumber(currentJob.failedImages ?? 0) }} 次</span>
          </div>
        </div>
        <MigrationEfficiency v-if="autoSession" :job="currentJob" />
        <el-alert
          v-if="autoSession && currentJob.nextRetryAt && ['running', 'completed_with_errors'].includes(currentJob.status ?? '')"
          :title="currentJob.status === 'running' ? `等待延迟重试 · ${formatDate(currentJob.nextRetryAt)}` : `本轮达到安全上限，仍有待重试图片 · 最早可重试时间 ${formatDate(currentJob.nextRetryAt)}`"
          :description="currentJob.status === 'running' ? '到期后自动按上架号降序继续，无需新建任务。仍可暂停或停止。' : '下次开始迁移时重新检查可领取病案。'"
          type="warning" :closable="false"
        />
        <el-alert v-if="autoSession && (currentJob.pauseRequested || stopping)" title="正在等待全部在途图片处理完成，不再领取新图片" description="若长时间没有进展，请联系运维核对存储连接和任务详情。确认写入结果前请勿重启迁移服务。" type="info" :closable="false" />
        <el-alert v-if="autoSession && !stopping && (currentJob.pauseRequested || currentJob.status === 'paused')" :title="pauseReasonLabels[currentJob.pauseReason || 'USER'] || '已暂停，需检查状态'" type="warning" :closable="false" />
        <el-alert
          v-if="currentJob.errorMessage"
          :title="currentJob.errorMessage"
          type="warning"
          :closable="false"
        />
      </MrrSectionCard>

      <div class="primary-grid">
        <MrrSectionCard title="迁移前检查" description="只抽样检查配置和 Nginx 可读性，不上传文件、不更新迁移状态。">
          <template #actions>
            <div class="header-actions">
              <MrrStatusTag v-if="loading.readiness" tone="neutral" label="检查中" />
              <MrrStatusTag v-else-if="!readiness" tone="warning" label="待检查" />
              <MrrStatusTag v-else :tone="readiness.ready ? 'success' : 'warning'" :label="readiness?.ready ? '可开始迁移' : '需要处理'" />
              <el-button
                :loading="loading.readiness"
                :icon="Refresh"
                @click="loadReadiness(true)"
              >
                重新检查
              </el-button>
            </div>
          </template>

          <p v-if="!readiness" role="status" class="performance-note">
            {{ loading.readiness ? '正在读取迁移前检查结果…' : '未取得迁移前检查结果，请重新检查。' }}
          </p>
          <template v-else>
            <p v-if="readiness?.ossConnection?.checkedAt" class="performance-note">
              最近 OSS 只读检测：{{ formatDate(readiness.ossConnection.checkedAt) }} · {{ readiness.ossConnection.message }}（不代表写入权限）
            </p>
            <div class="check-grid">
              <div class="check-item" :class="{ ok: readiness?.ossConfigured }">
                <span>OSS 实际连接</span>
                <strong>{{ readiness?.ossConfigured ? '列表通过' : readiness?.ossConnection?.status === 'unknown' ? '待确认' : '未通过' }}</strong>
              </div>
              <div class="check-item" :class="{ ok: readiness?.sourcePathReadable }">
                <span>Nginx 图片源</span>
                <strong>{{ readiness?.sourcePathReadable ? '可读取' : '不可读取' }}</strong>
              </div>
              <div class="check-item" :class="{ ok: readiness?.noActiveJob }">
                <span>活动任务</span>
                <strong>{{ readiness?.noActiveJob ? '无' : '已有任务' }}</strong>
              </div>
              <div class="check-item" :class="{ ok: (readiness?.sampleReadableCount ?? 0) > 0 }">
                <span>抽样文件</span>
                <strong>{{ readiness?.sampleReadableCount ?? 0 }} / {{ readiness?.sampleSize ?? 0 }} 可读</strong>
              </div>
            </div>

            <div class="facts readiness-facts">
              <span>抽样缺失 {{ readiness?.sampleMissingCount ?? 0 }}</span>
              <span>路径异常 {{ readiness?.sampleInvalidCount ?? 0 }}</span>
              <span>当前可领取 {{ formatNumber(readiness?.pendingCount) }}</span>
              <span>等待上架号 {{ formatNumber(stats.waitingSjhCount) }}</span>
            </div>

            <el-alert
              v-if="readiness?.recommendedAction"
              :title="readiness.recommendedAction"
              type="info"
              :closable="false"
              show-icon
            >
              <template #default>
                <el-button link type="primary" @click="applyRecommendedMode">
                  应用推荐阶段
                </el-button>
              </template>
            </el-alert>

            <ul v-if="readiness?.warnings?.length" class="warning-list">
              <li v-for="warning in readiness.warnings" :key="warning">
                {{ warning }}
              </li>
            </ul>
          </template>
        </MrrSectionCard>

        <MrrSectionCard title="自动迁移" description="按上架号从大到小，自动逐本领取，无需设置批次。">
          <div class="auto-migration-controls">
            <div class="auto-mode-facts">
              <span>迁移顺序<strong>上架号降序</strong></span>
              <span>迁移范围<strong>本轮可领取病案</strong></span>
              <span>原始影像<strong>保留</strong></span>
            </div>
            <el-button v-if="!hasActiveJob" type="primary" :icon="VideoPlay" :loading="loading.start" :disabled="!autoCanStart || loading.cancel || controlBusy" @click="handleStartAutomatic">
              开始迁移
            </el-button>
            <div v-else class="header-actions">
              <MrrStatusTag v-bind="migrationStatusTag(currentJob?.status)" :label="automaticStatus" />
              <span>同一时刻仅允许一个迁移任务</span>
            </div>
            <p v-if="!autoCanStart && !hasActiveJob" class="disabled-reason">
              {{ startDisabledReason || '请重新检查图片来源' }}
            </p>
            <el-button text class="advanced-toggle" @click="advancedVisible = !advancedVisible">
              {{ advancedVisible ? '收起高级设置' : '高级设置（试迁移 / 手动批次）' }}
            </el-button>
          </div>
          <el-form v-show="advancedVisible" label-position="top" class="mrr-edit-form migration-job-form advanced-job-form">
            <el-form-item label="迁移阶段">
              <el-segmented v-model="jobForm.mode" aria-label="迁移阶段" :options="[{ label: '试迁移', value: 'pilot' }, { label: '限定批次', value: 'batch' }, { label: '全量迁移', value: 'full' }]" />
            </el-form-item>

            <el-form-item v-if="jobForm.mode === 'batch'" label="迁移单位">
              <el-segmented v-model="jobForm.migrationUnit" aria-label="迁移单位" :options="[{ label: '逐本病案', value: 'archive' }, { label: '逐张图片', value: 'scan' }]" />
            </el-form-item>
            <el-form-item v-if="archiveMode" label="迁移顺序">
              <span>上架号从大到小</span>
            </el-form-item>
            <el-form-item v-if="jobForm.mode !== 'full'" :label="archiveMode ? '最大迁移病案数量（本）' : '最大处理数量（张）'">
              <el-input-number
                v-model="jobForm.limit"
                :min="1"
                :max="archiveMode || jobForm.mode === 'pilot' ? 1000 : 100000"
                :step="archiveMode ? 10 : jobForm.mode === 'pilot' ? 100 : 1000"
                controls-position="right"
              />
            </el-form-item>

            <template v-if="archiveMode">
              <el-form-item label="最小上架号（可选）">
                <el-input v-model="jobForm.minSjh" maxlength="64" inputmode="numeric" clearable placeholder="不限" />
              </el-form-item>
              <el-form-item label="最大上架号（可选）">
                <el-input v-model="jobForm.maxSjh" maxlength="64" inputmode="numeric" clearable placeholder="不限" />
              </el-form-item>
              <p class="disabled-reason">
                仅处理已关联病案且上架号有效的可领取影像；整本不按目录拆分。失败或待重试图片不会计为整本完成。
              </p>
            </template>
            <el-form-item v-else label="目录范围（可选）">
              <el-select
                v-model="jobForm.folder"
                clearable
                filterable
                placeholder="全部待迁移目录"
              >
                <el-option
                  v-for="item in folders"
                  :key="item.folder"
                  :label="`${item.folder}（${formatNumber(item.cnt)}）`"
                  :value="item.folder"
                />
              </el-select>
            </el-form-item>

            <el-form-item v-if="jobForm.mode === 'full'" label="全量迁移确认短语">
              <el-input v-model="jobForm.confirmation" placeholder="请输入：确认全量迁移" />
            </el-form-item>

            <el-button
              type="primary"
              :icon="VideoPlay"
              :loading="loading.start"
              :disabled="!canStartJob || loading.cancel || controlBusy"
              @click="handleStartJob"
            >
              创建{{ modeLabel(jobForm.mode) }}任务
            </el-button>
            <p v-if="startDisabledReason" class="disabled-reason">
              {{ startDisabledReason }}
            </p>
          </el-form>
        </MrrSectionCard>
      </div>

      <ArchiveMigrationHistory :refresh-key="lastUpdatedAt?.getTime() ?? 0" :active="pollingActive" />

      <MrrSectionCard class="workspace-card">
        <MrrSegmentedTabs :model-value="recordTab" label="迁移记录视图" class="workspace-tabs" sticky @update:model-value="selectRecordTab">
          <el-tab-pane label="迁移记录" name="pending">
            <template #label>
              <span>当前可领取（{{ formatNumber(stats.pendingCount) }}）</span>
            </template>
          </el-tab-pane>
          <el-tab-pane name="waiting">
            <template #label>
              <span>等待上架号（{{ formatNumber(stats.waitingSjhCount) }}）</span>
            </template>
          </el-tab-pane>
        </MrrSegmentedTabs>

        <div class="section-header">
          <div>
            <strong>{{ currentRecordTitle }}</strong>
            <p>{{ currentRecordDescription }}</p>
          </div>
          <div class="result-meta">
            <el-tag type="info">
              当前返回 {{ recordReturned }} 条
            </el-tag>
            <el-tag v-if="recordHasMore" type="warning">
              仍有更多，请缩小条件
            </el-tag>
          </div>
        </div>

        <MrrFilterBar embedded :focus-ring="false">
          <el-form-item class="mrr-filter-field--keyword" label="目录" for="oss-filter-folder">
            <el-select
              id="oss-filter-folder"
              v-model="recordFilters.folder" class="mrr-single-select" aria-label="目录"
              clearable
              filterable
              placeholder="全部目录"
            >
              <el-option
                v-for="item in folders"
                :key="item.folder"
                :label="item.folder"
                :value="item.folder"
              />
            </el-select>
          </el-form-item>
          <el-form-item class="mrr-filter-field--code" label="病案号" for="oss-filter-bah">
            <el-input
              id="oss-filter-bah" v-model="recordFilters.bah" aria-label="病案号"
              clearable
              placeholder="精确病案号"
              @keyup.enter="loadRecords"
            />
          </el-form-item>
          <el-form-item class="mrr-filter-field--code" label="上架号" for="oss-filter-sjh">
            <el-input
              id="oss-filter-sjh" v-model="recordFilters.sjh" aria-label="上架号"
              clearable
              placeholder="精确上架号"
              @keyup.enter="loadRecords"
            />
          </el-form-item>
          <el-form-item label="返回数量" for="oss-filter-limit">
            <el-input-number
              id="oss-filter-limit" v-model="recordFilters.limit" aria-label="返回数量"
              :min="20"
              :max="500"
              :step="20"
              controls-position="right"
            />
          </el-form-item>
          <template #actions>
            <MrrFilterActionButton action="search" :pending="loading.records" :busy="loading.records" @click="loadRecords">
              查询
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" :pending="loading.records" :busy="loading.records" @click="resetRecordFilters">
              重置
            </MrrFilterActionButton>
          </template>
        </MrrFilterBar>

        <el-alert
          v-if="recordTab === 'waiting'"
          title="等待上架号记录不会进入失败或重试"
          description="补齐上架号后无需修改迁移状态，下一次查询和迁移任务会自动把它识别为可领取记录。"
          type="info"
          :closable="false"
          show-icon
        />

        <el-table
          v-loading="loading.records"
          :data="records"
          stripe
          row-key="id"
          empty-text="当前条件下没有记录"
          @selection-change="handleRecordSelection"
        >
          <el-table-column v-if="recordTab === 'pending'" type="selection" width="48" />
          <el-table-column v-bind="tableSequenceColumn(0, records.length)" />
          <el-table-column prop="id" label="Scan ID" width="100" />
          <el-table-column prop="bah" label="病案号" width="128" show-overflow-tooltip />
          <el-table-column prop="sjh" label="上架号" width="128" show-overflow-tooltip>
            <template #default="{ row }">
              {{ row.sjh || '未填写' }}
            </template>
          </el-table-column>
          <el-table-column prop="folder" label="原目录" width="130" show-overflow-tooltip />
          <el-table-column prop="filename" label="文件名" min-width="180" show-overflow-tooltip />
          <el-table-column prop="migrationAttempts" label="尝试" width="80">
            <template #default="{ row }">
              {{ row.migrationAttempts ?? 0 }}
            </template>
          </el-table-column>
          <el-table-column prop="migrationStatus" label="状态" min-width="132" class-name="mrr-table-status-column">
            <template #default="{ row }">
              <MrrStatusTag v-bind="migrationStatusTag(row.migrationStatus)" />
            </template>
          </el-table-column>
          <el-table-column prop="migrationNextRetryAt" label="下次可重试" width="180">
            <template #default="{ row }">
              {{ formatDate(row.migrationNextRetryAt) }}
            </template>
          </el-table-column>
          <el-table-column prop="migrationErrorCode" label="错误码" width="160">
            <template #default="{ row }">
              {{ row.migrationErrorCode || '-' }}
            </template>
          </el-table-column>
        </el-table>

        <div v-if="recordTab === 'pending'" class="record-actions">
          <div class="manual-bah">
            <span>按病案号验证</span>
            <el-input
              v-model="bahInput"
              aria-label="整份上传病案号"
              placeholder="输入病案号"
              :disabled="loading.bah"
              clearable
              @keyup.enter="handleBahUpload"
            />
            <el-input
              v-if="needsManualSjh"
              v-model="manualSjh"
              aria-label="本次住院上架号"
              placeholder="输入本次住院上架号"
              :disabled="loading.bah"
              clearable
              @keyup.enter="handleBahUpload"
            />
            <el-button
              :loading="loading.bah"
              :disabled="hasActiveJob"
              @click="handleBahUpload"
            >
              上传整份病案
            </el-button>
          </div>
          <el-button
            type="primary"
            :icon="UploadFilled"
            :disabled="!selectedPendingIds.length || hasActiveJob"
            :loading="loading.manual"
            @click="handleManualUpload"
          >
            手工上传 {{ selectedPendingIds.length }} 条
          </el-button>
        </div>
      </MrrSectionCard>

      <MrrDataTablePanel title="迁移任务历史">
        <template #actions>
          <el-button :icon="Refresh" :loading="loading.jobs" @click="loadJobs">
            刷新任务
          </el-button>
        </template>

        <el-alert
          v-if="jobHistoryError"
          type="warning"
          :closable="false"
          show-icon
          :title="jobHistoryPage == null ? '尚未取得任务历史，请点击刷新任务重试。' : `任务历史读取失败，当前仍显示上次成功读取的第 ${jobHistoryPage} 页。可点击刷新任务重试。`"
        />
        <el-table v-loading="loading.jobs" :data="jobs" stripe empty-text="暂无迁移任务">
          <el-table-column v-bind="tableSequenceColumn(jobRowOffset, jobs.length)" />
          <el-table-column prop="id" label="任务" width="80" />
          <el-table-column label="阶段" width="110">
            <template #default="{ row }">
              {{ modeLabel(row.mode) }}{{ row.migrationUnit === 'archive' ? ' · 逐本' : '' }}
            </template>
          </el-table-column>
          <el-table-column prop="scopeValue" label="迁移范围" min-width="140">
            <template #default="{ row }">
              {{ jobScope(row) }}
            </template>
          </el-table-column>
          <el-table-column label="计划" width="100">
            <template #default="{ row }">
              {{ row.mode === 'auto' && !['completed', 'completed_with_errors'].includes(row.status ?? '') ? '自动' : `${formatNumber(row.totalCount)} ${unitLabel(row)}` }}
            </template>
          </el-table-column>
          <el-table-column label="已处理" width="100">
            <template #default="{ row }">
              {{ formatNumber(row.processedCount) }} {{ unitLabel(row) }}
            </template>
          </el-table-column>
          <el-table-column label="未完成" width="115">
            <template #default="{ row }">
              {{ formatNumber(row.failedCount) }} {{ unitLabel(row) }}
            </template>
          </el-table-column>
          <el-table-column label="处理进度" width="150">
            <template #default="{ row }">
              <span v-if="row.mode === 'auto' && !['completed', 'completed_with_errors'].includes(row.status ?? '')">按需领取</span>
              <el-progress v-else :percentage="Math.min(100, Number(row.rate || 0))" :stroke-width="8" />
            </template>
          </el-table-column>
          <el-table-column label="状态" min-width="144" class-name="mrr-table-status-column">
            <template #default="{ row }">
              <MrrStatusTag v-bind="migrationStatusTag(row.status)" />
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="180">
            <template #default="{ row }">
              {{ formatDate(row.createdAt) }}
            </template>
          </el-table-column>
          <el-table-column
            label="操作"
            :width="jobActionColumnWidth"
            fixed="right"
            align="center"
          >
            <template #default="{ row }">
              <MrrTableActions
                :actions="jobActions"
                :max-inline="jobMaxInlineActions"
                @select="handleJobAction($event, row)"
              />
            </template>
          </el-table-column>
        </el-table>

        <template #pagination>
          <el-pagination
            v-model:current-page="jobPage"
            v-model:page-size="jobSize"
            :disabled="loading.jobs"
            :page-sizes="[10, 20, 50]"
            :total="jobTotal"
            layout="total, prev, pager, next, jumper, sizes"
            @size-change="loadJobs"
            @current-change="loadJobs"
          />
        </template>
      </MrrDataTablePanel>

      <MrrDataTablePanel title="迁移日志与失败处理" description="按结果或 Scan ID 定位记录；核对问题后才能重置永久失败。">
        <template #actions>
          <el-button
            :icon="RotateCcw"
            :disabled="!failedLogScanIds.length || hasActiveJob || loading.logs"
            :loading="loading.retry"
            @click="handleRetryFailed"
          >
            重置失败记录 {{ failedLogScanIds.length }} 条
          </el-button>
        </template>

        <template #filters>
          <el-alert
            v-if="retryFeedback"
            :title="retryFeedback.message"
            :type="retryFeedback.type"
            :closable="false"
            show-icon
          />

          <MrrFilterBar embedded :focus-ring="false">
            <el-form-item label="结果" for="oss-filter-log-status">
              <el-select id="oss-filter-log-status" v-model="logStatus" class="mrr-single-select" aria-label="结果" clearable placeholder="全部状态">
                <el-option label="成功" value="success" />
                <el-option label="永久失败" value="failed" />
                <el-option label="等待重试" value="retry_wait" />
                <el-option label="等待上架号" value="waiting_sjh" />
                <el-option label="已跳过" value="skipped" />
              </el-select>
            </el-form-item>
            <el-form-item label="Scan ID" for="oss-filter-log-id">
              <el-input-number
                id="oss-filter-log-id" v-model="logScanId" aria-label="Scan ID"
                :min="1"
                controls-position="right"
                placeholder="精确 ID"
              />
            </el-form-item>
            <template #actions>
              <MrrFilterActionButton action="search" :pending="loading.logs" :busy="loading.logs" @click="loadLogs">
                查询
              </MrrFilterActionButton>
              <MrrFilterActionButton action="reset" :pending="loading.logs" :busy="loading.logs" @click="resetLogFilters">
                重置
              </MrrFilterActionButton>
            </template>
          </MrrFilterBar>
        </template>

        <el-table
          v-loading="loading.logs"
          :data="logs"
          stripe
          empty-text="暂无迁移日志"
          @selection-change="handleLogSelection"
        >
          <el-table-column type="selection" width="48" :selectable="logSelectable" />
          <el-table-column v-bind="tableSequenceColumn(logRowOffset, logs.length)" />
          <el-table-column prop="scanId" label="Scan ID" width="100" />
          <el-table-column prop="localPath" label="迁移来源" min-width="200" show-overflow-tooltip />
          <el-table-column prop="migrationStatus" label="结果" min-width="132" class-name="mrr-table-status-column">
            <template #default="{ row }">
              <MrrStatusTag v-bind="migrationStatusTag(row.migrationStatus)" />
            </template>
          </el-table-column>
          <el-table-column prop="fileSize" label="文件大小" width="110">
            <template #default="{ row }">
              {{ formatFileSize(row.fileSize) }}
            </template>
          </el-table-column>
          <el-table-column prop="checksumMd5" label="MD5" width="250" show-overflow-tooltip />
          <el-table-column prop="errorMessage" label="错误信息" min-width="280" show-overflow-tooltip>
            <template #default="{ row }">
              {{ row.errorMessage || '-' }}
            </template>
          </el-table-column>
          <el-table-column label="时间" width="180">
            <template #default="{ row }">
              {{ formatDate(row.migratedAt || row.createdAt) }}
            </template>
          </el-table-column>
          <el-table-column
            label="操作"
            :width="logActionColumnWidth"
            fixed="right"
            align="center"
          >
            <template #default="{ row }">
              <MrrTableActions
                :actions="logActions(row)"
                :max-inline="logMaxInlineActions"
                @select="handleLogAction($event, row)"
              />
            </template>
          </el-table-column>
        </el-table>

        <template #pagination>
          <el-pagination
            v-model:current-page="logPage"
            v-model:page-size="logSize"
            :page-sizes="[10, 20, 50, 100]"
            :total="logTotal"
            layout="total, prev, pager, next, jumper, sizes"
            @size-change="loadLogs"
            @current-change="loadLogs"
          />
        </template>
      </MrrDataTablePanel>
    </template>

    <MrrDialog v-model="migrationPreviewVisible" align-center title="当前影像预览" width="min(900px, 92vw)" :destroy-on-close="false" :footer="false">
      <p class="text-sm text-gray-500">
        按当前有效 Scan ID 重新授权读取，不代表历史迁移时的字节快照。
      </p>
      <div v-loading="migrationPreviewLoading" style="min-height: 160px; text-align: center;">
        <el-alert v-if="migrationPreviewError" :title="migrationPreviewError" type="warning" :closable="false" />
        <img v-if="migrationPreviewUrl" :src="migrationPreviewUrl" alt="当前影像" style="max-width: 100%; max-height: 65vh; object-fit: contain;">
      </div>
    </MrrDialog>

    <UploadResultDialog v-model="uploadResultVisible" :upload-result="uploadResult" />

    <MrrDrawer v-model="jobDrawerVisible" :footer="false" :destroy-on-close="false" title="迁移任务详情" size="460px">
      <p v-if="jobDetailId != null">
        当前查看任务 #{{ jobDetailId }}
      </p>
      <div v-loading="loading.detail">
        <el-alert v-if="jobDetailError" title="任务详情暂不可用，请重新加载后查看最新状态。" type="warning" :closable="false" show-icon />
        <el-button v-if="jobDetailError" :loading="loading.detail" @click="reloadJobDetail">
          重新加载详情
        </el-button>
        <MigrationStageMetrics v-if="jobDetail?.mode === 'auto'" :job="jobDetail" />
        <el-descriptions v-if="jobDetail" direction="vertical" class="mrr-detail-descriptions" :column="1" border>
          <el-descriptions-item label="任务 ID">
            {{ jobDetail.id }}
          </el-descriptions-item>
          <el-descriptions-item label="阶段">
            {{ modeLabel(jobDetail.mode) }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <MrrStatusTag v-bind="migrationStatusTag(jobDetail.status)" />
          </el-descriptions-item>
          <el-descriptions-item label="迁移范围">
            {{ jobScope(jobDetail) }}
          </el-descriptions-item>
          <el-descriptions-item label="请求数量">
            {{ jobDetail.mode === 'auto' ? '自动领取' : `${formatNumber(jobDetail.requestedCount)} ${unitLabel(jobDetail)}` }}
          </el-descriptions-item>
          <el-descriptions-item label="快照上界 ID">
            {{ jobDetail.maxScanId ?? '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="处理进度">
            {{ formatNumber(jobDetail.processedCount) }} {{ unitLabel(jobDetail) }}{{ jobDetail.mode !== 'auto' ? ` / ${formatNumber(jobDetail.totalCount)} ${unitLabel(jobDetail)}` : '（自动领取）' }}
          </el-descriptions-item>
          <el-descriptions-item :label="jobDetail.migrationUnit === 'archive' ? '未完整病案' : '未完成数量'">
            {{ formatNumber(jobDetail.failedCount) }} {{ unitLabel(jobDetail) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="jobDetail.migrationUnit === 'archive'" label="当前 / 最近病案">
            {{ jobDetail.currentArchiveSjh || '-' }} · {{ formatNumber(jobDetail.currentArchiveMigrated ?? 0) }} / {{ formatNumber(jobDetail.currentArchiveTotal ?? 0) }} 张
          </el-descriptions-item>
          <el-descriptions-item v-if="jobDetail.migrationUnit === 'archive'" label="图片处理">
            {{ formatNumber(jobDetail.processedImages ?? 0) }} 张 · 未成功 {{ formatNumber(jobDetail.failedImages ?? 0) }} 张
          </el-descriptions-item>
          <el-descriptions-item label="创建者">
            {{ jobDetail.createdBy || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ formatDate(jobDetail.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="开始时间">
            {{ formatDate(jobDetail.startedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="完成时间">
            {{ formatDate(jobDetail.completedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="错误信息">
            {{ jobDetail.errorMessage || '-' }}
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </MrrDrawer>
  </MrrPageShell>
</template>

<style scoped>
.auto-migration-controls { display: flex; flex-direction: column; gap: var(--mrr-space-3, 12px); align-items: flex-start; }
.auto-mode-facts { display: grid; gap: var(--mrr-space-2, 8px); width: 100%; }
.auto-mode-facts span { display: flex; gap: var(--mrr-space-3); align-items: baseline; justify-content: space-between; color: var(--mrr-muted-foreground); }
.auto-mode-facts strong { font-weight: 500; color: var(--mrr-foreground); }
.advanced-toggle { padding-inline: 0; margin-left: 0; }
.advanced-job-form { padding-top: var(--mrr-space-4); margin-top: var(--mrr-space-3); border-top: 1px solid var(--mrr-border); }

.archive-job-progress { display: grid; gap: var(--mrr-space-3, 12px); padding: var(--mrr-space-4, 16px); margin-block: var(--mrr-space-4, 16px); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-md); }

.section-header,
.header-actions,
.result-meta,
.facts,
.record-actions,
.manual-bah,
.refresh-state {
  display: flex;
  align-items: center;
}

.section-header,
.record-actions {
  gap: var(--mrr-space-4);
  justify-content: space-between;
}

.section-header p,
.disabled-reason {
  margin: 0;
}

.section-header p,
.disabled-reason {
  margin-top: var(--mrr-space-2);
  color: var(--mrr-muted-foreground);
}

.header-actions,
.result-meta,
.facts,
.record-actions,
.manual-bah,
.refresh-state {
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
}

/* 位于页头操作区内：与相邻按钮垂直居中，不再带 6px 上边距。 */
.refresh-state {
  justify-content: flex-end;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.primary-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.3fr) minmax(340px, 0.7fr);
  gap: var(--mrr-page-gap);
}

.check-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-space-3);
}

.check-item {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  background: var(--mrr-section-heading-bg);
  border-radius: var(--mrr-radius-md);
}

.check-item strong {
  font-variant-numeric: tabular-nums;
  color: var(--mrr-tone-warning-ink);
}

.check-item.ok strong {
  color: var(--mrr-tone-success-ink);
}

.facts {
  margin: var(--mrr-space-3) 0;
  color: var(--mrr-muted-foreground);
}

.readiness-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 145px), 1fr));
  gap: var(--mrr-space-2);
  padding: var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.migration-job-form > .el-button {
  justify-self: start;
  max-width: 100%;
  margin-top: var(--mrr-space-1);
}

.warning-list {
  display: grid;
  gap: var(--mrr-space-2);
  padding-left: var(--mrr-space-5);
  margin: var(--mrr-space-3) 0 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.6;
  color: var(--mrr-tone-warning-ink);
  list-style: disc;
}

.disabled-reason {
  font-size: var(--mrr-font-size-xs);
}

.current-job-card {
  border-left: 3px solid var(--mrr-primary);
}

.mrr-section-card.workspace-card {
  overflow: hidden;
  overflow: clip;
}

.mrr-section-card.workspace-card :deep(.el-card__body) {
  padding-top: var(--mrr-space-2);
  overflow: visible;
}

.workspace-tabs {
  --mrr-segmented-sticky-bg: var(--mrr-card);

  margin-bottom: var(--mrr-space-4);
}

/* 本页页签只负责切换列表口径，内容在页签外；由页签根节点吸顶才能覆盖整张卡片。 */
.workspace-tabs.mrr-segmented-tabs--sticky {
  position: sticky;
  top: var(--g-page-sticky-start, 0);
  z-index: var(--mrr-z-sticky);
  padding-block: var(--mrr-space-1);
  background: var(--mrr-card);
}

.workspace-tabs.mrr-segmented-tabs--sticky > :deep(.el-tabs__header) {
  position: static;
  padding-block: 0;
  background: transparent;
}

.section-header {
  margin-bottom: var(--mrr-space-3);
}

.record-actions {
  padding-top: var(--mrr-space-3);
  margin-top: var(--mrr-space-3);
  border-top: 1px solid var(--mrr-border);
}

.manual-bah :deep(.el-input) {
  width: 220px;
}

:deep(.el-input-number),
:deep(.el-select) {
  width: 100%;
}

@media (max-width: 1100px) {
  .primary-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 720px) {
  .check-grid,
  .section-header,
  .record-actions {
    flex-direction: column;
    align-items: flex-start;
  }

  .manual-bah {
    width: 100%;
  }

  .manual-bah :deep(.el-input) {
    width: 100%;
  }
}
</style>
