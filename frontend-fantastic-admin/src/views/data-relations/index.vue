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
  RelationCoverage,
  RepairPreview,
} from '@/api/modules/data-relations'
/* eslint-disable antfu/if-newline, curly */
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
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
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { formatDateTime } from '@/utils/display-format'
import { handleContentTabKey } from '@/utils/segmented-tabs'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import ArchiveManifestCard from './ArchiveManifestCard.vue'
import ArchiveReconciliationWorkbench from './components/ArchiveReconciliationWorkbench.vue'
import ArchiveScanInspector from './components/ArchiveScanInspector.vue'
import CensusWorkbench from './components/CensusWorkbench.vue'
import { qualityRuleCount, qualityRuleScope, qualityRunCount, qualityRunNote } from './components/quality-observation-semantics'
import QualityCaseReview from './components/QualityCaseReview.vue'
import RepairOrderPanel from './RepairOrderPanel.vue'

defineOptions({ name: 'DataRelationWorkbenchPage' })

const props = withDefaults(defineProps<{ archiveOnly?: boolean }>(), { archiveOnly: false })

const canReadQualitySamples = computed(() => hasPermission('record:read') && hasPermission('system:read'))
const canRepair = computed(() => hasPermission('system:manage') && hasPermission('record:manage'))
const overviewLoading = ref(false)
const searchLoading = ref(false)
const detailLoading = ref(false)
const checking = ref(false)
const previewLoading = ref(false)
const activeTab = ref(props.archiveOnly ? 'archive' : 'overview')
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
let searchVersion = 0
let detailVersion = 0
let searchController: AbortController | undefined
let detailController: AbortController | undefined
let overviewVersion = 0
let qualityVersion = 0
let sessionVersion = 0
const relationDetail = ref<ArchiveRelationDetail | null>(null)
// Older servers may still compare the first same-BAH patient sample. It is not confirmed for this encounter.
const visibleComparisons = computed(() => (relationDetail.value?.comparisons ?? []).filter(row => row.source !== 'mr_patient'))
const linkedPatient = computed(() => {
  const observation = relationDetail.value?.patientRelation
  const patient = observation?.patient
  if (observation?.state !== 'LINKED' || !patient || patient.relationMode !== 'ARCHIVE_ID'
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
  if (linkedPatient.value) { return '已关联' }
  if (observation?.state === 'UNLINKED' && observation.patient === null) { return '未关联' }
  if (observation?.state === 'CONFLICT' || observation?.state === 'LINKED') { return '关联冲突' }
  return '未知'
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
function invalidateArchiveSearch() {
  ++searchVersion
  ++detailVersion
  searchController?.abort()
  detailController?.abort()
  searchController = undefined
  detailController = undefined
  searchLoading.value = false
  detailLoading.value = false
  searchResults.value = []
  selectedArchive.value = null
  relationDetail.value = null
  searchError.value = false
  searchCompleted.value = false
  detailError.value = false
}
watch([searchType, () => searchValue.value.trim()], invalidateArchiveSearch, { flush: 'sync' })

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
watch(() => useUserStore().token, resetPage, { flush: 'sync' })
watch(canReadQualitySamples, (allowed) => {
  if (!allowed) {
    ++qualityVersion
    qualityLoading.value = false
    qualityLoaded.value = false
    issues.value = []
    resetIssueFilters()
    invalidatePreview()
    previewVisible.value = false
  }
  if (!props.archiveOnly) void loadQualityData().catch(() => {})
}, { flush: 'sync' })
watch(() => props.archiveOnly, () => {
  resetPage()
  if (!props.archiveOnly) void loadDashboard()
}, { flush: 'sync' })
onBeforeUnmount(() => {
  railDivider.value?.cancel()
  invalidatePreview()
  invalidateArchiveSearch()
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

const { maxInlineActions: archiveMaxInlineActions, actionColumnWidth: archiveActionColumnWidth } = useTableActionLayout(1, 1)
function archiveActions(row: ArchiveSearchResult): MrrTableAction[] {
  return [{ key: 'detail', label: `查看病案主档 ${row.id} 的关系`, icon: 'i-lucide:eye', tone: 'primary', placement: 'inline' }]
}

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

function numberValue(value: unknown) {
  return typeof value === 'number' ? value : Number(value ?? 0)
}

function formatNumber(value: unknown) {
  if (value == null) return '未知'
  return numberValue(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}

function formatPercent(value: unknown) {
  if (value == null) return '未知'
  return `${formatNumber(value)}%`
}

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

function relationTagType(status: RelationCoverage['status']) {
  if (status === 'UNKNOWN') return 'neutral'
  if (status === 'HEALTHY') return 'success'
  if (status === 'WARNING' || status === 'LEGACY') return 'warning'
  return 'danger'
}

function relationStatusLabel(status: RelationCoverage['status']) {
  return { HEALTHY: '正常', WARNING: '警告', CRITICAL: '严重', LEGACY: '遗留关联', UNKNOWN: '未知' }[status] ?? status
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

async function loadQualityData() {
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
            const run = response.data?.latestRun
            if (run === null) { return { data: [] as DataQualityIssue[] } }
            if (!run || !Number.isSafeInteger(run.id) || run.id <= 0) { throw new Error('检查批次编号无效') }
            return getDataQualityIssues(300, run.id)
          },
          () => getDataQualityIssues(300),
        )
      : Promise.resolve({ data: [] as DataQualityIssue[] })
    const [summaryResult, issueResult] = await Promise.allSettled([summaryRequest, sampleRequest])
    if (current !== qualityVersion) return
    const failures = [summaryResult, issueResult].filter(result => result.status === 'rejected')
    const failure = failures.find(result => isSessionAccessDenied(result.reason)) ?? failures[0]
    if (failure) throw failure.reason
    if (summaryResult.status !== 'fulfilled' || issueResult.status !== 'fulfilled') throw new Error('Invalid quality response')
    const summaryResponse = summaryResult.value
    const issueResponse = issueResult.value
    if (!summaryResponse.data || !Array.isArray(issueResponse.data)) throw new Error('Invalid quality response')
    qualitySummary.value = summaryResponse.data
    issues.value = canReadQualitySamples.value ? issueResponse.data : []
    qualityLoaded.value = canReadQualitySamples.value
  }
  catch (error) {
    if (current === qualityVersion) {
      qualityFailed.value = true
      if (isSessionAccessDenied(error)) {
        qualityLoaded.value = false
        qualitySummary.value = null
        issues.value = []
        resetIssueFilters()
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
  try {
    await Promise.all([loadOverview(), loadQualityData()])
  }
  catch {
    ElMessage.error('数据关系工作台加载失败')
  }
}

async function searchArchives(openSingle = true) {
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
    searchResults.value = response.data ?? []
    searchCompleted.value = true
    if (openSingle && searchResults.value.length === 1) {
      void openArchive(searchResults.value[0])
    }
  }
  catch {
    if (current === searchVersion) searchError.value = true
  }
  finally {
    if (current === searchVersion) {
      searchLoading.value = false
      searchController = undefined
    }
  }
}

async function openArchive(row: ArchiveSearchResult) {
  if (selectedArchive.value?.id === row.id && (detailLoading.value || relationDetail.value)) return
  const current = ++detailVersion
  detailController?.abort()
  const controller = new AbortController()
  detailController = controller
  selectedArchive.value = row
  relationDetail.value = null
  detailError.value = false
  detailLoading.value = true
  activeTab.value = 'archive'
  try {
    const response = await getArchiveRelationDetail(row.id, controller.signal)
    if (current !== detailVersion) return
    if (!response.data || Number(response.data.archive.id) !== row.id) throw new Error('Archive detail identity mismatch')
    relationDetail.value = response.data
  }
  catch {
    if (current === detailVersion) detailError.value = true
  }
  finally {
    if (current === detailVersion) {
      detailLoading.value = false
      detailController = undefined
    }
  }
}

function focusArchiveSection(section: string) {
  const target = detailRegion.value?.querySelector<HTMLElement>(`[data-archive-section="${section}"]`)
  if (!target) return
  target.focus({ preventScroll: true })
  target.scrollIntoView({ block: 'start', behavior: 'auto' })
}

function retryArchive() {
  if (selectedArchive.value) void openArchive(selectedArchive.value)
}

async function runChecks() {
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
  catch {
    if (current === previewVersion) previewError.value = true
  }
  finally {
    if (current === previewVersion) previewLoading.value = false
  }
}

function retryPreview() {
  if (previewIssue.value) void showRepairPreview(previewIssue.value)
}

async function locateIssueArchive(issue: DataQualityIssue) {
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
  <MrrPageShell class="relation-workbench">
    <MrrPageHeader
      :title="archiveOnly ? '病案工作台' : '数据关系工作台'"

      :description="archiveOnly ? '按病案号、上架号或主档 ID 查找病案，集中核对患者、扫描影像、文件完整性及关联异常。' : '以 mr_archive 为中心查看统计、患者、扫描、装箱和迁移数据，发现缺失关联与字段冲突。关联检查、影像完整性观察与修复预览集中查看。'"
    >
      <template #actions>
        <router-link v-if="archiveOnly" class="el-button" to="/data-relations">
          数据关系工作台
        </router-link>
        <router-link v-else class="el-button" to="/archive-workbench">
          打开病案工作台
        </router-link>
        <el-button v-if="!archiveOnly" :loading="overviewLoading" @click="loadDashboard">
          刷新
        </el-button>
        <el-button v-if="!archiveOnly" type="primary" :loading="checking" @click="runChecks">
          执行检查
        </el-button>
      </template>
    </MrrPageHeader>

    <section v-if="!archiveOnly" class="mrr-metric-grid mrr-metric-grid--four" aria-label="数据关系健康总览">
      <MrrMetricCard
        icon="i-lucide:heart-pulse"
        label="关系健康度"
        :value="formatPercent(overview?.healthScore)"
        note="基于可用统计估算；未知项不计入"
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

    <el-tabs v-model="activeTab" class="workbench-tabs" :class="{ 'workbench-tabs--archive-only': archiveOnly }" @keydown="handleContentTabKey">
      <el-tab-pane v-if="!archiveOnly" label="关系总览" name="overview">
        <AppLoading v-if="overviewLoading && !overview" type="card" :cols="3" />
        <div v-else v-loading="overviewLoading" class="overview-stack">
          <section class="relation-grid" aria-label="各数据表关联覆盖率">
            <MrrSectionCard
              v-for="relation in overview?.relations ?? []"
              :key="relation.tableName"
              class="relation-card"
            >
              <div class="relation-card__header">
                <div>
                  <strong>{{ relation.label }}</strong>
                  <code>{{ relation.tableName }}</code>
                </div>
                <MrrStatusTag :label="relationStatusLabel(relation.status)" :title="relation.status" :tone="relationTagType(relation.status)" />
              </div>
              <p>{{ relation.relation }}</p>
              <div class="coverage-row">
                <strong>{{ relation.source === 'STATISTICS_UNAVAILABLE' ? '统计不可用' : relation.source === 'PATIENT_LINK_NOT_MEASURED' ? '待核实' : relation.coverageIncluded ? formatPercent(relation.coverage) : '遗留关联' }}</strong>
                <span v-if="relation.estimated">估算值</span>
              </div>
              <el-progress
                v-if="relation.coverageIncluded"
                :percentage="Math.min(100, Math.max(0, relation.coverage ?? 0))"
                :stroke-width="8"
                :show-text="false"
              />
              <dl>
                <div>
                  <dt>总数</dt>
                  <dd>{{ formatNumber(relation.totalCount) }}</dd>
                </div>
                <div>
                  <dt>已关联</dt>
                  <dd>{{ formatNumber(relation.linkedCount) }}</dd>
                </div>
                <div>
                  <dt>缺失</dt>
                  <dd :class="{ 'relation-count--missing': Number(relation.missingCount) > 0 }">
                    {{ formatNumber(relation.missingCount) }}
                  </dd>
                </div>
              </dl>
              <small class="relation-card__provenance">来源：{{ relation.source }} · 统计时间：{{ formatDateTime(relation.analyzedAt) }}</small>
            </MrrSectionCard>
          </section>

          <MrrSectionCard class="section-card" title="关联检查结果" description="最近批次已保存的规则观察；未完成批次可能仅有部分结果。">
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
              <el-table-column label="级别" width="100" class-name="mrr-table-status-column">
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

      <el-tab-pane label="病案工作台" name="archive">
        <div class="archive-stack" :class="{ 'archive-stack--workspace': archiveOnly }" :style="archiveOnly ? { '--archive-rail-width': `${railWidth}px` } : undefined">
          <div :id="archiveOnly ? 'archive-search-pane' : undefined" class="archive-search-rail" :class="{ 'archive-search-rail--legacy': !archiveOnly }" role="region" aria-label="病案检索及候选">
            <MrrSectionCard :body-padding="archiveOnly ? 'compact' : 'normal'" title="查找病案" description="选择编号类型，查询病案主档及其跨表关系。">
              <MrrFilterBar embedded labelled :focus-ring="false" :layout="archiveOnly ? 'grid' : 'inline'" class="archive-search-filter">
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
                  <el-input id="relation-search-value" ref="archiveSearchInput" v-model="searchValue" aria-label="病案查询值" clearable :placeholder="searchPrompt" @keyup.enter="searchArchives()" />
                </div>
                <template #actions>
                  <MrrFilterActionButton type="primary" action="search" feedback="request" :pending="searchLoading" :busy="searchLoading" @click="searchArchives()">
                    查询
                  </MrrFilterActionButton>
                </template>
              </MrrFilterBar>
            </MrrSectionCard>
            <MrrSectionCard v-if="archiveOnly && (searchLoading || searchCompleted || searchError)" body-padding="compact" title="病案主档候选" :description="searchCompleted ? `本次返回 ${searchResults.length} 条，最多 20 条` : '按编号检索后选择病案'">
              <AppLoading v-if="searchLoading" />
              <AppError v-else-if="searchError" message="病案查询失败，请重试" @retry="searchArchives()" />
              <AppEmpty v-else-if="!searchResults.length" size="compact" :description="searchCompleted ? '当前条件未找到病案主档' : '等待检索'" />
              <div v-else class="archive-candidates">
                <button v-for="candidate in searchResults" :key="candidate.id" type="button" class="archive-candidate" :aria-pressed="selectedArchive?.id === candidate.id" :aria-label="`查看病案主档 ${candidate.id} 的关系`" @click="openArchive(candidate)">
                  <span class="candidate-heading"><strong>{{ candidate.bah || '未记录病案号' }}</strong><small>#{{ candidate.id }}</small></span>
                  <span>历史登记：{{ candidate.patientName || '未记录姓名' }} · {{ candidate.department || '—' }}</span>
                  <small>上架号 {{ candidate.sjh || '—' }} · {{ candidate.scanCount ?? '未知' }} 张扫描</small>
                  <el-tag size="small" effect="plain" :type="candidate.matchType === 'EXACT' ? 'success' : 'warning'">
                    {{ candidate.matchType === 'EXACT' ? '精确匹配' : candidate.matchType === 'IMPLICIT_SHELF' ? '低位病案号匹配' : '格式差异' }}
                  </el-tag>
                </button>
              </div>
              <el-button
                v-if="relationDetail && !detailLoading && !detailError && selectedArchive?.id === relationDetail.archive.id && hasPermission('system:read') && hasPermission('record:read')"
                class="archive-reader-shortcut"
                @click="focusArchiveSection('images')"
              >
                定位影像核对
              </el-button>
            </MrrSectionCard>
          </div>

          <MrrResizeHandle v-if="archiveOnly" ref="railDivider" v-model="railWidth" class="archive-rail-divider" :min="220" :max="360" :default-width="260" label="调整检索栏宽度" controls="archive-search-pane" />

          <MrrSectionCard v-if="!archiveOnly && searchResults.length" class="section-card" title="病案主档候选" description="精确匹配优先；低位病案号也作为上架号候选，存在冲突时需核对。">
            <el-table :data="searchResults" row-key="id" :current-row-key="selectedArchive?.id" highlight-current-row @row-click="openArchive">
              <el-table-column v-bind="tableSequenceColumn()" />
              <el-table-column prop="id" label="主档 ID" width="120" />
              <el-table-column prop="bah" label="病案号（BAH）" min-width="150" />
              <el-table-column prop="sjh" label="上架号（SJH）" min-width="150" />
              <el-table-column prop="patientName" label="登记姓名" width="120" />
              <el-table-column prop="department" label="登记科室" min-width="140" />
              <el-table-column prop="scanCount" label="扫描数" width="100" />
              <el-table-column label="匹配方式" min-width="180" class-name="mrr-table-status-column">
                <template #default="{ row }">
                  <el-tag :type="row.matchType === 'EXACT' ? 'success' : 'warning'">
                    {{ row.matchType === 'EXACT' ? '精确匹配（EXACT）' : row.matchType === 'FORMAT_ONLY' ? '格式差异（FORMAT_ONLY）' : row.matchType === 'IMPLICIT_SHELF' ? '低位病案号匹配' : row.matchType }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" :width="archiveActionColumnWidth" fixed="right" align="center">
                <template #default="{ row }">
                  <MrrTableActions :actions="archiveActions(row as ArchiveSearchResult)" :max-inline="archiveMaxInlineActions" @select="openArchive(row as ArchiveSearchResult)" />
                </template>
              </el-table-column>
            </el-table>
          </MrrSectionCard>
          <AppError v-else-if="!archiveOnly && searchError" message="病案查询失败，请重试" @retry="searchArchives()" />
          <AppEmpty v-else-if="!archiveOnly && searchCompleted && !searchLoading" icon="i-lucide:search-x" description="当前条件未找到病案主档" />

          <div ref="detailRegion" v-loading="detailLoading" class="archive-detail-stack" :aria-busy="detailLoading">
            <p v-if="detailLoading && selectedArchive" class="archive-detail-status" role="status">
              正在加载病案主档 #{{ selectedArchive.id }} 的关系…
            </p>
            <AppError v-else-if="detailError" message="病案关系加载失败，请重试" @retry="retryArchive" />
            <template v-else-if="relationDetail">
              <MrrSectionCard class="section-card archive-header-card">
                <div class="archive-header">
                  <div>
                    <span class="archive-header__id">病案主档 #{{ relationDetail.archive.id }}</span>
                    <h3>{{ relationDetail.archive.patientName || '未记录登记姓名' }}</h3>
                    <p>
                      病案号（BAH）：{{ relationDetail.archive.bah || '—' }} ·
                      上架号（SJH）：{{ relationDetail.archive.sjh || '—' }} ·
                      登记科室：{{ relationDetail.archive.department || '—' }}
                    </p>
                  </div>
                  <div class="flex flex-wrap items-center gap-2">
                    <el-tag type="info" effect="plain">
                      旧主档兼容属性
                    </el-tag>
                    <router-link v-if="hasPermission('record:read') && selectedArchive?.sjh && /^\d{4,}$/.test(selectedArchive.sjh)" class="el-button" :to="{ path: '/archive', query: { sjh: selectedArchive.sjh } }">
                      浏览影像
                    </router-link>
                  </div>
                </div>
              </MrrSectionCard>

              <!-- 五个计数只是关系概况，用卡内摘要块；原来是五张带外框的 el-card，与下方真正的分区卡同一层级。 -->
              <section class="relation-count-grid mrr-stat-strip" aria-label="记录观测概况">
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
                  <strong class="mrr-stat-tile__value">{{ formatNumber(relationDetail.scanSummary.activeCount) }}</strong>
                </div>
                <div class="mrr-stat-tile">
                  <span class="mrr-stat-tile__label">未关联候选扫描行</span>
                  <strong class="mrr-stat-tile__value">{{ formatNumber(relationDetail.scanSummary.unlinkedCandidateCount) }}</strong>
                </div>
              </section>

              <section class="page-review" aria-label="页码复核">
                <strong>页码复核</strong>
                <template v-if="pageReview">
                  <el-tag :type="pageReview.missing ? 'warning' : 'info'">
                    空页码 {{ formatNumber(pageReview.missing) }} 行
                  </el-tag>
                  <el-tag :type="pageReview.excess ? 'warning' : 'info'">
                    同页多出 {{ formatNumber(pageReview.excess) }} 行
                  </el-tag>
                  <span>同一非空页码从第二行起计数，不能据此删除影像。</span>
                </template>
                <span v-else>暂无分项数据，请核对原始扫描记录。</span>
                <el-button v-if="archiveOnly && hasPermission('system:read') && hasPermission('record:read')" link type="primary" @click="focusArchiveSection('images')">
                  逐张核对
                </el-button>
              </section>

              <el-alert
                v-for="warning in relationDetail.warnings"
                :key="warning"
                :title="warning"
                type="warning"
                :closable="false"
                show-icon
              />

              <nav v-if="archiveOnly" class="archive-section-nav" aria-label="病案详情分区">
                <el-button v-if="hasPermission('system:read') && hasPermission('record:read')" @click="focusArchiveSection('images')">
                  影像核对
                </el-button>
                <el-button v-if="hasPermission('system:read') && hasPermission('record:read')" @click="focusArchiveSection('manifest')">
                  文件完整性
                </el-button>
                <el-button v-if="canRepair" @click="focusArchiveSection('repairs')">
                  修复工单
                </el-button>
                <el-button @click="focusArchiveSection('comparison')">
                  字段对比
                </el-button>
                <el-button @click="focusArchiveSection('records')">
                  关联记录
                </el-button>
              </nav>
              <section v-if="archiveOnly && selectedArchive && hasPermission('system:read') && hasPermission('record:read')" class="mrr-focus-surface" data-archive-section="images" tabindex="-1" aria-label="影像核对分区">
                <ArchiveScanInspector :key="`scan-${selectedArchive.id}`" :archive-id="selectedArchive.id" />
              </section>
              <section v-if="selectedArchive && hasPermission('system:read') && hasPermission('record:read')" class="mrr-focus-surface" data-archive-section="manifest" tabindex="-1" aria-label="文件完整性分区">
                <ArchiveManifestCard :key="selectedArchive.id" :archive-id="selectedArchive.id" />
              </section>
              <section v-if="selectedArchive && canRepair" class="mrr-focus-surface" data-archive-section="repairs" tabindex="-1" aria-label="修复工单分区">
                <RepairOrderPanel :key="`repair-${selectedArchive.id}`" :archive-id="selectedArchive.id" />
              </section>

              <MrrSectionCard data-archive-section="comparison" tabindex="-1" class="section-card mrr-focus-surface" title="跨表字段对比" description="仅比较各来源首条返回记录，不代表全量一致或权威来源；登记页数与有效扫描行数仅供参考。">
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

              <el-tabs data-archive-section="records" tabindex="-1" class="detail-tabs mrr-focus-surface" type="border-card" @keydown="handleContentTabKey">
                <el-tab-pane :label="`统计记录 (${relationDetail.statistics.length})`">
                  <el-table :data="relationDetail.statistics" max-height="420">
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
                <el-tab-pane label="患者住院记录">
                  <MrrSectionCard title="患者外键关联" :description="linkedPatient ? '按 archive_id 精确读取；外键存在不等于权威材料或访问授权已核实。' : '不会使用同病案号样本补齐正式关联。'">
                    <p v-if="!linkedPatient" class="mrr-muted-text" role="status">
                      {{ patientLinkLabel === '未关联' ? '尚无患者外键关联' : patientLinkLabel === '关联冲突' ? '患者外键关联存在冲突，未选择任何患者记录' : '当前服务未提供可确认的外键关联状态' }}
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
                      <el-table-column prop="name" label="姓名" width="120" />
                      <el-table-column prop="idcard" label="患者标识" min-width="170" show-overflow-tooltip />
                      <el-table-column prop="department" label="科室" min-width="130" />
                      <el-table-column prop="bingqu" label="病区" min-width="120" />
                      <el-table-column prop="chuangwei" label="床位" width="100" />
                    </el-table>
                  </MrrSectionCard>
                </el-tab-pane>
                <el-tab-pane :label="`装箱记录 (${relationDetail.boxes.length})`">
                  <el-table :data="relationDetail.boxes" max-height="420">
                    <el-table-column v-bind="tableSequenceColumn()" />
                    <el-table-column prop="id" label="ID" width="90" />
                    <el-table-column prop="relationMode" label="关联方式" width="130" />
                    <el-table-column prop="boxNo" label="实际箱号" min-width="130" />
                    <el-table-column prop="expectedBoxNo" label="预期箱号" min-width="130" />
                    <el-table-column prop="status" label="状态" width="110" />
                    <el-table-column prop="remark" label="备注" min-width="180" show-overflow-tooltip />
                  </el-table>
                </el-tab-pane>
                <el-tab-pane :label="`扫描样本 (${relationDetail.scanSamples.length})`">
                  <el-table :data="relationDetail.scanSamples" max-height="420">
                    <el-table-column v-bind="tableSequenceColumn()" />
                    <el-table-column prop="id" label="ID" width="100" />
                    <el-table-column prop="pages" label="页码" width="90" />
                    <el-table-column prop="filename" label="文件名" min-width="180" show-overflow-tooltip />
                    <el-table-column prop="btype" label="类型" width="90" />
                    <el-table-column prop="migrationStatus" label="迁移状态" width="130" />
                    <el-table-column prop="hasOss" label="OSS 地址" width="100" />
                  </el-table>
                </el-tab-pane>
              </el-tabs>
            </template>
            <MrrSectionCard v-else-if="archiveOnly && !searchLoading" class="archive-start-card" title="病案详情" description="选择病案后在此核对相关信息">
              <div class="archive-start-content" role="status">
                <MrrIllustration v-if="!searchError" :variant="searchCompleted && !searchResults.length ? 'search' : 'archive'" />
                <span v-else class="archive-start-icon" aria-hidden="true"><FaIcon name="i-lucide:circle-alert" /></span>
                <h3>{{ searchError ? '病案查询未完成' : searchCompleted && !searchResults.length ? '未找到匹配病案' : searchResults.length ? '请选择病案主档' : '开始病案核对' }}</h3>
                <p>{{ searchError ? '请在检索区重试查询。' : searchCompleted && !searchResults.length ? '检查查询类型与原始编号，或换用其他编号重新查询。' : searchResults.length ? '从检索结果选择对应主档，核对其关联记录。' : '使用病案号、上架号或主档 ID 进行检索。选中病案后即可查看当前权限允许的内容。' }}</p>
                <div v-if="!searchCompleted && !searchError" class="archive-start-capabilities" aria-label="核对内容">
                  <span><FaIcon name="i-lucide:git-fork" aria-hidden="true" /> 关联记录</span>
                  <span><FaIcon name="i-lucide:shield-check" aria-hidden="true" /> 文件完整性</span>
                  <span v-if="hasPermission('record:read')"><FaIcon name="i-lucide:images" aria-hidden="true" /> 影像核对</span>
                </div>
              </div>
              <div v-if="!searchResults.length" class="archive-start-actions">
                <el-button @click="focusSearch">
                  返回检索
                </el-button>
              </div>
            </MrrSectionCard>
            <AppEmpty v-else-if="!archiveOnly && !searchLoading && !searchError && (!searchCompleted || searchResults.length)" description="查询并选择一份病案后查看跨表关系">
              <template #illustration>
                <MrrIllustration variant="relations" />
              </template>
            </AppEmpty>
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
        <RepairOrderPanel v-if="activeTab === 'repairs'" />
        <QualityCaseReview v-if="activeTab === 'repairs'" />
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
              <el-table-column label="严重程度" width="120" class-name="mrr-table-status-column">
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
    </el-tabs>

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
.relation-workbench {
  display: grid;
  min-width: 0;
}

.archive-header,
.relation-card__header,
.coverage-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
}

.archive-header,
.relation-card__header,
.coverage-row {
  justify-content: space-between;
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

.relation-card small {
  color: var(--el-text-color-secondary);
}

.workbench-tabs--archive-only > :deep(.el-tabs__header) {
  display: none;
}

.workbench-tabs :deep(.el-tabs__content) {
  overflow: visible;
}

.overview-stack,
.archive-stack,
.archive-detail-stack,
.quality-stack,
.preview-content {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
  min-width: 0;
}

/* The standalone workspace keeps search context beside the current record. */
.archive-stack--workspace {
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

.archive-start-capabilities {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  justify-content: center;
}

.archive-start-capabilities span {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
  padding: var(--mrr-space-1) var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-sm);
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

.archive-search-rail:not(.archive-search-rail--legacy) .archive-search-filter :deep(.mrr-filter-bar__actions) {
  width: 100%;
}

.archive-search-rail:not(.archive-search-rail--legacy) .archive-search-filter :deep(.mrr-filter-bar__actions > .el-button) {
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
  color: var(--el-text-color-secondary);
}

.archive-reader-shortcut {
  display: none;
}

@media (max-width: 1050px) {
  .archive-reader-shortcut {
    display: flex;
    width: 100%;
    margin-top: var(--mrr-space-2);
  }
}

@media (pointer: coarse) {
  .archive-reader-shortcut {
    min-height: 44px;
  }
}

.archive-section-nav {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  padding: var(--mrr-space-2);
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-light);
  border-radius: var(--mrr-radius-card);
}

.archive-section-nav :deep(.el-button + .el-button) {
  margin-left: 0;
}

[data-archive-section] {
  min-width: 0;
  scroll-margin-top: 16px;
}

@media (max-width: 1050px) {
  .archive-rail-divider {
    display: none;
  }

  .archive-stack--workspace {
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

.relation-card__header {
  flex-wrap: wrap;
  align-items: flex-start;
}

.relation-card__header > div {
  display: grid;
  flex: 1 1 auto;
  gap: var(--mrr-space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}

.relation-card code,
.muted-code {
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.relation-card p {
  margin: var(--mrr-space-2) 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.5;
  color: var(--el-text-color-secondary);
  overflow-wrap: anywhere;
}

.coverage-row strong {
  font-size: var(--mrr-font-size-metric);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
}

.relation-card dl {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 96px), 1fr));
  gap: var(--mrr-space-3);
  padding: var(--mrr-space-2) 0;
  margin: var(--mrr-space-2) 0;
  border-top: 1px solid var(--mrr-border);
  border-bottom: 1px solid var(--mrr-border);
}

.relation-count--missing {
  color: var(--mrr-tone-warning-ink);
}

.relation-card__provenance {
  display: block;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.relation-card dl div {
  display: grid;
  gap: var(--mrr-space-1);
}

.relation-card dt {
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.relation-card dd {
  margin: 0;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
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

/* 当前对象的强调条与 OSS 迁移「当前任务」卡同宽（3px），两处语义相同：这张卡是当前焦点对象。 */
.mrr-section-card.archive-header-card {
  border-left: 3px solid var(--el-color-primary);
}

.archive-header__id {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.archive-header > div { min-width: 0; overflow-wrap: anywhere; }

.archive-header { flex-wrap: wrap; }

.archive-header h3 {
  margin: var(--mrr-space-1) 0;
  font-size: var(--mrr-font-size-title-compact);
  font-weight: 650;
  line-height: 1.3;
}

.archive-header p {
  margin-bottom: 0;
  color: var(--el-text-color-secondary);
}

.relation-count-grid {
  grid-template-columns: repeat(5, minmax(0, 1fr));
}

.detail-tabs {
  border-radius: var(--mrr-radius-card);
}

.preview-content pre {
  padding: var(--mrr-space-3);
  overflow: auto;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  background: var(--el-fill-color-light);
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
</style>
