<script setup lang="ts">
/* eslint-disable vue/first-attribute-linebreak, vue/html-closing-bracket-newline, vue/html-indent */
import type { StatisticsBatchItem, StatisticsFilters } from '@/api/modules/statistics'
import type { StatisticsRecord, StatisticsSummary, TypeStatistics } from '@/api/types'
import type { MetricTone } from '@/components/MrrMetricCard/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { useMediaQuery } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { Download, ListFilter, X } from 'lucide-vue-next'
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'

import { useRouter } from 'vue-router'
import { exportStatisticsCsv, getStatisticsList, getStatisticsSummary } from '@/api/modules/statistics'

import { hasRecordRows } from '@/api/page-result'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { focusRetryResult } from '@/components/AppError/focus'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterDateRange from '@/components/MrrFilterBar/FilterDateRange.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSummaryDialog from '@/components/MrrSummaryDialog/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { compareArchiveTypeLabels } from '@/constants/archive-types'
import { useUserStore } from '@/store/modules/user'
import { vPageSizeLabel } from '@/ui/provider/control-labels'
import useAuth from '@/utils/composables/useAuth'
import { copyText as copyToClipboard } from '@/utils/copy-text'
import { formatObservedCount, isObservedCount } from '@/utils/display-format'
import { downloadBlob } from '@/utils/file-download'
import { formatMedicalRecordCode, resolveArchiveLookup } from '@/utils/medical-record-code'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { pageRowOffset, tableSequenceColumn } from '@/utils/table-sequence'
import { ARCHIVE_DEFAULT_PAGE_SIZE, getArchivePageSize } from './archive-layout'
import StatisticsBatchDialog from './StatisticsBatchDialog.vue'

defineOptions({ name: 'StatisticsDetailPage' })

interface ArchiveItem extends StatisticsRecord {
  patientName?: string
  inpatientDepartment?: string
  patientId?: string
  dischargeDate?: string
}

type ArchiveDisplayMode = 'folder' | 'list'

interface ListData {
  total: number
  size: number
  totalPages: number
  page: number
  list: ArchiveItem[]
}

const router = useRouter()
const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
const exportLoading = ref(false)
const loading = ref(false)
const error = ref('')
const summaryData = ref<StatisticsSummary>({ byType: [], total: {} })
const summaryObserved = ref(false)
const summaryFailed = ref(false)
const summaryLoading = ref(false)
const summarySection = ref<InstanceType<typeof MrrSummaryDialog>>()
const summaryError = ref<InstanceType<typeof AppError>>()
const listObserved = ref(false)
const observedListTotal = ref<number | null>(null)
const listData = ref<ListData>({
  total: 0,
  size: ARCHIVE_DEFAULT_PAGE_SIZE,
  totalPages: 0,
  page: 1,
  list: [],
})

const currentPage = ref(1)
const compactPagination = useMediaQuery('(max-width: 760px)')
const pageSize = ref(ARCHIVE_DEFAULT_PAGE_SIZE)
const archiveShelfRef = ref<HTMLElement | null>(null)
const listError = ref<InstanceType<typeof AppError>>()
const archiveDisplayMode = ref<ArchiveDisplayMode>('folder')
const manualListSize = ref<number>()
const archivePageSizes = computed(() => [...new Set([10, 20, 50, 100, pageSize.value])].sort((a, b) => a - b))
const paginationLayout = computed(() => [
  'total',
  'prev',
  'pager',
  'next',
  ...(listData.value.total > pageSize.value ? ['jumper'] : []),
  ...(archiveDisplayMode.value === 'list' ? ['sizes'] : []),
].join(', '))

const archiveActions: MrrTableAction[] = [{
  key: 'view',
  label: '查看影像',
  icon: 'i-lucide:eye',
  tone: 'primary',
  placement: 'inline',
}]
const {
  maxInlineActions: archiveMaxInlineActions,
  actionColumnWidth: archiveActionColumnWidth,
} = useTableActionLayout(archiveActions.length, 1)

let resizeObserver: ResizeObserver | null = null
let archiveListRequest: AbortController | undefined
let summaryRequest: AbortController | undefined
let exportRequestId = 0
let needsFullRefresh = false
let activationId = 0
let isPageActive = false
function isCurrentPage() { return isPageActive && canRead.value && userStore.sharedSessionIsCurrent() }

const batchOpen = ref(false)
const filters = reactive({
  keyword: '',
  bah: '',
  sjh: '',
  type: '',
  dateRange: [] as string[] | null,
})

const sortKey = ref('date-desc')
const sortOptions = [
  { key: 'date-desc', label: '按归档日期倒序', prop: 'date', order: 'desc' },
  { key: 'date-asc', label: '按归档日期升序', prop: 'date', order: 'asc' },
  { key: 'bah-asc', label: '按病案号升序', prop: 'bah', order: 'asc' },
  { key: 'pages-desc', label: '按页数倒序', prop: 'pages', order: 'desc' },
]

const typeOptions = computed(() => {
  const source: TypeStatistics[] = summaryData.value?.byType ?? []
  return source
    .map(item => String(item?.type ?? '').trim())
    .filter(item => item && item.toUpperCase() !== 'NULL')
    // type 是病案（档案袋）级类型（如「住院病案」「未扫描」），不是页面类型字典；
    // 接口按分组插入顺序返回，这里统一按名称排序并把「未扫描」压到最后。
    .sort(compareArchiveTypeLabels)
})

const currentSort = computed(() => sortOptions.find(item => item.key === sortKey.value) || sortOptions[0])

// 高级筛选只收日期范围与排序；病案号、上架号是主行条件。计数只表示「填了几项」，
// 不代表已提交（排序恒有值，不计入）。
const advancedCount = computed(() => (filters.dateRange?.length ? 1 : 0))

interface SummaryCard {
  label: string
  value: string
  note?: string
  tone: MetricTone
  icon: string
}

function currentPageRegisteredPages() {
  if (!listObserved.value) { return null }
  let sum = 0
  for (const item of listData.value.list) {
    if (!isObservedCount(item.pages)) { return null }
    sum += item.pages
    if (!Number.isSafeInteger(sum)) { return null }
  }
  return sum
}

const summaryCards = computed<SummaryCard[]>(() => [
  { label: '登记记录数（全库）', value: formatObservedCount(summaryObserved.value ? summaryData.value.total?.totalRecords : null), tone: 'blue', icon: 'i-lucide:database' },
  { label: '登记页数合计（全库）', value: formatObservedCount(summaryObserved.value ? summaryData.value.total?.totalPages : null), note: '非实际影像页数', tone: 'violet', icon: 'i-lucide:file-text' },
  { label: '不同登记病案号数', value: formatObservedCount(summaryObserved.value ? summaryData.value.uniqueBAHCount : null), note: '按旧编号分组，非住院次数', tone: 'green', icon: 'i-lucide:contact-round' },
  { label: '登记记录数（当前筛选）', value: formatObservedCount(observedListTotal.value), tone: 'blue', icon: 'i-lucide:folder-open' },
  { label: '本页登记记录数', value: formatObservedCount(listObserved.value ? listData.value.list.length : null), tone: 'teal', icon: 'i-lucide:list' },
  { label: '当前页登记页数', value: formatObservedCount(currentPageRegisteredPages()), tone: 'amber', icon: 'i-lucide:files' },
])

function normalizeText(value: unknown) {
  const text = String(value ?? '').trim()
  return text && text.toUpperCase() !== 'NULL' ? text : '-'
}

function padTo8Digits(value: unknown) {
  return formatMedicalRecordCode(value)
}

function formatDate(value: unknown) {
  const text = normalizeText(value)
  if (text === '-') {
    return '-'
  }
  return text.replace(/\//g, '-').split(/[ T]/)[0]
}

async function copyCode(text: string, label: string, originalText?: string) {
  if (!isCurrentPage()) { return }
  await copyToClipboard(text, { success: `${label} ${originalText || text} 已复制` })
}

function archiveKey(item: ArchiveItem, index = 0) {
  return [
    item.bah,
    item.patientId,
    item.cid,
    item.date,
    item.type,
    item.pages,
    item.openerNo,
    item.sjh,
    index,
  ].join('|')
}

function tableIndex(index: number) {
  return pageRowOffset(listData.value.page, listData.value.size) + index + 1
}

async function loadSummary() {
  if (!isCurrentPage()) { return }
  summaryObserved.value = false
  summaryFailed.value = false
  summaryLoading.value = true
  summaryRequest?.abort()
  summaryRequest = new AbortController()
  const { signal } = summaryRequest
  const current = () => isCurrentPage() && !signal.aborted
  try {
    const res = await getStatisticsSummary(signal)
    if (current()) {
      const data = res.data
      if (!data || typeof data !== 'object' || Array.isArray(data) || (data.byType != null && !Array.isArray(data.byType))) {
        throw new TypeError('未取得有效统计概况')
      }
      summaryData.value = data
      summaryObserved.value = true
    }
  }
  catch (err) {
    if (current()) {
      if (isSessionAccessDenied(err)) { denyStatistics(); return }
      summaryData.value = { byType: [], total: {} }
      summaryFailed.value = true
    }
  }
  finally {
    if (current()) { summaryLoading.value = false }
  }
}

async function retrySummary() {
  if (summaryLoading.value) { return }
  const id = activationId
  await loadSummary()
  await nextTick()
  if (!isCurrentPage() || id !== activationId || summaryLoading.value) { return }
  focusRetryResult(summarySection.value?.trigger, summaryError.value)
}

// 重新排版、翻页与失败重试会再次请求列表，只有用户提交筛选时才读取输入框。
const submittedFilters = ref<StatisticsFilters>({})
const batch = computed(() => submittedFilters.value.batch)
const draftChanged = computed(() => JSON.stringify(buildFilters()) !== JSON.stringify(submittedFilters.value))
const loadedFilters = ref<StatisticsFilters>()
const canExport = computed(() => loadedFilters.value !== undefined && loadedFilters.value === submittedFilters.value
  && isCurrentPage() && !loading.value && !draftChanged.value)

function buildFilters(items = batch.value): StatisticsFilters {
  const params: StatisticsFilters = {}
  if (items) {
    params.batch = items
  }
  if (filters.keyword.trim()) {
    params.keyword = filters.keyword.trim()
  }
  if (filters.bah.trim()) {
    params.bah = filters.bah.trim()
  }
  if (filters.sjh.trim()) {
    params.sjh = filters.sjh.trim()
  }
  if (filters.type) {
    params.type = filters.type
  }
  if (filters.dateRange?.length === 2) {
    params.startDate = filters.dateRange[0]
    params.endDate = filters.dateRange[1]
  }
  return params
}

function loadArchiveList() {
  // 拒绝访问会清空摘要并停止尺寸观察，重试时一并恢复。
  return needsFullRefresh ? refreshActivePage() : fetchArchiveList()
}

async function retryArchiveList() {
  const retry = loadArchiveList()
  const id = activationId
  await retry
  await nextTick()
  if (!isCurrentPage() || id !== activationId || loading.value) { return }
  focusRetryResult(archiveShelfRef.value, listError.value)
}

async function fetchArchiveList() {
  if (!isCurrentPage()) { return }
  loadedFilters.value = undefined
  listObserved.value = false
  observedListTotal.value = null
  archiveListRequest?.abort()
  archiveListRequest = new AbortController()
  const { signal } = archiveListRequest
  const current = () => isCurrentPage() && !signal.aborted
  loading.value = true
  error.value = ''
  try {
    const submitted = submittedFilters.value
    const res = await getStatisticsList({
      ...submitted,
      page: currentPage.value,
      size: pageSize.value,
      sortBy: currentSort.value.prop,
      sortOrder: currentSort.value.order,
    }, signal)
    if (!current()) {
      return
    }
    const payload = res.data
    if (!payload || !hasRecordRows(payload.list)) { throw new Error('未取得有效登记列表') }
    observedListTotal.value = isObservedCount(payload.total) ? payload.total : null
    listData.value = {
      total: observedListTotal.value ?? 0,
      size: Number(payload.size || pageSize.value),
      totalPages: Number(payload.totalPages || 0),
      page: Number(payload.page || currentPage.value),
      list: payload.list,
    }
    listObserved.value = true
    loadedFilters.value = submitted
  }
  catch (err: unknown) {
    if (!current()) {
      return
    }
    if (isSessionAccessDenied(err)) { denyStatistics(); return }
    const msg = err instanceof Error ? err.message : '病案明细加载失败'
    error.value = msg
    ElMessage.error(error.value)
    listData.value = { total: 0, size: pageSize.value, totalPages: 0, page: 1, list: [] }
  }
  finally {
    if (current()) {
      loading.value = false
    }
  }
}

function restartList() {
  currentPage.value = 1
  void loadArchiveList()
}

function handleSearch() {
  if (!isCurrentPage()) { return }
  submittedFilters.value = buildFilters()
  restartList()
}

function applyBatch(items: StatisticsBatchItem[]) {
  if (!isCurrentPage()) { return }
  submittedFilters.value = buildFilters(items)
  restartList()
}

function clearBatch() {
  if (!isCurrentPage()) { return }
  // 单独移除批次时保留已提交的其他条件，不提交输入框中的草稿。
  const remaining = { ...submittedFilters.value }
  delete remaining.batch
  submittedFilters.value = remaining
  restartList()
}

function resetSearch() {
  submittedFilters.value = {}
  filters.keyword = ''
  filters.bah = ''
  filters.sjh = ''
  filters.type = ''
  filters.dateRange = []
  sortKey.value = 'date-desc'
  restartList()
}

function updateArchivePageSize(containerWidth: number, reload = true) {
  const nextPageSize = archiveDisplayMode.value === 'list' && manualListSize.value !== undefined ? manualListSize.value : getArchivePageSize(containerWidth)
  if (nextPageSize === pageSize.value) {
    return
  }

  pageSize.value = nextPageSize
  currentPage.value = 1
  if (reload) {
    loadArchiveList()
  }
}

function handleArchiveShelfResize() {
  if (!isCurrentPage()) { return }
  updateArchivePageSize(archiveShelfRef.value?.clientWidth ?? 0)
}

function handleListSizeChange(size: number) {
  if (archiveDisplayMode.value !== 'list' || !archivePageSizes.value.includes(size)) { return }
  manualListSize.value = size
  pageSize.value = size
  currentPage.value = 1
  void loadArchiveList()
}
function handleArchivePageChange() {
  if (!loading.value) { void loadArchiveList() }
}
watch(archiveDisplayMode, () => {
  if (!isCurrentPage()) { return }
  updateArchivePageSize(archiveShelfRef.value?.clientWidth ?? 0)
})
function startArchiveResizeObserver() {
  if (!isCurrentPage()) { return }
  stopArchiveResizeObserver()
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(handleArchiveShelfResize)
    if (archiveShelfRef.value) {
      resizeObserver.observe(archiveShelfRef.value)
    }
  }
  else {
    window.addEventListener('resize', handleArchiveShelfResize)
  }

  handleArchiveShelfResize()
}

function openArchive(item: ArchiveItem) {
  if (!isCurrentPage()) { return }
  const { bah, sjh, validationMessage } = resolveArchiveLookup(item?.bah, item?.sjh)
  if (validationMessage) {
    ElMessage.warning(validationMessage)
    return
  }
  router.push({
    path: '/archive/embed',
    query: {
      from: 'statistics-detail',
      bah: bah || undefined,
      cid: item.cid || '',
      // 不带 type：影像档案袋的 type 参数是页面类型（btype，0～15），
      // 而这里的 item.type 是病案级类型（住院病案），传过去会被误当成
      // 「只看第 N 类页面」。档案袋默认展示全部类型。
      date: item.date || '',
      pages: String(item.pages ?? ''),
      openerNo: item.openerNo || '',
      sjh: sjh || '',
    },
  })
}

function handleArchiveAction(action: string, item: ArchiveItem) {
  if (action === 'view') {
    openArchive(item)
  }
}

async function handleExportCsv() {
  const params = loadedFilters.value
  if (!isCurrentPage() || !params || !canExport.value || exportLoading.value) { return }
  const requestId = ++exportRequestId
  const ownsExport = () => isCurrentPage() && requestId === exportRequestId && params === loadedFilters.value
  exportLoading.value = true
  try {
    const response = await exportStatisticsCsv(params)
    if (!ownsExport() || !canExport.value) { return }
    const blob = response instanceof Blob ? response : response.data
    if (!(blob instanceof Blob)) {
      throw new TypeError('导出接口未返回有效文件')
    }
    downloadBlob(blob, `statistics-${Date.now()}.csv`)
    ElMessage.success('导出成功')
  }
  catch (error: unknown) {
    if (!ownsExport()) { return }
    if (isSessionAccessDenied(error)) { denyStatistics(); return }
    if (!canExport.value) { return }
    ElMessage.error(`导出失败：${getRequestErrorMessage(error)}`)
  }
  finally {
    if (requestId === exportRequestId) { exportLoading.value = false }
  }
}

function stopArchiveResizeObserver() {
  resizeObserver?.disconnect()
  resizeObserver = null
  window.removeEventListener('resize', handleArchiveShelfResize)
}

function invalidateRequests() {
  batchOpen.value = false
  activationId++
  archiveListRequest?.abort()
  summaryRequest?.abort()
  exportRequestId++
  loading.value = false
  exportLoading.value = false
  error.value = ''
  summaryObserved.value = false
  summaryLoading.value = false
  summaryFailed.value = false
  loadedFilters.value = undefined
  listObserved.value = false
  observedListTotal.value = null
  summaryData.value = { byType: [], total: {} }
  listData.value = { total: 0, size: pageSize.value, totalPages: 0, page: currentPage.value, list: [] }
  stopArchiveResizeObserver()
}

async function refreshActivePage() {
  if (!isCurrentPage()) { return }
  needsFullRefresh = false
  const id = ++activationId
  updateArchivePageSize(archiveShelfRef.value?.clientWidth ?? 0, false)
  await Promise.all([loadSummary(), fetchArchiveList()])
  if (isCurrentPage() && id === activationId) { startArchiveResizeObserver() }
}

function activatePage() {
  if (isPageActive) { return }
  isPageActive = true
  void refreshActivePage()
}

function deactivatePage() {
  if (!isPageActive) { return }
  isPageActive = false
  invalidateRequests()
}

function clearStatistics() {
  invalidateRequests()
  submittedFilters.value = {}
  filters.keyword = ''
  filters.bah = ''
  filters.sjh = ''
  filters.type = ''
  filters.dateRange = []
  currentPage.value = 1
  sortKey.value = 'date-desc'
}

function denyStatistics() {
  clearStatistics()
  needsFullRefresh = true
  error.value = '统计访问权限已失效，请重新确认权限后重试'
}

watch(canRead, (allowed) => {
  if (allowed) { void refreshActivePage(); return }
  clearStatistics()
}, { flush: 'sync' })
onMounted(activatePage)
onActivated(activatePage)
onDeactivated(deactivatePage)
onBeforeUnmount(deactivatePage)
</script>

<template>
  <MrrPageShell class="statistics-detail-page">
    <MrrPageHeader
      title="统计明细"
      description="统一查看患者、住院、归档与扫描信息，支持筛选、排序、影像查看和整袋下载。"
    >
      <template #badge>
        <MrrSummaryDialog
          ref="summarySection" title="统计明细概览" description="筛选数据对应已提交的查询，全库数据不随筛选变化。"
          :busy="summaryLoading || loading" :message="summaryFailed ? '全库统计暂不可用，请关闭后重试。' : error ? '明细加载失败，当前筛选和本页数据不可用。' : ''"
        >
          <MrrMetricCard v-for="item in summaryCards" :key="item.label" v-bind="item" />
          <template #note>
病案号按旧编号去重，不等于住院次数。登记页数不代表实际影像页数，缺少页数时本页合计显示未知。
</template>
        </MrrSummaryDialog>
      </template>
    </MrrPageHeader>

    <AppError v-if="summaryFailed" ref="summaryError" size="compact" message="全库统计和病案类型暂不可用，仍可查询明细。" retry-text="重试加载统计概况" @retry="retrySummary" />

    <section class="content-layout">
      <MrrDataTablePanel title="档案列表" :loading="loading" :result-key="listData.list">
        <template v-if="batch" #title-suffix>
          <el-button text type="primary" aria-label="清除批量查询" title="清除批量查询" @click="clearBatch">
            批量筛选 {{ batch.length }} 项
            <el-icon><X /></el-icon>
          </el-button>
        </template>
        <template #actions>
          <el-segmented v-model="archiveDisplayMode" aria-label="档案展示方式" size="small" :options="[{ label: '档案袋', value: 'folder' }, { label: '列表', value: 'list' }]" />
        </template>

        <template #filters>
          <MrrFilterBar class="archive-filters" embedded :tight-below="1052" :draft-changed="draftChanged" :focus-ring="false" :advanced-count="advancedCount">
            <el-input v-model="filters.keyword" class="filter-keyword mrr-filter-field--keyword" clearable aria-label="综合筛选" placeholder="姓名、ID、科室"
              @keyup.enter="handleSearch">
              <template #prefix>
                <FaIcon name="i-lucide:search" aria-hidden="true" />
              </template>
            </el-input>
            <!-- 标签说明这是什么条件，placeholder 只补充格式或示例（DESIGN.md §4.3）。 -->
            <el-select id="detail-filter-type" v-model="filters.type" class="filter-type mrr-single-select" clearable placeholder="" aria-label="病案类型" @change="handleSearch">
              <template #prefix>
                <label for="detail-filter-type" class="mrr-filter-prefix">病案类型</label>
              </template>
              <el-option v-for="item in typeOptions" :key="item" :label="item" :value="item" />
            </el-select>
            <el-input id="detail-filter-bah" v-model="filters.bah" class="filter-bah mrr-filter-field--code" clearable aria-label="病案号" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="detail-filter-bah" class="mrr-filter-prefix">病案号</label>
              </template>
            </el-input>
            <el-input id="detail-filter-sjh" v-model="filters.sjh" class="filter-sjh mrr-filter-field--code" clearable aria-label="上架号" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="detail-filter-sjh" class="mrr-filter-prefix">上架号</label>
              </template>
            </el-input>
            <!--
              日期范围与排序收进折叠区：主行留综合搜索、病案类型与两个常用编号。
              折叠区不清值、不提交；计数只提示填了几项。
            -->
            <template #advanced>
              <MrrFilterDateRange v-model="filters.dateRange" label="归档日期" class="filter-date" />
              <el-select id="detail-filter-sort" v-model="sortKey" class="filter-sort mrr-single-select" aria-label="排序方式" @change="restartList">
                <template #prefix>
                  <label for="detail-filter-sort" class="mrr-filter-prefix">排序</label>
                </template>
                <el-option v-for="item in sortOptions" :key="item.key" :label="item.label" :value="item.key" />
              </el-select>
            </template>
            <template #actions>
              <MrrFilterActionButton action="search" :pending="loading" :busy="loading" @click="handleSearch">
                查询
              </MrrFilterActionButton>
              <MrrFilterActionButton action="reset" :pending="loading" :busy="loading" @click="resetSearch">
                重置
              </MrrFilterActionButton>
            </template>
            <template #business>
              <el-button type="primary" plain :icon="ListFilter" :disabled="!canRead" @click="batchOpen = true">
                批量查询
              </el-button>
              <el-button type="success" plain :icon="Download" :loading="exportLoading" :disabled="!canExport" :title="canExport ? '导出当前筛选结果' : '查询当前筛选条件后可导出'" @click="handleExportCsv">
                导出 CSV
              </el-button>
            </template>
          </MrrFilterBar>
        </template>

        <div ref="archiveShelfRef" class="archive-shelf mrr-focus-surface" role="region" aria-label="档案查询结果" tabindex="-1">
        <AppLoading v-if="loading" type="table" :rows="8" />
        <AppError v-else-if="error" ref="listError" :message="error" @retry="retryArchiveList" />
        <AppEmpty v-else-if="!listData.list.length" :description="Object.keys(submittedFilters).length ? '没有符合查询条件的统计明细' : '暂无统计明细'" />
        <div v-else-if="archiveDisplayMode === 'folder'" class="archive-grid">
          <article v-for="(item, index) in listData.list" :key="archiveKey(item, index)" class="archive-folder-card"
            :data-department-name="normalizeText(item.inpatientDepartment)">
            <div class="folder-card-body">
              <header class="folder-top">
                <span class="folder-tab">#{{ tableIndex(index) }}</span>
                <h3 class="folder-name">
                  {{ normalizeText(item.patientName) === '-' ? '姓名未提供' : normalizeText(item.patientName) }}
                </h3>
                <p class="folder-page-count">
                  <span>{{ formatObservedCount(item.pages) }} 页</span>
                </p>
              </header>

              <dl class="folder-codes">
                <div class="folder-code">
                  <dt>病案号</dt>
                  <dd>
                    <span class="folder-code-value">{{ padTo8Digits(item.bah) }}</span>
                    <button type="button" class="folder-copy" :aria-label="`复制病案号 ${padTo8Digits(item.bah)}`" title="复制病案号"
                      @click.stop="copyCode(padTo8Digits(item.bah), '病案号', item.bah)">
                      <FaIcon name="i-lucide:copy" />
                    </button>
                  </dd>
                </div>
                <div class="folder-code">
                  <dt>上架号</dt>
                  <dd>
                    <span class="folder-code-value">{{ padTo8Digits(item.sjh) }}</span>
                    <button type="button" class="folder-copy" :aria-label="`复制上架号 ${padTo8Digits(item.sjh)}`" title="复制上架号"
                      @click.stop="copyCode(padTo8Digits(item.sjh), '上架号', item.sjh)">
                      <FaIcon name="i-lucide:copy" />
                    </button>
                  </dd>
                </div>
              </dl>

              <footer class="folder-footer">
                <p class="folder-meta">
                  <span v-if="normalizeText(item.inpatientDepartment) === '-' && formatDate(item.dischargeDate) === '-'">科室、出院日期未提供</span>
                  <template v-else>
                    <span class="folder-department" :title="normalizeText(item.inpatientDepartment) === '-' ? '科室未提供' : normalizeText(item.inpatientDepartment)">{{ normalizeText(item.inpatientDepartment) === '-' ? '科室未提供' : normalizeText(item.inpatientDepartment) }}</span>
                    <span class="folder-meta-sep" aria-hidden="true">·</span>
                    <span class="folder-discharge">出院 <time class="folder-date">{{ formatDate(item.dischargeDate) }}</time></span>
                  </template>
                </p>
                <el-button class="folder-action" text circle type="primary" aria-label="查看影像" @click.stop="openArchive(item)">
                  <FaIcon name="i-lucide:arrow-right" class="folder-action-icon" aria-hidden="true" />
                </el-button>
              </footer>
            </div>
          </article>
        </div>
        <div v-else class="archive-list-wrap">
          <el-table :data="listData.list" class="archive-list" row-key="id" stripe>
            <el-table-column v-bind="tableSequenceColumn(pageRowOffset(listData.page, listData.size), listData.list.length)" />
            <el-table-column prop="patientName" label="患者姓名" min-width="112" show-overflow-tooltip>
              <template #default="{ row }">
                {{ normalizeText(row.patientName) }}
              </template>
            </el-table-column>
            <el-table-column prop="patientId" label="患者 ID" min-width="116" show-overflow-tooltip>
              <template #default="{ row }">
                {{ normalizeText(row.patientId) }}
              </template>
            </el-table-column>
            <el-table-column label="病案号" min-width="120">
              <template #default="{ row }">
                <strong class="archive-bah">{{ padTo8Digits(row.bah) }}</strong>
              </template>
            </el-table-column>
            <el-table-column label="住院科室" min-width="110">
              <template #default="{ row }">
                {{ normalizeText(row.inpatientDepartment) }}
              </template>
            </el-table-column>
            <el-table-column label="出院日期" min-width="110">
              <template #default="{ row }">
                {{ formatDate(row.dischargeDate) }}
              </template>
            </el-table-column>
            <el-table-column label="病案类型" min-width="132" class-name="mrr-table-status-column">
              <template #default="{ row }">
                <el-tag size="small" type="info">
                  {{ normalizeText(row.type) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="归档日期" min-width="110">
              <template #default="{ row }">
                {{ formatDate(row.date) }}
              </template>
            </el-table-column>
            <el-table-column label="扫描设备" min-width="100">
              <template #default="{ row }">
                {{ normalizeText(row.cid) }}
              </template>
            </el-table-column>
            <el-table-column label="上架号" min-width="110">
              <template #default="{ row }">
                {{ padTo8Digits(row.sjh) }}
              </template>
            </el-table-column>
            <el-table-column label="登记页数" width="84" align="right">
              <template #default="{ row }">
                {{ formatObservedCount(row.pages) }} 页
              </template>
            </el-table-column>
            <el-table-column label="负责人" min-width="100">
              <template #default="{ row }">
                {{ normalizeText(row.openerNo) }}
              </template>
            </el-table-column>
            <el-table-column
              label="操作"
              :width="archiveActionColumnWidth"
              fixed="right"
              align="center"
            >
              <template #default="{ row }">
                <MrrTableActions
                  :actions="archiveActions"
                  :max-inline="archiveMaxInlineActions"
                  @select="handleArchiveAction($event, row)"
                />
              </template>
            </el-table-column>
          </el-table>
        </div>
</div>
        <!-- 失败时不能把临时的零条数交给分页器，否则它会把失败页自动改回第一页。 -->
        <template v-if="!error && listData.total > 0" #pagination>
          <el-pagination v-model:current-page="currentPage" v-page-size-label :page-size="pageSize" :page-sizes="archivePageSizes" :total="listData.total"
            :pager-count="compactPagination ? 5 : 7" :disabled="loading"
            :layout="paginationLayout" @update:page-size="handleListSizeChange" @current-change="handleArchivePageChange" />
        </template>
      </MrrDataTablePanel>
    </section>
    <StatisticsBatchDialog v-model="batchOpen" :batch="batch" @apply="applyBatch" />
  </MrrPageShell>
</template>

<style scoped>
.archive-filters :deep(.filter-sort) {
  flex: 0 1 196px;
  grid-column: 1 / -1;
  width: 196px;
}

.archive-filters.mrr-filter-bar--narrow :deep(.filter-type) {
  grid-column: 1 / -1;
  width: 100%;
}

/* 手机双列过窄时让八位编号和清空按钮独占一行。 */
@media (max-width: 389px) {
  .archive-filters.mrr-filter-bar--narrow :deep(.mrr-filter-field--code) {
    grid-column: 1 / -1;
  }
}

.archive-filters:not(.mrr-filter-bar--narrow) :deep(.filter-keyword) {
  flex-basis: 128px;
}

.archive-filters:not(.mrr-filter-bar--narrow) :deep(.filter-type),
.archive-filters:not(.mrr-filter-bar--narrow) :deep(.mrr-filter-field--code) {
  flex: 1 1 148px;
  max-width: 160px;
}

.archive-filters:not(.mrr-filter-bar--narrow) :deep(.filter-type) {
  flex-basis: 144px;
}

/* 在有常驻滚动条的桌面上给整组按钮预留宽度。 */
.archive-filters.mrr-filter-bar--tight :deep(.filter-type),
.archive-filters.mrr-filter-bar--tight :deep(.mrr-filter-field--code) {
  flex-basis: 136px;
}

.content-layout,
.archive-shelf {
  display: grid;
  gap: var(--mrr-space-4);
}

.archive-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 300px), 1fr));
  gap: var(--mrr-space-3);
}

.archive-list-wrap,
.archive-shelf,
.content-layout {
  min-width: 0;
}

.archive-bah {
  color: var(--text-primary);
}

:deep(.el-table__row) {
  cursor: pointer;
}

/* 让科室色签承载顺序号，不另占一行，也不把卡面伪装成按钮。 */
.archive-folder-card {
  --folder-accent: var(--color-primary);

  display: grid;
  min-width: 0;
}

.folder-card-body {
  position: relative;
  display: grid;
  grid-template-rows: auto 1fr auto;
  gap: var(--mrr-space-3);
  min-width: 0;
  padding: var(--mrr-space-3) var(--mrr-card-inset);
  overflow: hidden;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  isolation: isolate;
}

/* 科室色只留一层很淡的卡面底色，不再用高饱和色条抢标题的注意力。 */
.folder-card-body::before {
  position: absolute;
  inset: 0;
  z-index: -1;
  pointer-events: none;
  content: "";
  background: var(--folder-accent);
  opacity: 0.05;
}

/* 暗色卡面更深，略抬底色浓度才能在低对比下保留科室区分。 */
.dark .folder-card-body::before {
  opacity: 0.09;
}

.folder-top,
.folder-footer {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.folder-top {
  gap: var(--mrr-space-1) var(--mrr-space-2);
  align-items: baseline;
}

/* 序号只作定位提示：次要文字色、无底色与色条，不与患者姓名争主次。 */
.folder-tab {
  flex: none;
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.folder-name {
  flex: 1 1 5em;
  min-width: 0;
  margin: 0;
  font-size: var(--mrr-font-size-lg);
  font-weight: var(--mrr-font-weight-heading);
  line-height: 1.4;
  color: var(--text-primary);
  overflow-wrap: anywhere;
}

.folder-meta {
  display: flex;
  flex: 1 1 auto;
  flex-wrap: nowrap;
  gap: var(--mrr-space-2);
  align-items: baseline;
  min-width: 0;
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.5;
  color: var(--text-secondary);
  white-space: nowrap;
}

.folder-department {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  font-weight: 500;
  color: var(--text-primary);
}

.folder-meta-sep {
  flex: none;
  color: var(--mrr-border-strong);
}

.folder-discharge {
  flex: none;
  font-size: var(--mrr-font-size-xs);
  white-space: nowrap;
}

.folder-date {
  font-variant-numeric: tabular-nums;
}

.folder-codes {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 112px), 1fr));
  gap: var(--mrr-space-2);
  align-content: start;
  padding-block: var(--mrr-space-2);
  margin: 0;
  border-block: 1px solid var(--mrr-shell-divider);
}

.folder-code {
  display: grid;
  gap: var(--mrr-space-1);
  min-width: 0;
}

.folder-code dt {
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.folder-code dd {
  display: flex;
  gap: var(--mrr-space-1);
  align-items: center;
  min-width: 0;
  margin: 0;
}

.folder-code-value {
  min-width: 0;
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-md);
  font-weight: 400;
  font-variant-numeric: tabular-nums;
  color: var(--text-primary);
  overflow-wrap: anywhere;
}

.folder-copy {
  display: inline-grid;
  flex: none;
  place-items: center;
  width: 24px;
  height: 24px;
  padding: 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--text-secondary);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-sm);
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

/* Preserve the reserved button slot; touch and keyboard users retain access. */
@media (hover: hover) and (pointer: fine) {
  .folder-copy {
    pointer-events: none;
    opacity: 0;
  }

  .folder-code:hover .folder-copy,
  .folder-code:focus-within .folder-copy {
    pointer-events: auto;
    opacity: 1;
  }
}

.folder-copy:hover {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-muted);
}

.folder-action:focus-visible,
.folder-copy:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}

.folder-page-count {
  flex: none;
  min-width: 0;
  margin: 0 0 0 auto;
  font-size: var(--mrr-font-size-sm);
  font-weight: 400;
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  white-space: nowrap;
}

.folder-footer {
  row-gap: var(--mrr-space-1);
}

.folder-action {
  flex: none;
  margin-left: auto;
}

.folder-action-icon {
  width: 16px;
  height: 16px;
}

/* 极窄卡片将科室和出院日期上下排列，右侧操作不随科室名长度换行。 */
@media (max-width: 389px) {
  .folder-footer {
    flex-wrap: nowrap;
  }

  .folder-meta {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 0;
    white-space: normal;
  }

  .folder-meta-sep {
    display: none;
  }
}

@media (max-width: 480px) {
  .archive-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
