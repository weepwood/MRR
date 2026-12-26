<script setup lang="ts">
import type { InputInstance } from 'element-plus'
import type {
  ArchiveRelationDetail,
  ArchiveSearchResult,
  ComparisonStatus,
  DataQualityIssue,
  DataQualitySummary,
  DataRelationOverview,
  QualityCheck,
  RepairPreview,
} from '@/api/modules/data-relations'
/* eslint-disable antfu/if-newline, curly */
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import {
  getArchiveRelationDetail,
  getDataQualityIssues,
  getDataQualityRepairPreview,
  getDataQualitySummary,
  getDataRelationOverview,
  runDataQualityChecks,
  searchDataRelationArchives,
} from '@/api/modules/data-relations'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDrawer from '@/components/MrrDrawer/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrIllustration from '@/components/MrrIllustration/index.vue'
import MrrResizeHandle from '@/components/MrrResizeHandle/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrSegmentedTabs from '@/components/MrrSegmentedTabs/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { formatDateTime } from '@/utils/display-format'
import { readEncounterIdentity, sameReadEncounter } from '@/utils/encounter-read-identity'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import ArchiveManifestCard from './ArchiveManifestCard.vue'
import ArchiveReconciliationWorkbench from './components/ArchiveReconciliationWorkbench.vue'
import ArchiveScanInspector from './components/ArchiveScanInspector.vue'
import CensusWorkbench from './components/CensusWorkbench.vue'
import { qualityRuleCount, qualityRuleScope, qualityRunCount, qualityRunNote } from './components/quality-observation-semantics'
import QualityCaseReview from './components/QualityCaseReview.vue'
import RelationCoverageCard from './components/RelationCoverageCard.vue'
import { formatNumber, formatPercent } from './relation-format'
import RepairOrderPanel from './RepairOrderPanel.vue'

defineOptions({ name: 'DataRelationWorkbenchPage' })

const props = withDefaults(defineProps<{ archiveOnly?: boolean }>(), { archiveOnly: false })

const canReadQualitySamples = computed(() => hasPermission('record:read') && hasPermission('system:read'))
const canRunChecks = computed(() => hasPermission('system:read') && hasPermission('system:manage'))
const canRepair = computed(() => hasPermission('system:manage') && hasPermission('record:manage'))
const overviewLoading = ref(false)
const searchLoading = ref(false)
const detailLoading = ref(false)
const checking = ref(false)
const previewLoading = ref(false)
const activeTab = ref(props.archiveOnly ? 'archive' : 'overview')
const detailRecordTab = ref('statistics')
const overview = ref<DataRelationOverview | null>(null)
const qualitySummary = ref<DataQualitySummary | null>(null)
const issues = ref<DataQualityIssue[]>([])
const qualityLoading = ref(false)
const qualityFailed = ref(false)
const qualityLoaded = ref(false)
const sampleRegion = ref<HTMLElement>()

const railWidth = ref(260)
const railDivider = ref<InstanceType<typeof MrrResizeHandle>>()

const searchType = ref('BAH')
const searchValue = ref('')
const mockExamples = (import.meta.env.MODE === 'mock' || import.meta.env.MODE === 'pages') && String(import.meta.env.VITE_BUILD_MOCK) === 'true'
  ? [{ bah: '26070000', title: '常规核对' }, { bah: '26070001', title: '未分类影像' }, { bah: '26070006', title: '迁移失败' }]
  : []
function tryExample(bah: string) {
  if (!canReadQualitySamples.value || !mockExamples.some(item => item.bah === bah)) return
  searchType.value = 'BAH'
  searchValue.value = bah
  void searchArchives()
}

const archiveSearchInput = ref<InputInstance>()
const searchPrompt = computed(() => searchType.value === 'ARCHIVE_ID' ? '输入病案主档 ID' : searchType.value === 'SJH' ? '输入上架号' : '输入病案号')
function focusSearch() {
  archiveSearchInput.value?.focus()
}

const searchResults = ref<ArchiveSearchResult[]>([])
const selectedArchive = ref<ArchiveSearchResult | null>(null)
const searchError = ref(false)
const searchCompleted = ref(false)
const detailError = ref(false)
const detailRegion = ref<HTMLElement>()
const archiveHeading = ref<HTMLElement>()
const archiveSectionBar = ref<HTMLElement>()
const archiveSectionStage = ref<HTMLElement>()
let stageHeightTimer: number | undefined
let settleStageHeight: (() => void) | undefined
let searchVersion = 0
let detailVersion = 0
let searchController: AbortController | undefined
let detailController: AbortController | undefined
let overviewVersion = 0
let qualityVersion = 0
let sessionVersion = 0
const relationDetail = ref<ArchiveRelationDetail | null>(null)
type ArchiveTask = 'images' | 'manifest' | 'repairs' | 'comparison' | 'records'
const archiveTask = ref<ArchiveTask>('images')
const showArchiveRecords = computed(() => !props.archiveOnly || archiveTask.value === 'records')
const archiveTasks = computed(() => {
  const tasks: { key: ArchiveTask, label: string }[] = []
  if (canReadQualitySamples.value) {
    tasks.push({ key: 'images', label: '影像核对' })
    if (props.archiveOnly) tasks.push({ key: 'records', label: '病案资料' })
    tasks.push({ key: 'manifest', label: '文件完整性' })
  }
  if (canRepair.value) tasks.push({ key: 'repairs', label: '修复工单' })
  if (!props.archiveOnly) tasks.push({ key: 'comparison', label: '字段对比' }, { key: 'records', label: '关联记录' })
  return tasks
})
function matchLabel(type: ArchiveSearchResult['matchType']) {
  return type === 'EXACT' ? '精确匹配' : type === 'IMPLICIT_SHELF' ? '低位病案号匹配' : '格式差异'
}
const archiveSearchRegion = ref<HTMLElement>()
// 仅独立工作台在本次详情身份校验完成后切换；治理页保留原定位结果和分区。
const archiveFocused = computed(() => props.archiveOnly && canReadQualitySamples.value
  && !detailLoading.value && !detailError.value && !!selectedArchive.value && !!relationDetail.value
  && Number(relationDetail.value.archive.id) === selectedArchive.value.id)
watch(canRepair, (allowed) => {
  if (!allowed && archiveTask.value === 'repairs') archiveTask.value = 'images'
}, { flush: 'sync' })
// Older servers may still compare the first same-BAH patient sample. It is not confirmed for this encounter.
const visibleComparisons = computed(() => (relationDetail.value?.comparisons ?? []).filter(row => row.source !== 'mr_patient'))
const linkedPatient = computed(() => {
  const observation = relationDetail.value?.patientRelation
  const patient = observation?.patient
  if (observation?.identityState !== 'MATCH' || observation?.state !== 'LINKED' || !patient || patient.relationMode !== 'ARCHIVE_ID'
    || typeof patient.archiveId !== 'string' || patient.archiveId !== String(relationDetail.value?.archive.id)) { return null }
  return patient
})
const pageReview = computed(() => {
  const summary = relationDetail.value?.scanSummary
  const missing = summary?.missingPageValueCount
  const excess = summary?.repeatedPageValueExcess
  const active = summary?.activeCount
  if (typeof missing !== 'number' || typeof excess !== 'number' || typeof active !== 'number'
    || ![missing, excess, active].every(value => Number.isSafeInteger(value) && value >= 0)
    || missing + excess > active) { return null }
  return { missing, excess }
})
const patientLinkLabel = computed(() => {
  const observation = relationDetail.value?.patientRelation
  if (observation?.state === 'LINKED' && observation.identityState === 'REVIEW_REQUIRED') { return '身份待核实' }
  if (linkedPatient.value) { return '外键已关联，编号一致' }
  if (observation?.state === 'UNLINKED' && observation.patient === null) { return '未关联' }
  if (observation?.state === 'CONFLICT' || observation?.state === 'LINKED') { return '关联冲突' }
  return '未知'
})

// 只摘出需要核对的观测；完整计数和统计口径留在资料区。不能从其他指标反推缺失的分项。
function observedCount(value: unknown) {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : null
}
function formatScanCount(value: unknown) {
  return formatNumber(props.archiveOnly ? observedCount(value) : value)
}
const archiveReviewNotes = computed(() => {
  const notes: string[] = []
  const pages = pageReview.value
  if (!pages) notes.push('页码分项未知')
  if (pages?.missing) notes.push(`空页码 ${formatNumber(pages.missing)} 行`)
  if (pages?.excess) notes.push(`同页多出 ${formatNumber(pages.excess)} 行`)
  const candidates = observedCount(relationDetail.value?.scanSummary?.unlinkedCandidateCount)
  if (candidates === null) notes.push('未关联候选扫描行未知')
  else if (candidates > 0) notes.push(`未关联候选扫描行 ${formatNumber(candidates)}`)
  if (patientLinkLabel.value === '关联冲突') notes.push('患者外键关联冲突')
  if (patientLinkLabel.value === '未知') notes.push('患者外键关联未知')
  return notes
})

const issueSeverity = ref('ALL')
const issueKeyword = ref('')
const issueRule = ref('')
const issueFiltersActive = computed(() => issueSeverity.value !== 'ALL' || !!issueRule.value || !!issueKeyword.value.trim())
function resetIssueFilters() {
  issueSeverity.value = 'ALL'
  issueRule.value = ''
  issueKeyword.value = ''
}
const repairPreview = ref<RepairPreview | null>(null)
const previewVisible = ref(false)
const previewError = ref(false)
const previewIssue = ref<DataQualityIssue>()
let previewVersion = 0
function invalidatePreview() {
  previewVersion++
  previewLoading.value = false
  repairPreview.value = null
  previewError.value = false
  previewIssue.value = undefined
}
watch(previewVisible, (visible) => {
  if (!visible) invalidatePreview()
}, { flush: 'sync' })
function invalidateArchiveDetail() {
  ++detailVersion
  detailController?.abort()
  detailController = undefined
  detailLoading.value = false
  selectedArchive.value = null
  relationDetail.value = null
  detailError.value = false
  archiveTask.value = 'images'
  clearArchiveStageHeight()
}

async function changeArchive() {
  if (!props.archiveOnly || !canReadQualitySamples.value) return
  const previous = selectedArchive.value?.id
  invalidateArchiveDetail()
  const current = detailVersion
  await nextTick()
  if (current !== detailVersion) return
  const candidate = archiveSearchRegion.value?.querySelector<HTMLElement>(`[data-candidate-id="${previous}"]`)
  if (candidate) candidate.focus()
  else focusSearch()
}

function invalidateArchiveSearch() {
  ++searchVersion
  searchController?.abort()
  searchController = undefined
  searchLoading.value = false
  searchResults.value = []
  searchError.value = false
  searchCompleted.value = false
  invalidateArchiveDetail()
}
watch([searchType, () => searchValue.value.trim()], invalidateArchiveSearch, { flush: 'sync' })

let deactivated = false
function resetPage() {
  previewVisible.value = false
  invalidatePreview()
  invalidateArchiveSearch()
  ++overviewVersion
  ++qualityVersion
  ++sessionVersion
  overview.value = null
  qualitySummary.value = null
  issues.value = []
  qualityLoading.value = false
  qualityFailed.value = false
  qualityLoaded.value = false
  resetIssueFilters()
  overviewLoading.value = false
  checking.value = false
  activeTab.value = props.archiveOnly ? 'archive' : 'overview'
  searchValue.value = ''
  searchType.value = 'BAH'
  railDivider.value?.cancel()
  railWidth.value = 260
  issueSeverity.value = 'ALL'
}
watch([() => useUserStore().token, () => useUserStore().sessionEpoch], resetPage, { flush: 'sync' })
watch(canReadQualitySamples, (allowed) => {
  if (!allowed) {
    invalidateArchiveSearch()
    searchValue.value = ''
    if (!props.archiveOnly && activeTab.value === 'archive') activeTab.value = 'overview'
    ++qualityVersion
    qualityLoading.value = false
    qualityLoaded.value = false
    issues.value = []
    resetIssueFilters()
    invalidatePreview()
    previewVisible.value = false
  }
  if (!deactivated && !props.archiveOnly && hasPermission('system:read')) void loadQualityData().catch(() => {})
}, { flush: 'sync' })
watch(() => props.archiveOnly, () => {
  resetPage()
  if (!props.archiveOnly) void loadDashboard()
}, { flush: 'sync' })
onDeactivated(() => {
  deactivated = true
  resetPage()
})
onActivated(() => {
  if (!deactivated) return
  deactivated = false
  if (!props.archiveOnly) void loadDashboard()
})
onBeforeUnmount(() => {
  railDivider.value?.cancel()
  invalidatePreview()
  invalidateArchiveSearch()
  clearArchiveStageHeight()
  ++overviewVersion
  ++qualityVersion
  ++sessionVersion
})

const issueActions: MrrTableAction[] = [
  {
    key: 'locate',
    label: '定位病案',
    icon: 'i-lucide:map-pin',
    tone: 'primary',
    placement: 'inline',
  },
  {
    key: 'preview',
    label: '修复预览',
    icon: 'i-lucide:wrench',
    tone: 'warning',
  },
]
const {
  maxInlineActions: issueMaxInlineActions,
  actionColumnWidth: issueActionColumnWidth,
} = useTableActionLayout(issueActions.length, 2)

const relationRunChanged = computed(() => !!overview.value && !!qualitySummary.value
  && overview.value.latestQualityRun?.id !== qualitySummary.value.latestRun?.id)
const latestRun = computed(() => qualitySummary.value ? qualitySummary.value.latestRun : overview.value?.latestQualityRun ?? null)
const checks = computed<QualityCheck[]>(() => qualitySummary.value?.checks ?? [])
const issueRules = computed(() => [...new Map([...checks.value.map(check => [checkCode(check), checkName(check)] as const), ...issues.value.map(issue => [issueCode(issue), issueName(issue)] as const)])].filter(([code]) => !!code).map(([code, name]) => ({ code, name })))
watch(issueRules, (rules) => {
  if (issueRule.value && !rules.some(rule => rule.code === issueRule.value)) issueRule.value = ''
})
function sampleCountForRule(code: string) {
  return issues.value.filter(issue => issueCode(issue) === code).length
}
async function inspectRule(check: QualityCheck) {
  resetIssueFilters()
  issueRule.value = checkCode(check)
  await nextTick()
  sampleRegion.value?.focus({ preventScroll: true })
  sampleRegion.value?.scrollIntoView({ block: 'start' })
}
const filteredIssues = computed(() => {
  const keyword = issueKeyword.value.trim().toLowerCase()
  return issues.value.filter((issue) => {
    if (issueSeverity.value !== 'ALL' && issue.severity !== issueSeverity.value) return false
    if (issueRule.value && issueCode(issue) !== issueRule.value) return false
    if (!keyword) return true
    return [
      issue.checkCode,
      issue.check_code,
      issue.checkName,
      issue.check_name,
      issue.entityType,
      issue.entity_type,
      issue.entityId,
      issue.entity_id,
      issue.bah,
      issue.sjh,
      issue.detail,
    ].some(value => String(value ?? '').toLowerCase().includes(keyword))
  })
})

function checkCode(check: QualityCheck) {
  return check.checkCode ?? check.check_code ?? 'UNKNOWN'
}

function checkName(check: QualityCheck) {
  return check.checkName ?? check.check_name ?? checkCode(check)
}

function checkIssueCount(check: QualityCheck) {
  return qualityRuleCount(check)
}

function issueCode(issue: DataQualityIssue) {
  return issue.checkCode ?? issue.check_code ?? 'UNKNOWN'
}

function issueName(issue: DataQualityIssue) {
  return issue.checkName ?? issue.check_name ?? issueCode(issue)
}

function issueEntityType(issue: DataQualityIssue) {
  return issue.entityType ?? issue.entity_type ?? '—'
}

function issueEntityId(issue: DataQualityIssue) {
  return issue.entityId ?? issue.entity_id ?? '—'
}

function comparisonTagType(status: ComparisonStatus) {
  if (status === 'EXACT') return 'success'
  if (status === 'FORMAT_ONLY' || status === 'NO_CANONICAL') return 'warning'
  if (status === 'MISSING') return 'neutral'
  return 'danger'
}

function comparisonLabel(status: ComparisonStatus) {
  return {
    EXACT: '样本一致',
    FORMAT_ONLY: '样本格式差异',
    CONFLICT: '样本差异',
    MISSING: '未观察到值',
    NO_CANONICAL: '主档值为空',
  }[status]
}

async function loadOverview() {
  const current = ++overviewVersion
  overviewLoading.value = true
  try {
    const response = await getDataRelationOverview()
    if (current === overviewVersion) overview.value = response.data ?? null
  }
  finally {
    if (current === overviewVersion) overviewLoading.value = false
  }
}

function clearQualityEvidence() {
  ++qualityVersion
  qualityLoading.value = false
  qualityFailed.value = true
  previewVisible.value = false
  qualityLoaded.value = false
  qualitySummary.value = null
  issues.value = []
  resetIssueFilters()
}

async function loadQualityData() {
  const session = sessionVersion
  const current = ++qualityVersion
  qualityLoading.value = true
  qualityFailed.value = false
  try {
    // Pin sample reads to the summary's run; on summary failure still check
    // sample access so a transport failure cannot mask an authorization denial.
    const summaryRequest = getDataQualitySummary()
    const sampleRequest = canReadQualitySamples.value
      ? summaryRequest.then(
          (response) => {
            if (current !== qualityVersion || !canReadQualitySamples.value) { return { data: [] as DataQualityIssue[] } }
            const run = response.data?.latestRun
            if (run === null) { return { data: [] as DataQualityIssue[] } }
            if (!run || !Number.isSafeInteger(run.id) || run.id <= 0) { throw new Error('检查批次编号无效') }
            return getDataQualityIssues(300, run.id)
          },
          error => current === qualityVersion && canReadQualitySamples.value && !isSessionAccessDenied(error)
            ? getDataQualityIssues(300)
            : { data: [] as DataQualityIssue[] },
        )
      : Promise.resolve({ data: [] as DataQualityIssue[] })
    const [summaryResult, issueResult] = await Promise.allSettled([summaryRequest, sampleRequest])
    if (session !== sessionVersion) return
    const failures = [summaryResult, issueResult].filter(result => result.status === 'rejected')
    const failure = failures.find(result => isSessionAccessDenied(result.reason)) ?? failures[0]
    if (current !== qualityVersion) {
      if (failure && isSessionAccessDenied(failure.reason)) clearQualityEvidence()
      return
    }
    if (failure) throw failure.reason
    if (summaryResult.status !== 'fulfilled' || issueResult.status !== 'fulfilled') throw new Error('Invalid quality response')
    const summaryResponse = summaryResult.value
    const issueResponse = issueResult.value
    if (!summaryResponse.data || !Array.isArray(issueResponse.data)) throw new Error('Invalid quality response')
    if (previewIssue.value && (qualitySummary.value?.latestRun?.id !== summaryResponse.data.latestRun?.id
      || !issueResponse.data.some(issue => issue.id === previewIssue.value?.id))) {
      previewVisible.value = false
    }
    qualitySummary.value = summaryResponse.data
    issues.value = canReadQualitySamples.value ? issueResponse.data : []
    qualityLoaded.value = canReadQualitySamples.value
  }
  catch (error) {
    if (current === qualityVersion) {
      qualityFailed.value = true
      if (isSessionAccessDenied(error)) {
        clearQualityEvidence()
      }
    }
    throw error
  }
  finally {
    if (current === qualityVersion) qualityLoading.value = false
  }
}

function retryQualityData() {
  void loadQualityData().catch(() => {})
}

async function loadDashboard() {
  const current = sessionVersion
  try {
    await Promise.all([loadOverview(), loadQualityData()])
  }
  catch {
    if (current === sessionVersion) ElMessage.error('病案工作台加载失败')
  }
}

const archiveShelf = computed(() => {
  const archive = relationDetail.value?.archive
  const sjh = archive?.sjh
  return canReadQualitySamples.value && archive?.resolutionState === 'UNIQUE_MATCH'
    && typeof sjh === 'string' && /^\d{4,}$/.test(sjh)
    && selectedArchive.value?.sjh === sjh && selectedArchive.value.bah === archive.bah
    ? sjh
    : null
})

function identityLabel(state: unknown) {
  switch (state) {
    case 'MATCH': return '编号一致'
    case 'CODE_CONFLICT': return '编号冲突'
    case 'REVIEW_REQUIRED': return '待核实'
    case 'UNLINKED_CANDIDATE': return '未关联候选'
    default: return '未核实'
  }
}

function validArchive(row: ArchiveSearchResult) {
  return Number.isSafeInteger(row?.id) && row.id > 0
}

function clearDeniedArchive() {
  resetPage()
  searchError.value = true
}

async function searchArchives(openSingle = true) {
  const session = sessionVersion
  if (!canReadQualitySamples.value) return
  const value = searchValue.value.trim()
  if (!value) {
    ElMessage.warning('请输入查询值')
    return
  }

  if (searchLoading.value) return
  invalidateArchiveSearch()
  const current = searchVersion
  const controller = new AbortController()
  searchController = controller
  searchLoading.value = true
  try {
    const response = await searchDataRelationArchives(searchType.value, value, 20, controller.signal)
    if (current !== searchVersion) return
    if (!Array.isArray(response.data) || !response.data.every(validArchive)) throw new Error('Invalid archive search results')
    searchResults.value = response.data
    searchCompleted.value = true
    if (openSingle && searchResults.value.length === 1) {
      void openArchive(searchResults.value[0])
    }
  }
  catch (error) {
    if (session !== sessionVersion) return
    if (isSessionAccessDenied(error)) clearDeniedArchive()
    else if (current === searchVersion) searchError.value = true
  }
  finally {
    if (current === searchVersion) {
      searchLoading.value = false
      searchController = undefined
    }
  }
}

// 选中病案后只在身份卡未完整进入视口时补一次最小滚动，避免把页头与检索区整屏推走。
function revealArchiveDetail() {
  const region = detailRegion.value
  if (!region) return
  const header = region.querySelector<HTMLElement>('.archive-header-card') ?? region
  const bounds = header.getBoundingClientRect()
  if (!bounds.width && !bounds.height) return
  const margin = Number.parseFloat(getComputedStyle(header).scrollMarginTop) || 16
  if (bounds.top >= margin && bounds.bottom <= window.innerHeight) return
  if (bounds.top >= margin && bounds.top <= window.innerHeight - Math.min(bounds.height, 160)) return
  window.scrollTo({ top: Math.max(0, window.scrollY + bounds.top - margin), behavior: 'auto' })
}

function reviewedDetail(data: ArchiveRelationDetail | undefined, row: ArchiveSearchResult): ArchiveRelationDetail {
  const sameId = (id: unknown) => id === row.id || id === String(row.id)
  if (!data || !sameId(data.archive?.id)
    || (row.bah !== undefined && row.bah !== data.archive.bah)
    || (row.sjh !== undefined && row.sjh !== data.archive.sjh)) {
    throw new Error('Archive detail identity mismatch')
  }
  const master = data.archive.resolutionState === 'UNIQUE_MATCH' ? readEncounterIdentity(data.archive) : null
  const matches = (sample: Record<string, unknown>) => master && sameId(sample.archiveId)
    && sameReadEncounter(master, readEncounterIdentity(sample))
  for (const rows of [data.statistics, data.boxes, data.scanSamples, data.patients]) {
    if (!Array.isArray(rows) || rows.length > 50 || rows.some(sample =>
      !sample || typeof sample !== 'object' || Array.isArray(sample)
      || (sample.archiveId != null && !sameId(sample.archiveId))
      || (sample.identityState === 'MATCH' && !matches(sample)))) {
      throw new Error('Invalid archive sample')
    }
  }
  if (data.patients.some(patient => patient.archiveId != null)) { throw new Error('Invalid patient candidate') }
  const patients = data.patients.map(({ id, bah, sjh, relationMode }) => ({ id, bah, sjh, relationMode }))
  let patientRelation = data.patientRelation
  if (patientRelation?.patient) {
    const patient = patientRelation.patient
    const linked = patientRelation.state === 'LINKED' && patient.relationMode === 'ARCHIVE_ID'
      && patient.archiveId === String(row.id)
    if (!linked || patientRelation.identityState !== 'MATCH' || !matches(patient)) {
      patientRelation = { ...patientRelation, state: linked ? 'LINKED' : 'CONFLICT', identityState: 'REVIEW_REQUIRED', patient: null }
    }
  }
  // 兼容旧服务。未核实样本只保留编号和业务状态，避免从首行对比再次显示个人字段。
  const reviewedSamples = (rows: Record<string, unknown>[]) => rows.map((sample) => {
    if (sample.identityState === 'MATCH') { return sample }
    const { id, archiveId, bah, sjh, relationMode, identityState, pages, boxNo, expectedBoxNo, status, btype, uploadFlag, migrationStatus, hasOss } = sample
    return { id, archiveId, bah, sjh, relationMode, identityState, pages, boxNo, expectedBoxNo, status, btype, uploadFlag, migrationStatus, hasOss }
  })
  const comparisons = data.comparisons.filter(item => item.source !== 'mr_patient'
    && (item.source !== 'mr_statistics' || ['BAH', 'SJH'].includes(item.field) || data.statistics[0]?.identityState === 'MATCH'))
  return {
    ...data,
    patients,
    patientRelation,
    comparisons,
    statistics: reviewedSamples(data.statistics),
    boxes: reviewedSamples(data.boxes),
    scanSamples: reviewedSamples(data.scanSamples),
  }
}

async function openArchive(row: ArchiveSearchResult) {
  const session = sessionVersion
  if (!canReadQualitySamples.value) return
  if (selectedArchive.value?.id === row.id && selectedArchive.value.bah === row.bah
    && selectedArchive.value.sjh === row.sjh && (detailLoading.value || relationDetail.value)) {
    return
  }
  invalidateArchiveDetail()
  if (!validArchive(row)) {
    detailError.value = true
    return
  }
  const current = detailVersion
  const controller = new AbortController()
  detailController = controller
  selectedArchive.value = row
  detailLoading.value = true
  activeTab.value = 'archive'
  try {
    const response = await getArchiveRelationDetail(row.id, controller.signal)
    if (current !== detailVersion) return
    relationDetail.value = reviewedDetail(response.data, row)
  }
  catch (error) {
    if (session !== sessionVersion) return
    if (isSessionAccessDenied(error)) clearDeniedArchive()
    else if (current === detailVersion) detailError.value = true
  }
  finally {
    if (current === detailVersion) {
      detailLoading.value = false
      detailController = undefined
    }
  }
  if (current === detailVersion && archiveFocused.value) {
    await nextTick()
    if (current === detailVersion && archiveFocused.value) {
      archiveHeading.value?.focus({ preventScroll: true })
      revealArchiveDetail()
    }
  }
}

function motionEnabled() {
  return document.documentElement.dataset.motion !== 'off'
    && !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
}

function clearArchiveStageHeight() {
  if (stageHeightTimer !== undefined) {
    window.clearTimeout(stageHeightTimer)
    stageHeightTimer = undefined
  }
  settleStageHeight?.()
  settleStageHeight = undefined
  const stage = archiveSectionStage.value
  if (!stage) return
  stage.style.height = ''
  stage.style.overflow = ''
  stage.style.transition = ''
}

// 切换分区时锁定当前高度并过渡到新高度，避免内容高度骤变造成整页跳动。
async function switchArchiveTask(section: ArchiveTask) {
  if (archiveTask.value === section) return
  const stage = archiveSectionStage.value
  if (!stage || !props.archiveOnly || !motionEnabled() || !stage.offsetHeight) {
    archiveTask.value = section
    return
  }
  const start = stage.getBoundingClientRect().height
  if (stageHeightTimer !== undefined) {
    window.clearTimeout(stageHeightTimer)
    stageHeightTimer = undefined
  }
  settleStageHeight?.()
  settleStageHeight = undefined
  stage.style.transition = 'none'
  stage.style.height = `${start}px`
  stage.style.overflow = 'hidden'
  archiveTask.value = section
  await nextTick()
  stage.style.height = ''
  const end = stage.getBoundingClientRect().height
  stage.style.height = `${start}px`
  stage.getBoundingClientRect()
  stage.style.transition = ''
  stage.style.height = `${end}px`
  await new Promise<void>((resolve) => {
    settleStageHeight = resolve
    stageHeightTimer = window.setTimeout(() => {
      stageHeightTimer = undefined
      settleStageHeight = undefined
      const current = archiveSectionStage.value
      if (current) {
        current.style.height = ''
        current.style.overflow = ''
        current.style.transition = ''
      }
      resolve()
    }, 220)
  })
}

// 让分区内容顶部落在吸顶页签下方；切换时仅在内容被遮挡或移出视口时才滚动，避免每次点击都整页跳动。
function revealArchiveSection(force = false) {
  const stage = archiveSectionStage.value
  const bar = archiveSectionBar.value
  if (!stage || !bar || !props.archiveOnly) return
  const rect = stage.getBoundingClientRect()
  if (!rect.width && !rect.height) return
  const barRect = bar.getBoundingClientRect()
  const gap = Number.parseFloat(getComputedStyle(stage).rowGap) || 0
  const visibleTop = Math.max(0, barRect.bottom) + gap
  const hidden = rect.top < visibleTop - 1
  const offscreen = rect.top > window.innerHeight - 96
  if (!force && !hidden && !offscreen) return
  stage.scrollIntoView?.({ block: 'start', behavior: motionEnabled() ? 'smooth' : 'auto' })
}

async function focusArchiveSection(requested: ArchiveTask) {
  const section = props.archiveOnly && requested === 'comparison' ? 'records' : requested
  if (props.archiveOnly) {
    if (!archiveFocused.value || (section === 'repairs' && !canRepair.value)) return
    const current = detailVersion
    const changed = archiveTask.value !== section
    const switching = switchArchiveTask(section)
    await nextTick()
    if (current !== detailVersion || archiveTask.value !== section || !archiveFocused.value) return
    const target = detailRegion.value?.querySelector<HTMLElement>(`[data-archive-section="${section}"]`)
    if (!target) return
    target.focus({ preventScroll: true })
    // 等高度过渡完成后再定位，避免页面高度尚在变化时滚动目标被截断。
    await switching
    if (current !== detailVersion || archiveTask.value !== section || !archiveFocused.value) return
    revealArchiveSection(!changed)
    return
  }
  const target = detailRegion.value?.querySelector<HTMLElement>(`[data-archive-section="${section}"]`)
  if (!target) return
  target.focus({ preventScroll: true })
  target.scrollIntoView?.({ block: 'start', behavior: 'auto' })
  // 字体或异步内容可能在本帧后改变文档高度，补一次同目标定位，避免分区停在半截位置。
  requestAnimationFrame(() => {
    if (target.isConnected) target.scrollIntoView?.({ block: 'start', behavior: 'auto' })
  })
}

function retryArchive() {
  if (selectedArchive.value) void openArchive(selectedArchive.value)
}

async function runChecks() {
  if (props.archiveOnly || checking.value || !canRunChecks.value) return
  const current = sessionVersion
  checking.value = true
  try {
    await runDataQualityChecks()
    if (current !== sessionVersion) return
    ElMessage.success('数据质量检查已完成')
    await Promise.all([loadOverview(), loadQualityData()])
    if (current === sessionVersion) activeTab.value = 'quality'
  }
  catch {
    if (current === sessionVersion) ElMessage.error('检查或结果读取失败，请核对实际状态')
  }
  finally {
    if (current === sessionVersion) checking.value = false
  }
}

async function showRepairPreview(issue: DataQualityIssue) {
  const session = sessionVersion
  if (!canReadQualitySamples.value) return
  const current = ++previewVersion
  previewIssue.value = issue
  previewVisible.value = true
  previewLoading.value = true
  previewError.value = false
  repairPreview.value = null
  try {
    const response = await getDataQualityRepairPreview(issue.id)
    if (current !== previewVersion) return
    if (!response.data || response.data.issue.id !== issue.id) throw new Error('Preview identity mismatch')
    repairPreview.value = response.data
  }
  catch (error) {
    if (session !== sessionVersion) return
    if (isSessionAccessDenied(error)) clearQualityEvidence()
    else if (current === previewVersion) previewError.value = true
  }
  finally {
    if (current === previewVersion) previewLoading.value = false
  }
}

function retryPreview() {
  if (previewIssue.value) void showRepairPreview(previewIssue.value)
}

async function locateIssueArchive(issue: DataQualityIssue) {
  if (!canReadQualitySamples.value) return
  const sjh = String(issue.sjh ?? '').trim()
  const bah = String(issue.bah ?? '').trim()
  if (!sjh && !bah) {
    ElMessage.info('该异常没有可用于定位病案的 BAH/SJH')
    return
  }
  searchType.value = sjh ? 'SJH' : 'BAH'
  searchValue.value = sjh || bah
  activeTab.value = 'archive'
  await searchArchives()
}

async function locateCensusShelf(shelf: string) {
  if (!canRepair.value || !hasPermission('record:read') || !hasPermission('system:read')) return
  searchType.value = 'SJH'
  searchValue.value = shelf
  activeTab.value = 'archive'
  // Historical observations are not current verified identities. Require explicit selection.
  await searchArchives(false)
}

function handleIssueAction(action: string, issue: DataQualityIssue) {
  if (action === 'locate') {
    void locateIssueArchive(issue)
  }
  else if (action === 'preview') {
    void showRepairPreview(issue)
  }
}

onMounted(() => {
  if (!props.archiveOnly) void loadDashboard()
})
</script>

<template>
  <MrrPageShell compact class="relation-workbench">
    <MrrPageHeader
      class="mrr-workspace-header"
      title="病案工作台"
      :description="archiveOnly ? '按病案号、上架号或主档 ID 查找病案，核对影像与关联记录。' : '关联检查、影像完整性观察与修复预览集中查看。'"
    >
      <template v-if="canReadQualitySamples" #actions>
        <MrrWorkspaceSwitch workspace="relations" :current="archiveOnly ? '/archive-workbench' : '/data-relations'" />
      </template>
    </MrrPageHeader>

    <AppEmpty v-if="archiveOnly && !canReadQualitySamples" description="病案核对需要病案读取权限">
      <template #detail>
        <router-link class="el-button" to="/data-relations">
          查看关系总览
        </router-link>
      </template>
    </AppEmpty>

    <section v-if="!archiveOnly" class="mrr-metric-grid mrr-metric-grid--four mrr-metric-grid--dense mrr-metric-grid--mobile-compact" aria-label="数据关系健康总览">
      <MrrMetricCard
        icon="i-lucide:heart-pulse"
        label="关联键非空率（估算）"
        :value="formatPercent(overview?.healthScore)"
        note="未知项不计入，未核实孤立或冲突"
      />
      <MrrMetricCard
        icon="i-lucide:folders"
        label="病案主档（估算）"
        :value="formatNumber(overview?.archiveCount)"
        note="PostgreSQL统计快照，非实时COUNT"
      />
      <MrrMetricCard
        icon="i-lucide:circle-x"
        label="严重规则计数"
        tone="danger"
        :value="formatNumber(qualityRunCount(latestRun, 'critical'))"
        :note="qualityRunNote(latestRun, qualityFailed)"
      />
      <MrrMetricCard
        icon="i-lucide:triangle-alert"
        label="警告规则计数"
        tone="warning"
        :value="formatNumber(qualityRunCount(latestRun, 'warning'))"
        :note="qualityRunNote(latestRun, qualityFailed)"
      />
    </section>

    <p v-if="!archiveOnly && latestRun" class="quality-snapshot-time">
      规则检查 · {{ formatDateTime(latestRun.completedAt ?? latestRun.completed_at ?? latestRun.startedAt ?? latestRun.started_at) }}
      <span>覆盖率不含未知项，规则计数可能重复。</span>
    </p>
    <MrrSegmentedTabs v-if="!archiveOnly || canReadQualitySamples" v-model="activeTab" label="病案工作台视图" class="workbench-tabs" sticky :class="{ 'workbench-tabs--archive-only': archiveOnly }">
      <el-tab-pane v-if="!archiveOnly" label="关联覆盖" name="overview">
        <AppLoading v-if="overviewLoading && !overview" type="card" :cols="3" />
        <div v-else v-loading="overviewLoading" class="overview-stack">
          <section class="relation-grid" aria-label="各数据表关联覆盖率">
            <RelationCoverageCard v-for="relation in overview?.relations ?? []" :key="relation.tableName" :relation="relation" />
          </section>

          <MrrSectionCard class="section-card" title="关联检查结果" description="最近批次已保存的规则观察；未完成批次可能仅有部分结果。">
            <template #actions>
              <el-button :loading="overviewLoading" @click="loadDashboard">
                刷新
              </el-button>
              <el-button v-if="canRunChecks" type="primary" :loading="checking" @click="runChecks">
                执行检查
              </el-button>
            </template>
            <el-alert v-if="relationRunChanged" title="检查批次已变化，请刷新概览后再核对关联结果" type="warning" :closable="false" show-icon />
            <el-table v-else :data="overview?.relationChecks ?? []" stripe empty-text="尚无关联检查结果">
              <el-table-column v-bind="tableSequenceColumn()" />
              <el-table-column label="检查项" min-width="260">
                <template #default="{ row }">
                  <strong>{{ checkName(row as QualityCheck) }}</strong>
                  <div class="muted-code">
                    {{ checkCode(row as QualityCheck) }}
                  </div>
                  <div class="muted-code">
                    {{ qualityRuleScope(checkCode(row as QualityCheck)) }}
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="级别" width="128" class-name="mrr-table-status-column">
                <template #default="{ row }">
                  <MrrStatusTag :label="row.severity" :tone="row.severity === 'CRITICAL' ? 'danger' : 'warning'" />
                </template>
              </el-table-column>
              <el-table-column label="规则计数" width="130">
                <template #default="{ row }">
                  {{ formatNumber(checkIssueCount(row as QualityCheck)) }}
                </template>
              </el-table-column>
              <el-table-column label="检查时间" min-width="170">
                <template #default="{ row }">
                  {{ formatDateTime(row.checkedAt ?? row.checked_at) }}
                </template>
              </el-table-column>
            </el-table>
          </MrrSectionCard>

          <el-alert
            v-for="note in overview?.notes ?? []"
            :key="note"
            :title="note"
            type="info"
            :closable="false"
            show-icon
          />
        </div>
      </el-tab-pane>

      <!-- 治理页仅在定位异常后显示结果，保留原筛选且不把病案编号写进 URL。 -->
      <el-tab-pane v-if="canReadQualitySamples && (archiveOnly || activeTab === 'archive' || searchCompleted || searchLoading || searchError)" :label="archiveOnly ? '病案核对' : '定位结果'" name="archive">
        <div class="archive-stack archive-stack--workspace" :class="{ 'archive-standalone': archiveOnly }" :style="{ '--archive-rail-width': `${railWidth}px` }">
          <div id="archive-search-pane" ref="archiveSearchRegion" class="archive-search-rail" role="region" aria-label="病案检索及候选">
            <MrrSectionCard
              class="archive-search-card"
              :body-padding="archiveOnly ? 'normal' : 'compact'"
              :title="archiveOnly ? '开始病案核对' : '查找病案'"
              :description="archiveOnly ? '同一病案号可能对应多次住院，请核对上架号和主档 ID。' : undefined"
            >
              <template v-if="searchCompleted" #actions>
                <span class="candidate-count" role="status">病案主档候选 {{ searchResults.length }} 条<span v-if="searchResults.length >= 20">（最多 20 条）</span></span>
              </template>
              <MrrFilterBar embedded labelled :focus-ring="false" :layout="archiveOnly ? 'inline' : 'grid'" class="archive-search-filter">
                <div class="mrr-filter-field mrr-filter-field--code">
                  <label for="relation-search-type">查询类型</label>
                  <el-select id="relation-search-type" v-model="searchType" aria-label="查询类型">
                    <el-option label="病案主档 ID" value="ARCHIVE_ID" />
                    <el-option label="病案号 BAH" value="BAH" />
                    <el-option label="上架号 SJH" value="SJH" />
                  </el-select>
                </div>
                <div class="mrr-filter-field mrr-filter-field--keyword">
                  <label for="relation-search-value">查询值</label>
                  <el-input id="relation-search-value" ref="archiveSearchInput" v-model="searchValue" aria-label="病案查询值" clearable :placeholder="searchPrompt" @keyup.enter="searchArchives()">
                    <template #prefix>
                      <FaIcon name="i-lucide:search" aria-hidden="true" />
                    </template>
                  </el-input>
                </div>
                <template #actions>
                  <MrrFilterActionButton type="primary" action="search" feedback="request" :pending="searchLoading" :busy="searchLoading" @click="searchArchives()">
                    查询
                  </MrrFilterActionButton>
                </template>
              </MrrFilterBar>
              <div v-if="archiveOnly && !searchLoading && !searchCompleted && !searchError" class="archive-search-guide">
                <MrrIllustration variant="archive" class="archive-search-art" />
                <strong>输入编号查找病案</strong>
                <p>同一病案号可能有多次住院。请根据上架号和主档 ID 选择本次记录。</p>
                <div v-if="mockExamples.length" class="archive-examples" role="group" aria-label="合成演示病案">
                  <span>合成示例</span>
                  <el-button v-for="example in mockExamples" :key="example.bah" text @click="tryExample(example.bah)">
                    {{ example.title }} · {{ example.bah }}
                  </el-button>
                </div>
              </div>
              <section v-if="searchLoading || searchCompleted || searchError" class="candidate-results" aria-label="病案主档候选">
                <AppLoading v-if="searchLoading" />
                <AppError v-else-if="searchError" message="病案查询失败，请重试" @retry="searchArchives()" />
                <AppEmpty v-else-if="!searchResults.length" size="compact" :description="searchCompleted ? '当前条件未找到病案主档' : '等待检索'">
                  <template v-if="archiveOnly" #detail>
                    <el-button @click="focusSearch">
                      返回检索
                    </el-button>
                  </template>
                </AppEmpty>
                <div v-else class="archive-candidates">
                  <div v-if="archiveOnly" class="candidate-columns" aria-hidden="true">
                    <span>病案号</span>
                    <span>上架号</span>
                    <span>主档 ID</span>
                    <span>历史登记</span>
                    <span>扫描张数</span>
                    <span>匹配方式</span>
                  </div>
                  <button
                    v-for="candidate in searchResults" :key="candidate.id"
                    type="button" class="archive-candidate" :data-candidate-id="candidate.id"
                    :aria-pressed="selectedArchive?.id === candidate.id"
                    :aria-label="`查看病案主档 ${candidate.id} 的关系`"
                    :aria-describedby="archiveOnly ? `archive-shelf-${candidate.id} archive-match-${candidate.id}` : undefined"
                    @click="openArchive(candidate)"
                  >
                    <template v-if="archiveOnly">
                      <strong><span class="candidate-label">病案号 </span><span>{{ candidate.bah || '未记录病案号' }}</span></strong>
                      <strong :id="`archive-shelf-${candidate.id}`" class="candidate-shelf"><span class="candidate-label">上架号 </span><span>{{ candidate.sjh || '—' }}</span></strong>
                      <span class="candidate-id"><span class="candidate-label">主档 </span>#{{ candidate.id }}</span>
                      <span class="candidate-patient">{{ candidate.patientName || '未记录姓名' }} · {{ candidate.department || '—' }}</span>
                      <span class="candidate-pages">{{ candidate.scanCount ?? '未知' }}<span class="candidate-label"> 张扫描</span></span>
                    </template>
                    <template v-else>
                      <span class="candidate-heading">
                        <strong>{{ candidate.bah || '未记录病案号' }}</strong>
                        <small>#{{ candidate.id }}</small>
                      </span>
                      <span>历史登记：{{ candidate.patientName || '未记录姓名' }} · {{ candidate.department || '—' }}</span>
                      <small>上架号 {{ candidate.sjh || '—' }} · {{ candidate.scanCount ?? '未知' }} 张扫描</small>
                    </template>
                    <el-tag :id="archiveOnly ? `archive-match-${candidate.id}` : undefined" class="candidate-match" size="small" effect="plain" :type="candidate.matchType === 'EXACT' ? 'success' : 'warning'">
                      {{ matchLabel(candidate.matchType) }}
                    </el-tag>
                    <FaIcon v-if="archiveOnly" name="i-lucide:chevron-right" aria-hidden="true" />
                  </button>
                </div>
              </section>
            </MrrSectionCard>
          </div>

          <MrrResizeHandle v-if="!archiveOnly" ref="railDivider" v-model="railWidth" class="archive-rail-divider" :min="220" :max="360" :default-width="260" label="调整检索栏宽度" controls="archive-search-pane" />

          <div v-if="!archiveOnly || selectedArchive" ref="detailRegion" v-loading="detailLoading" class="archive-detail-stack" :aria-busy="detailLoading">
            <p v-if="detailLoading && selectedArchive" class="archive-detail-status" role="status">
              正在加载病案主档 #{{ selectedArchive.id }} 的关系…
            </p>
            <AppError v-else-if="detailError" message="病案关系加载失败，请重试" @retry="retryArchive" />
            <template v-else-if="relationDetail">
              <MrrSectionCard class="section-card archive-header-card" :body-padding="archiveOnly ? 'none' : 'normal'">
                <div class="archive-header">
                  <div class="archive-header__identity">
                    <div class="archive-header__title">
                      <h2 ref="archiveHeading" class="mrr-focus-surface" :tabindex="archiveFocused ? -1 : undefined">
                        {{ relationDetail.archive.patientName || '未记录登记姓名' }}
                      </h2>
                      <span class="archive-header__id">病案主档 #{{ relationDetail.archive.id }}</span>
                      <el-tag v-if="!archiveOnly" type="info" effect="plain">
                        旧主档兼容属性
                      </el-tag>
                      <MrrStatusTag
                        v-if="archiveOnly && selectedArchive?.matchType && selectedArchive.matchType !== 'EXACT'"
                        :label="matchLabel(selectedArchive.matchType)"
                        tone="warning"
                      />
                    </div>
                    <p>
                      <span v-if="relationDetail.observedAt">观察时间 {{ formatDateTime(relationDetail.observedAt) }}</span>
                      <span>病案号（BAH）：{{ relationDetail.archive.bah || '—' }}</span>
                      <span>上架号（SJH）：{{ relationDetail.archive.sjh || '—' }}</span>
                      <span v-if="!archiveOnly">登记科室：{{ relationDetail.archive.department || '—' }}</span>
                    </p>
                  </div>
                  <div class="archive-header__actions">
                    <el-button v-if="archiveOnly" text @click="changeArchive">
                      <FaIcon name="i-lucide:arrow-left-right" aria-hidden="true" />更换病案
                    </el-button>
                    <router-link v-if="archiveShelf" class="el-button" :to="{ path: '/archive', query: { sjh: archiveShelf } }">
                      浏览影像
                    </router-link>
                  </div>
                </div>
                <div v-if="!archiveOnly" class="archive-task-bar">
                  <nav class="archive-section-nav" aria-label="病案详情分区">
                    <el-button
                      v-for="task in archiveTasks" :key="task.key"
                      :aria-pressed="archiveOnly ? archiveTask === task.key : undefined"
                      :type="archiveTask === task.key ? 'primary' : undefined"
                      :text="archiveOnly"
                      @click="focusArchiveSection(task.key)"
                    >
                      {{ task.label }}
                    </el-button>
                  </nav>
                </div>
              </MrrSectionCard>

              <section
                v-if="archiveOnly && (relationDetail.warnings?.length || (!showArchiveRecords && archiveReviewNotes.length))"
                class="archive-review-notices" aria-label="病案核对提醒"
              >
                <FaIcon name="i-lucide:triangle-alert" aria-hidden="true" />
                <template v-if="!showArchiveRecords && archiveReviewNotes.length">
                  <span>{{ archiveReviewNotes.join(' · ') }}</span>
                  <el-button link type="primary" @click="focusArchiveSection('records')">
                    核对资料
                  </el-button>
                </template>
                <span v-for="(warning, index) in relationDetail.warnings" :key="index" role="alert">{{ warning }}</span>
              </section>

              <div v-if="archiveOnly" ref="archiveSectionBar" class="archive-section-bar">
                <nav class="archive-section-nav" aria-label="病案详情分区">
                  <el-button
                    v-for="task in archiveTasks" :key="task.key"
                    :aria-pressed="archiveTask === task.key"
                    :text="true"
                    @click="focusArchiveSection(task.key)"
                  >
                    {{ task.label }}
                  </el-button>
                </nav>
              </div>

              <div ref="archiveSectionStage" class="archive-section-stage">
                <section
                  v-if="archiveOnly" v-show="showArchiveRecords"
                  data-archive-section="records" tabindex="-1" class="archive-record-identity mrr-focus-surface" aria-label="病案资料分区"
                >
                  <span>登记科室：{{ relationDetail.archive.department || '—' }}</span>
                  <span>旧主档兼容属性</span>
                  <MrrStatusTag v-if="selectedArchive?.matchType === 'EXACT'" :label="matchLabel(selectedArchive.matchType)" tone="success" />
                </section>

                <!-- 五个计数只是关系概况，用卡内摘要块；原来是五张带外框的 el-card，与下方真正的分区卡同一层级。 -->
                <section v-show="showArchiveRecords" class="relation-count-grid mrr-stat-strip" aria-label="记录观测概况">
                  <div class="mrr-stat-tile">
                    <span class="mrr-stat-tile__label">统计记录样本</span>
                    <strong class="mrr-stat-tile__value">{{ relationDetail.statistics.length }}</strong>
                  </div>
                  <div class="mrr-stat-tile">
                    <span class="mrr-stat-tile__label">患者外键关联</span>
                    <strong class="mrr-stat-tile__value">{{ patientLinkLabel }}</strong>
                  </div>
                  <div class="mrr-stat-tile">
                    <span class="mrr-stat-tile__label">装箱记录样本</span>
                    <strong class="mrr-stat-tile__value">{{ relationDetail.boxes.length }}</strong>
                  </div>
                  <div class="mrr-stat-tile">
                    <span class="mrr-stat-tile__label">有效关联扫描行</span>
                    <strong class="mrr-stat-tile__value">{{ formatScanCount(relationDetail.scanSummary?.activeCount) }}</strong>
                  </div>
                  <div class="mrr-stat-tile">
                    <span class="mrr-stat-tile__label">未关联候选扫描行</span>
                    <strong class="mrr-stat-tile__value">{{ formatScanCount(relationDetail.scanSummary?.unlinkedCandidateCount) }}</strong>
                  </div>
                </section>

                <section v-show="showArchiveRecords" class="page-review" aria-label="页码复核">
                  <strong>页码复核</strong>
                  <template v-if="pageReview">
                    <MrrStatusTag :tone="pageReview.missing ? 'warning' : 'info'" :label="`空页码 ${formatNumber(pageReview.missing)} 行`" />
                    <MrrStatusTag :tone="pageReview.excess ? 'warning' : 'info'" :label="`同页多出 ${formatNumber(pageReview.excess)} 行`" />
                    <span>同一非空页码从第二行起计数，不能据此删除影像。</span>
                  </template>
                  <span v-else>暂无分项数据，请核对原始扫描记录。</span>
                  <el-button v-if="canReadQualitySamples" link type="primary" @click="focusArchiveSection('images')">
                    逐张核对
                  </el-button>
                </section>

                <template v-if="!archiveOnly">
                  <el-alert
                    v-for="warning in relationDetail.warnings"
                    :key="warning"
                    :title="warning"
                    type="warning"
                    :closable="false"
                    show-icon
                  />
                </template>

                <section v-if="selectedArchive && hasPermission('system:read') && hasPermission('record:read')" v-show="!archiveOnly || archiveTask === 'images'" class="mrr-focus-surface" data-archive-section="images" tabindex="-1" aria-label="影像核对分区">
                  <ArchiveScanInspector :key="`scan-${selectedArchive.id}`" :archive-id="selectedArchive.id" :compact="archiveOnly" @denied="clearDeniedArchive" />
                </section>
                <section v-if="selectedArchive && hasPermission('system:read') && hasPermission('record:read')" v-show="!archiveOnly || archiveTask === 'manifest'" class="mrr-focus-surface" data-archive-section="manifest" tabindex="-1" aria-label="文件完整性分区">
                  <ArchiveManifestCard :key="selectedArchive.id" :archive-id="selectedArchive.id" />
                </section>
                <section v-if="selectedArchive && canRepair" v-show="!archiveOnly || archiveTask === 'repairs'" class="mrr-focus-surface" data-archive-section="repairs" tabindex="-1" aria-label="修复工单分区">
                  <RepairOrderPanel :key="`repair-${selectedArchive.id}`" :archive-id="selectedArchive.id" />
                </section>

                <MrrSectionCard v-show="showArchiveRecords" :data-archive-section="archiveOnly ? undefined : 'comparison'" :tabindex="archiveOnly ? undefined : -1" class="section-card mrr-focus-surface" title="跨表字段对比" description="仅比较各来源首条返回记录，不代表全量一致或权威来源；登记页数与有效扫描行数仅供参考。">
                  <el-table :data="visibleComparisons" stripe>
                    <el-table-column v-bind="tableSequenceColumn()" />
                    <el-table-column prop="field" label="字段" width="120" />
                    <el-table-column prop="canonicalValue" label="主档观察值" min-width="150" />
                    <el-table-column prop="source" label="来源表" min-width="180" />
                    <el-table-column prop="sourceValue" label="来源值" min-width="150" />
                    <el-table-column label="判断" width="140" class-name="mrr-table-status-column">
                      <template #default="{ row }">
                        <MrrStatusTag v-if="row.comparisonScope === 'CROSS_METRIC_REFERENCE' || row.source === 'mr_scan.activeCount'" label="跨指标参考" tone="neutral" />
                        <MrrStatusTag v-else :label="comparisonLabel(row.status) || row.status" :tone="comparisonTagType(row.status)" />
                      </template>
                    </el-table-column>
                  </el-table>
                </MrrSectionCard>

                <section v-show="showArchiveRecords" :data-archive-section="archiveOnly ? undefined : 'records'" :tabindex="archiveOnly ? undefined : -1" class="mrr-focus-surface" aria-label="关联记录分区">
                  <MrrSegmentedTabs v-model="detailRecordTab" label="关联记录视图" class="detail-tabs">
                    <el-tab-pane name="statistics" :label="`统计记录 (${relationDetail.statistics.length})`">
                      <el-table :data="relationDetail.statistics" max-height="420">
                        <el-table-column label="编号核对" width="120">
                          <template #default="{ row }">
                            {{ identityLabel(row.identityState) }}
                          </template>
                        </el-table-column>
                        <el-table-column v-bind="tableSequenceColumn()" />
                        <el-table-column prop="id" label="ID" width="90" />
                        <el-table-column prop="relationMode" label="关联方式" width="130" />
                        <el-table-column prop="bah" label="BAH" width="120" />
                        <el-table-column prop="sjh" label="SJH" width="120" />
                        <el-table-column prop="patientName" label="登记姓名" width="120" />
                        <el-table-column prop="department" label="登记科室" min-width="140" />
                        <el-table-column prop="pages" label="登记页数" width="90" />
                      </el-table>
                    </el-tab-pane>
                    <el-tab-pane name="patients" label="患者住院记录">
                      <MrrSectionCard title="患者外键关联" :description="linkedPatient ? '按 archive_id 精确读取；外键存在不等于权威材料或访问授权已核实。' : '不会使用同病案号样本补齐正式关联。'">
                        <p v-if="!linkedPatient" class="mrr-muted-text" role="status">
                          {{ patientLinkLabel === '身份待核实' ? '外键已关联，编号未能唯一确认，需复核' : patientLinkLabel === '未关联' ? '尚无患者外键关联' : patientLinkLabel === '关联冲突' ? '患者外键关联存在冲突，未选择任何患者记录' : '当前服务未提供可确认的外键关联状态' }}
                        </p>
                        <el-table v-else :data="[linkedPatient]" stripe>
                          <el-table-column prop="id" label="来源 ID" width="100" />
                          <el-table-column prop="bah" label="BAH" min-width="120" />
                          <el-table-column prop="sjh" label="SJH" min-width="120" />
                          <el-table-column prop="name" label="姓名" min-width="110" />
                          <el-table-column prop="ruyuan" label="入院日期" min-width="120" />
                          <el-table-column prop="department" label="科室" min-width="140" />
                        </el-table>
                      </MrrSectionCard>
                      <MrrSectionCard :title="`同病案号患者样本 (${relationDetail.patients.length})`" description="仅按 BAH 读取有限样本，不能确认本次住院，也不表示正式外键关联。">
                        <p v-if="relationDetail.patientRelation?.candidateTruncated" class="mrr-muted-text">
                          样本达到50条上限，不代表全部候选。
                        </p>
                        <el-table :data="relationDetail.patients" max-height="420">
                          <el-table-column v-bind="tableSequenceColumn()" />
                          <el-table-column prop="id" label="ID" width="90" />
                          <el-table-column label="匹配范围" width="130">
                            <template #default>
                              同BAH样本
                            </template>
                          </el-table-column>
                          <el-table-column prop="bah" label="BAH" width="120" />
                          <el-table-column prop="sjh" label="SJH" min-width="120" />
                        </el-table>
                      </MrrSectionCard>
                    </el-tab-pane>
                    <el-tab-pane name="boxes" :label="`装箱记录 (${relationDetail.boxes.length})`">
                      <el-table :data="relationDetail.boxes" max-height="420">
                        <el-table-column label="编号核对" width="120">
                          <template #default="{ row }">
                            {{ identityLabel(row.identityState) }}
                          </template>
                        </el-table-column>
                        <el-table-column prop="bah" label="BAH" width="120" />
                        <el-table-column prop="sjh" label="SJH" width="120" />
                        <el-table-column v-bind="tableSequenceColumn()" />
                        <el-table-column prop="id" label="ID" width="90" />
                        <el-table-column prop="relationMode" label="关联方式" width="130" />
                        <el-table-column prop="boxNo" label="实际箱号" min-width="130" />
                        <el-table-column prop="expectedBoxNo" label="预期箱号" min-width="130" />
                        <el-table-column prop="status" label="状态" width="110" />
                        <el-table-column prop="remark" label="备注" min-width="180" show-overflow-tooltip />
                      </el-table>
                    </el-tab-pane>
                    <el-tab-pane name="scan" :label="`扫描样本 (${relationDetail.scanSamples.length})`">
                      <el-table :data="relationDetail.scanSamples" max-height="420">
                        <el-table-column label="编号核对" width="120">
                          <template #default="{ row }">
                            {{ identityLabel(row.identityState) }}
                          </template>
                        </el-table-column>
                        <el-table-column prop="bah" label="BAH" width="120" />
                        <el-table-column prop="sjh" label="SJH" width="120" />
                        <el-table-column label="扫描状态" width="100">
                          <template #default="{ row }">
                            {{ row.uploadFlag == null ? '未知' : row.uploadFlag === 0 ? '已删除' : '在用' }}
                          </template>
                        </el-table-column>
                        <el-table-column v-bind="tableSequenceColumn()" />
                        <el-table-column prop="id" label="ID" width="100" />
                        <el-table-column prop="pages" label="页码" width="90" />
                        <el-table-column prop="filename" label="文件名" min-width="180" show-overflow-tooltip />
                        <el-table-column prop="btype" label="类型" width="90" />
                        <el-table-column prop="migrationStatus" label="迁移状态" width="130" />
                        <el-table-column prop="hasOss" label="OSS 地址" width="100" />
                      </el-table>
                    </el-tab-pane>
                  </MrrSegmentedTabs>
                </section>
              </div>
            </template>
            <MrrSectionCard v-else-if="!searchLoading" class="archive-start-card" title="病案详情">
              <div class="archive-start-content" role="status">
                <MrrIllustration v-if="!searchError" :variant="searchCompleted && !searchResults.length ? 'search' : 'archive'" />
                <span v-else class="archive-start-icon" aria-hidden="true"><FaIcon name="i-lucide:circle-alert" /></span>
                <h3>{{ searchError ? '病案查询未完成' : searchCompleted && !searchResults.length ? '未找到匹配病案' : searchResults.length ? '请选择病案主档' : '开始病案核对' }}</h3>
                <p>{{ searchError ? '请在检索区重试查询。' : searchCompleted && !searchResults.length ? '检查查询类型与原始编号，或换用其他编号重新查询。' : searchResults.length ? '从检索结果选择对应主档，核对其关联记录。' : '使用病案号、上架号或主档 ID 进行检索。选中病案后即可查看当前权限允许的内容。' }}</p>
              </div>
              <div v-if="mockExamples.length && !searchCompleted && !searchError" class="archive-examples" role="group" aria-label="合成演示病案">
                <span>合成示例</span>
                <el-button v-for="example in mockExamples" :key="example.bah" plain @click="tryExample(example.bah)">
                  {{ example.title }} · {{ example.bah }}
                </el-button>
              </div>
              <div v-if="!searchResults.length" class="archive-start-actions">
                <el-button @click="focusSearch">
                  返回检索
                </el-button>
              </div>
            </MrrSectionCard>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane v-if="!archiveOnly && canRepair" label="主数据对账" name="reconciliation" lazy>
        <ArchiveReconciliationWorkbench :active="activeTab === 'reconciliation'" />
      </el-tab-pane>
      <el-tab-pane v-if="!archiveOnly && canRepair" label="历史普查" name="census" lazy>
        <CensusWorkbench :active="activeTab === 'census'" @locate="locateCensusShelf" />
      </el-tab-pane>
      <el-tab-pane v-if="!archiveOnly && canRepair" label="修复工单" name="repairs">
        <div v-if="activeTab === 'repairs'" class="quality-stack">
          <RepairOrderPanel />
          <QualityCaseReview />
        </div>
      </el-tab-pane>
      <el-tab-pane v-if="!archiveOnly" label="检查与异常" name="quality">
        <div class="quality-stack">
          <AppError v-if="qualityFailed && !qualityLoaded" message="异常样本读取失败，不能判断当前是否存在异常" @retry="retryQualityData" />
          <el-alert v-else-if="qualityFailed" title="异常样本刷新失败，以下为上次成功读取的结果" type="warning" :closable="false" />
          <MrrSectionCard class="section-card" title="检查规则结果" description="各规则计量单位不同，计数不可视为去重病案数。近50万 ID 为主键窗口，非固定记录数。">
            <template #actions>
              <MrrStatusTag v-if="qualitySummary?.running" label="检查运行中" tone="warning" />
              <MrrStatusTag v-else-if="qualitySummary?.latestRun && qualitySummary.latestRun.status !== 'SUCCESS'" label="批次未成功完成" tone="warning" />
            </template>
            <el-table :data="checks" stripe :empty-text="qualitySummary ? '尚未执行数据质量检查' : '规则结果尚未取得'">
              <el-table-column v-bind="tableSequenceColumn()" />
              <el-table-column label="规则" min-width="280">
                <template #default="{ row }">
                  <strong>{{ checkName(row as QualityCheck) }}</strong>
                  <div class="muted-code">
                    {{ checkCode(row as QualityCheck) }}
                  </div>
                  <div class="muted-code">
                    {{ qualityRuleScope(checkCode(row as QualityCheck)) }}
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="严重程度" width="128" class-name="mrr-table-status-column">
                <template #default="{ row }">
                  <MrrStatusTag :label="row.severity" :tone="row.severity === 'CRITICAL' ? 'danger' : 'warning'" />
                </template>
              </el-table-column>
              <el-table-column label="规则计数" width="120">
                <template #default="{ row }">
                  {{ formatNumber(checkIssueCount(row as QualityCheck)) }}
                </template>
              </el-table-column>
              <el-table-column label="保存样本数" width="110">
                <template #default="{ row }">
                  {{ formatNumber(row.sampledCount ?? row.sampled_count) }}
                </template>
              </el-table-column>
              <el-table-column label="已加载样本" width="130">
                <template #default="{ row }">
                  <el-button v-if="qualityLoaded" link type="primary" :aria-label="`查看规则 ${checkName(row as QualityCheck)} 的样本`" @click="inspectRule(row as QualityCheck)">
                    {{ sampleCountForRule(checkCode(row as QualityCheck)) }} · 查看
                  </el-button>
                  <span v-else>—</span>
                </template>
              </el-table-column>
              <el-table-column label="检查时间" min-width="180">
                <template #default="{ row }">
                  {{ formatDateTime(row.checkedAt ?? row.checked_at) }}
                </template>
              </el-table-column>
            </el-table>
          </MrrSectionCard>

          <el-alert v-if="!canReadQualitySamples" title="查看异常样本需要病案读取权限" type="info" :closable="false" />
          <section v-else ref="sampleRegion" class="quality-samples-region mrr-focus-surface" tabindex="-1" aria-label="异常样本检查区">
            <MrrSectionCard v-loading="qualityLoading" class="section-card" title="异常样本" description="历史批次保存的有界样本（最多加载300个），不代表全量或当前异常；无样本不等于无异常。">
              <template #actions>
                <el-button :loading="qualityLoading" @click="retryQualityData">
                  刷新样本
                </el-button>
              </template>
              <MrrFilterBar embedded :focus-ring="false">
                <div class="mrr-filter-field">
                  <el-select v-model="issueSeverity" aria-label="异常级别筛选">
                    <el-option label="全部级别" value="ALL" />
                    <el-option label="严重" value="CRITICAL" />
                    <el-option label="警告" value="WARNING" />
                  </el-select>
                </div>
                <div class="mrr-filter-field mrr-filter-field--code">
                  <el-select v-model="issueRule" aria-label="异常规则筛选" class="issue-rule-select" clearable placeholder="全部规则">
                    <el-option v-for="rule in issueRules" :key="rule.code" :label="rule.name || rule.code" :value="rule.code" />
                  </el-select>
                </div>
                <div class="mrr-filter-field mrr-filter-field--keyword">
                  <el-input v-model="issueKeyword" aria-label="异常关键字筛选" clearable placeholder="筛选规则、表、BAH 或 SJH" />
                </div>
                <template #actions>
                  <MrrFilterActionButton action="reset" feedback="request" :disabled="!issueFiltersActive" aria-label="重置异常样本筛选" @click="resetIssueFilters" />
                </template>
              </MrrFilterBar>
              <div class="issue-sample-count" role="status">
                {{ qualityLoaded ? `匹配 ${filteredIssues.length} / 已加载 ${issues.length} 个样本` : '尚未取得样本' }}
              </div>
              <el-table :data="filteredIssues" stripe :empty-text="!qualityLoaded ? '样本尚未取得' : issues.length && issueFiltersActive ? '没有符合筛选条件的样本' : '当前批次未取得异常样本'">
                <el-table-column v-bind="tableSequenceColumn()" />
                <el-table-column label="级别" width="95" class-name="mrr-table-status-column">
                  <template #default="{ row }">
                    <MrrStatusTag :label="row.severity === 'CRITICAL' ? '严重' : '警告'" :tone="row.severity === 'CRITICAL' ? 'danger' : 'warning'" />
                  </template>
                </el-table-column>
                <el-table-column label="规则" min-width="250">
                  <template #default="{ row }">
                    <strong>{{ issueName(row as DataQualityIssue) }}</strong>
                    <div class="muted-code">
                      {{ issueCode(row as DataQualityIssue) }}
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="记录" min-width="180">
                  <template #default="{ row }">
                    {{ issueEntityType(row as DataQualityIssue) }} #{{ issueEntityId(row as DataQualityIssue) }}
                  </template>
                </el-table-column>
                <el-table-column prop="bah" label="BAH" width="120" />
                <el-table-column prop="sjh" label="SJH" width="120" />
                <el-table-column prop="detail" label="说明" min-width="300" show-overflow-tooltip />
                <el-table-column
                  label="操作"
                  :width="issueActionColumnWidth"
                  fixed="right"
                  align="center"
                >
                  <template #default="{ row }">
                    <MrrTableActions
                      :actions="issueActions"
                      :max-inline="issueMaxInlineActions"
                      @select="handleIssueAction($event, row as DataQualityIssue)"
                    />
                  </template>
                </el-table-column>
              </el-table>
            </MrrSectionCard>
          </section>
        </div>
      </el-tab-pane>
    </MrrSegmentedTabs>

    <MrrDrawer v-model="previewVisible" :footer="false" :destroy-on-close="false" title="只读修复预览" size="min(520px, 100%)">
      <div v-loading="previewLoading" class="preview-content">
        <AppError v-if="previewError" message="修复预览读取失败" @retry="retryPreview" />
        <template v-else-if="repairPreview">
          <el-alert
            title="预览不会修改数据库；提交工单后须独立审批和显式执行"
            type="info"
            :closable="false"
            show-icon
          />
          <el-descriptions :column="1" border>
            <el-descriptions-item label="建议操作">
              {{ repairPreview.suggestedAction }}
            </el-descriptions-item>
            <el-descriptions-item label="是否唯一确定">
              {{ repairPreview.deterministic ? '是' : '否' }}
            </el-descriptions-item>
            <el-descriptions-item label="能否直接执行">
              {{ repairPreview.canApply ? '是' : '否' }}
            </el-descriptions-item>
            <el-descriptions-item label="原因">
              {{ repairPreview.reason }}
            </el-descriptions-item>
          </el-descriptions>

          <h4>当前记录</h4>
          <el-descriptions :column="1" border>
            <el-descriptions-item v-for="field in (issueEntityType(repairPreview.issue) === 'mr_archive_box_record' ? ['entityId', 'archiveId', 'bah', 'sjh', 'boxNo', 'status'] : ['entityId', 'archiveId', 'bah', 'sjh', 'pages', 'uploadFlag'])" :key="field" :label="field">
              {{ repairPreview.currentEntity[field] ?? '—' }}
            </el-descriptions-item>
          </el-descriptions>

          <h4>候选病案主档</h4>
          <p class="mrr-muted-text">
            编号候选仅供诊断，旧主档登记属性不代表已确认来源，不作为写入授权。
          </p>
          <p v-if="repairPreview.candidateTruncated" role="alert">
            候选主档已截断，仅展示前 5 条。
          </p>
          <el-table :data="repairPreview.candidateArchives" empty-text="没有候选病案主档">
            <el-table-column v-bind="tableSequenceColumn()" />
            <el-table-column prop="id" label="archive_id" width="110" />
            <el-table-column prop="bah" label="BAH" />
            <el-table-column prop="sjh" label="SJH" />
            <el-table-column prop="matchType" label="匹配方式" width="120" />
          </el-table>
          <QualityCaseReview v-if="canRepair && repairPreview.issue.id && ((issueCode(repairPreview.issue) === 'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED' && issueEntityType(repairPreview.issue) === 'mr_scan') || (issueCode(repairPreview.issue) === 'BOX_ARCHIVE_LINK_MISSING' && issueEntityType(repairPreview.issue) === 'mr_archive_box_record'))" :key="`case-${repairPreview.issue.id}`" :issue-id="repairPreview.issue.id" />
          <RepairOrderPanel v-if="canRepair && repairPreview.issue.id" :key="repairPreview.issue.id" :issue-id="repairPreview.issue.id" :deterministic="repairPreview.deterministic && ((issueCode(repairPreview.issue) === 'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED' && issueEntityType(repairPreview.issue) === 'mr_scan') || (issueCode(repairPreview.issue) === 'BOX_ARCHIVE_LINK_MISSING' && issueEntityType(repairPreview.issue) === 'mr_archive_box_record'))" />
        </template>
      </div>
    </MrrDrawer>
  </MrrPageShell>
</template>

<style scoped>
@media (max-width: 600px) {
  .relation-workbench .mrr-metric-grid--mobile-compact :deep(.mrr-metric-card:first-child .mrr-metric-card__label) {
    max-width: 5em;
  }
}

.quality-snapshot-time {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.relation-workbench {
  display: grid;
  min-width: 0;
}

.archive-header {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.archive-header__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.archive-header__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

h3,
h4,
p {
  margin-top: 0;
}

.relation-grid,
.relation-count-grid {
  display: grid;
  gap: var(--mrr-space-4);
}

.page-review {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  padding: var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.page-review > span:last-of-type {
  flex: 1 1 18rem;
  color: var(--mrr-muted-foreground);
}

.workbench-tabs--archive-only > :deep(.el-tabs__header) {
  display: none;
}

.workbench-tabs > :deep(.el-tabs__content) {
  padding-top: var(--mrr-space-4);
  overflow: visible;
}

.workbench-tabs--archive-only > :deep(.el-tabs__content) {
  padding-top: 0;
}

.overview-stack,
.archive-stack,
.archive-detail-stack,
.archive-section-stage,
.quality-stack,
.preview-content {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
  min-width: 0;
}

/* 关系总览保留可调整的检索栏；独立工作台每次只显示查找或核对。 */
.archive-stack--workspace:not(.archive-standalone) {
  grid-template-columns: minmax(220px, min(var(--archive-rail-width, 260px), 34%)) 12px minmax(0, 1fr);
  gap: 0;
  align-items: start;
}

.archive-start-content {
  display: grid;
  gap: var(--mrr-space-3);
  justify-items: center;
  min-width: 0;
  padding: var(--mrr-space-5) var(--mrr-space-3);
  text-align: center;
}

.archive-start-icon {
  display: grid;
  place-items: center;
  width: 48px;
  height: 48px;
  font-size: 24px;
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-tone-primary-soft);
  border: 1px solid var(--mrr-tone-primary-border);
  border-radius: var(--mrr-radius-lg);
}

.archive-start-content h3,
.archive-start-content p {
  margin: 0;
}

.archive-start-content h3 {
  font-size: var(--mrr-font-size-md);
  color: var(--mrr-card-foreground);
}

.archive-start-content p {
  max-width: 420px;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.65;
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.archive-examples {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: center;
  padding: var(--mrr-space-3);
  color: var(--mrr-muted-foreground);
}

.archive-examples :deep(.el-button) {
  margin: 0;
}

.archive-start-actions {
  display: flex;
  justify-content: center;
  padding-bottom: var(--mrr-space-3);
}

.archive-search-rail {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

/* The surrounding section card owns the surface and inset. */
.archive-search-filter {
  --mrr-embedded-filter-bottom-space: 0px;
  --mrr-embedded-filter-divider-width: 0px;
}

.archive-search-rail .archive-search-filter :deep(.mrr-filter-bar__actions) {
  width: 100%;
}

.archive-search-rail .archive-search-filter :deep(.mrr-filter-bar__actions > .el-button) {
  width: 100%;
}

.archive-candidates {
  display: grid;
  gap: var(--mrr-space-2);
  align-content: start;
  max-height: 540px;
  overflow: auto;
}

.archive-candidate {
  display: grid;
  gap: var(--mrr-space-1);
  justify-items: start;
  min-width: 0;
  padding: var(--mrr-space-2);
  color: var(--el-text-color-regular);
  text-align: left;
  overflow-wrap: anywhere;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.archive-candidate[aria-pressed="false"]:hover {
  background: var(--mrr-control-bg-hover);
  border-color: var(--mrr-border-strong);
}

.archive-candidate[aria-pressed="true"] {
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-primary);
}

.archive-candidate:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.candidate-heading {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: baseline;
  justify-content: space-between;
  width: 100%;
}

.archive-candidate small {
  color: var(--mrr-muted-foreground);
}

.archive-section-nav {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  padding-top: var(--mrr-space-3);
  margin-top: var(--mrr-space-3);
  border-top: 1px solid var(--mrr-border);
}

.archive-section-nav :deep(.el-button + .el-button) {
  margin-left: 0;
}

[data-archive-section] {
  min-width: 0;
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-space-3));
}

@media (max-width: 1050px) {
  .archive-rail-divider {
    display: none;
  }

  .archive-stack--workspace:not(.archive-standalone) {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--mrr-space-3);
  }

  .archive-candidates {
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 190px), 1fr));
    max-height: 250px;
  }
}

.relation-grid {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 240px), 1fr));
}

.muted-code {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.section-card {
  min-width: 0;
  overflow: hidden;
  border-radius: var(--mrr-radius-card);
}

.archive-detail-status {
  margin: 0;
  color: var(--mrr-muted-foreground);
}

/* 身份卡与普通分区卡一致，不另加左侧强调条。 */
.mrr-section-card.archive-header-card {
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-space-3));
}

.archive-header__id {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.archive-header__identity {
  flex: 1 1 24rem;
  min-width: 0;
  overflow-wrap: anywhere;
}

.archive-header__title,
.archive-header p {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.archive-header h2 {
  margin: 0;
  font-size: var(--mrr-font-size-lg);
  font-weight: 650;
  line-height: 1.3;
}

.archive-header p {
  gap: var(--mrr-space-1) var(--mrr-space-4);
  margin: var(--mrr-space-2) 0 0;
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.relation-count-grid {
  grid-template-columns: repeat(5, minmax(0, 1fr));
}

.detail-tabs {
  padding: var(--mrr-card-inset);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.detail-tabs > :deep(.el-tabs__content) {
  padding-top: var(--mrr-space-4);
}

.preview-content pre {
  padding: var(--mrr-space-3);
  overflow: auto;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

@media (max-width: 1200px) {
  .relation-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .relation-count-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

.quality-samples-region {
  min-width: 0;
  scroll-margin-top: 12px;
}

.issue-sample-count {
  padding-block: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

@media (max-width: 760px) {
  .relation-grid,
  .relation-count-grid {
    grid-template-columns: 1fr;
  }

  .archive-stack--workspace .relation-count-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--mrr-space-2);
  }

  .archive-stack--workspace .relation-count-grid .mrr-stat-tile {
    padding: var(--mrr-space-2) var(--mrr-space-3);
  }

  .archive-stack--workspace .relation-count-grid .mrr-stat-tile:last-child {
    grid-column: 1 / -1;
  }

  .archive-stack--workspace .relation-count-grid .mrr-stat-tile__label {
    overflow-wrap: anywhere;
    white-space: normal;
  }
}

.archive-standalone .archive-search-card :deep(.mrr-section-card__header) {
  flex-flow: row wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.archive-standalone .archive-search-card :deep(.mrr-section-card__actions) {
  flex: none;
  width: auto;
}

.archive-search-card :deep(.archive-search-art) {
  width: 108px;
  margin: 0 auto var(--mrr-space-1);
}

.archive-standalone .archive-search-filter .mrr-filter-field--keyword {
  max-width: 420px;
}

.archive-standalone .archive-search-filter:not(.mrr-filter-bar--narrow) :deep(.mrr-filter-bar__commands) {
  flex: none;
}

.archive-standalone .archive-search-filter.mrr-filter-bar--narrow :deep(.mrr-filter-bar__fields) {
  grid-template-columns: minmax(0, 1fr);
}

.archive-search-guide {
  display: grid;
  gap: var(--mrr-space-2);
  justify-items: center;
  padding: var(--mrr-space-6) 0;
  text-align: center;
}

.archive-search-guide p,
.candidate-count {
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.archive-search-guide,
.candidate-results {
  padding-top: var(--mrr-space-4);
  margin-top: var(--mrr-space-4);
  border-top: 1px solid var(--mrr-border);
}

.archive-standalone .candidate-results {
  padding-top: 0;
  border: 0;
}

.archive-standalone .archive-candidates {
  grid-template-columns: minmax(0, 1fr);
  gap: 0;
  max-height: min(44vh, 480px);
}

.archive-standalone .archive-candidate,
.candidate-columns {
  display: grid;
  grid-template-columns: 1fr 1fr 0.9fr 2fr 0.8fr 1fr 16px;
  gap: var(--mrr-space-2);
  align-items: center;
  padding: var(--mrr-space-3);
  font-variant-numeric: tabular-nums;
}

.candidate-columns {
  position: sticky;
  top: 0;
  z-index: var(--mrr-z-sticky);
  min-height: var(--mrr-table-header-height);
  padding-block: var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
  color: var(--mrr-muted-foreground);
  background: var(--mrr-muted);
  box-shadow: 0 -1px var(--mrr-muted);
}

.archive-standalone .archive-candidate {
  font-size: var(--mrr-font-size-md);
  scroll-margin-top: var(--mrr-table-header-height);
  background: transparent;
  border: 0;
  border-bottom: 1px solid var(--mrr-border);
  border-radius: 0;
}

.archive-standalone .archive-candidate > * {
  min-width: 0;
  max-width: 100%;
}

.archive-standalone .archive-candidate:nth-of-type(even) {
  background: var(--mrr-table-stripe-bg);
}

.archive-standalone .archive-candidate:last-child {
  border-bottom: 0;
}

.archive-standalone .archive-candidate[aria-pressed="false"]:hover {
  background: var(--mrr-control-bg-hover);
  border-color: var(--mrr-border);
}

.archive-standalone .archive-candidate[aria-pressed="true"] {
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-border);
}

.candidate-id,
.candidate-label {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

@media (min-width: 961px) {
  .candidate-label {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
}

.archive-review-notices,
.archive-record-identity {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-3);
  align-items: center;
  min-width: 0;
  font-size: var(--mrr-font-size-sm);
  overflow-wrap: anywhere;
}

.archive-review-notices {
  padding: var(--mrr-space-2) var(--mrr-space-3);
  line-height: 1.6;
  color: var(--mrr-tone-warning-ink);
  background: var(--mrr-tone-warning-soft);
  border-radius: var(--mrr-radius-md);
}

.archive-review-notices > span {
  min-width: 0;
}

.archive-standalone .archive-detail-stack {
  --archive-section-bar-height: 44px;

  gap: var(--mrr-space-3);
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-space-3));
}

.archive-standalone .archive-section-bar {
  position: sticky;
  top: var(--g-page-sticky-start, 0);
  z-index: var(--mrr-z-sticky);
  display: flex;
  align-items: center;
  padding-block: var(--mrr-space-1);
  background: var(--mrr-workspace-bg);
}

.archive-standalone .archive-section-stage {
  gap: var(--mrr-space-3);
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--archive-section-bar-height) + var(--mrr-space-3));
  transition: height var(--mrr-motion-move) var(--mrr-ease-switch);
}

.archive-standalone .archive-section-stage > * {
  animation: archive-section-enter var(--mrr-motion-move) var(--mrr-ease-switch) backwards;
}

@keyframes archive-section-enter {
  from {
    opacity: 0;
  }
}

.archive-standalone .archive-header {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-space-3) var(--mrr-card-inset);
}

.archive-standalone .archive-header__identity {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-6);
  align-items: center;
}

.archive-standalone .archive-header h2:focus {
  outline-offset: var(--mrr-space-1);
  border-radius: var(--mrr-radius-sm);
}

.archive-standalone .archive-header p {
  min-width: 0;
  margin: 0;
  font-size: var(--mrr-font-size-sm);
}

.archive-standalone .archive-section-nav {
  --archive-nav-inset: 3px;
  --archive-nav-radius: var(--mrr-radius-lg);
  --archive-nav-inner-radius: max(0px, calc(var(--archive-nav-radius) - var(--archive-nav-inset)));

  flex-wrap: nowrap;
  gap: 0;
  width: max-content;
  max-width: 100%;
  padding: var(--archive-nav-inset);
  margin: 0;
  overflow-x: auto;
  scrollbar-width: none;
  background: var(--mrr-segmented-track);
  border: 0;
  border-radius: var(--archive-nav-radius);
}

.archive-standalone .archive-section-nav::-webkit-scrollbar {
  display: none;
}

.archive-standalone .archive-section-nav :deep(.el-button) {
  flex: none;
  height: 30px;
  min-height: 0;
  padding: 0 0.9em;
  font-size: var(--mrr-font-size-md);
  font-weight: 500;
  color: var(--mrr-muted-foreground);
  background: transparent;
  border: 0;
  border-radius: var(--archive-nav-inner-radius);
}

.archive-standalone .archive-section-nav :deep(.el-button:hover),
.archive-standalone .archive-section-nav :deep(.el-button:focus-visible) {
  color: var(--mrr-muted-foreground);
  background: transparent;
}

.archive-standalone .archive-section-nav :deep([aria-pressed="true"]),
.archive-standalone .archive-section-nav :deep([aria-pressed="true"]:hover),
.archive-standalone .archive-section-nav :deep([aria-pressed="true"]:focus-visible) {
  font-weight: 500;
  color: var(--mrr-card-foreground);
  background: var(--mrr-segmented-selection);
  box-shadow: 0 0 0 0.5px var(--mrr-border), 0 1px 2px rgb(0 0 0 / 12%);
}

.archive-standalone .relation-count-grid {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) var(--mrr-space-6);
  padding-inline: var(--mrr-space-3);
}

.archive-standalone .relation-count-grid .mrr-stat-tile {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: baseline;
  padding: 0;
  background: transparent;
  border: 0;
}

.archive-standalone .relation-count-grid .mrr-stat-tile__value {
  margin: 0;
  font-size: var(--mrr-font-size-md);
}

.archive-standalone .page-review {
  padding: 0 var(--mrr-space-3);
  background: transparent;
}

@media (max-width: 960px) {
  .candidate-columns,
  .archive-standalone .archive-candidate > :last-child {
    display: none;
  }

  .archive-standalone .archive-candidate {
    grid-template-columns: minmax(0, 1fr) minmax(0, 0.45fr) minmax(0, 0.55fr);
    scroll-margin-top: 0;
  }

  .candidate-shelf {
    grid-column: 2 / -1;
  }

  .candidate-id {
    grid-column: 1;
  }

  .candidate-pages {
    grid-row: 2;
    grid-column: 3;
    justify-self: end;
  }

  .candidate-patient {
    grid-row: 2;
    grid-column: 1 / 3;
  }

  .archive-standalone .candidate-match {
    grid-row: 3;
    grid-column: 2 / -1;
    justify-self: end;
  }
}

@media (max-width: 760px) {
  .archive-standalone .page-review,
  .archive-standalone .relation-count-grid {
    column-gap: var(--mrr-space-3);
    padding-inline: 0;
  }

  .archive-standalone .archive-header {
    gap: var(--mrr-space-2);
    padding-inline: var(--mrr-card-inset-compact);
  }
}

@media (max-width: 480px) {
  .archive-standalone .archive-section-nav :deep(.el-button) {
    padding-inline: 0.5em;
    font-size: var(--mrr-font-size-xs);
  }
}
</style>
