<script setup lang="ts">
import type { TableInstance } from 'element-plus'
import type { StatisticsRecord } from '@/api/types'
import { ElMessage } from 'element-plus'
import {
  Download,
} from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  exportStatisticsCsv,
  getStatisticsList,
  getTypeStatistics,
} from '@/api/modules/statistics'
import { requirePageResult } from '@/api/page-result'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { focusRetryResult } from '@/components/AppError/focus'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import TablePagination from '@/components/MrrDataTablePanel/TablePagination.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterDateRange from '@/components/MrrFilterBar/FilterDateRange.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useDesktopTableViewport } from '@/composables/useDesktopTableViewport'
import { useLatestQuery } from '@/composables/useLatestQuery'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { compareArchiveTypeLabels } from '@/constants/archive-types'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { pageRowOffset, tableSequenceColumn } from '@/utils/table-sequence'

defineOptions({ name: 'StatisticsArchiveDataPage' })

const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
let disposed = false
let exportRequestId = 0
function isCurrentPage() { return !disposed && canRead.value && userStore.sharedSessionIsCurrent() }

interface StatisticsListResult {
  total: number
  size: number
  totalPages: number
  page: number
  list: StatisticsRecord[]
}

interface StatisticsFilterParams {
  keyword?: string
  type?: string
  startDate?: string
  endDate?: string
}

const typesQuery = useLatestQuery(isCurrentPage)
const listQuery = useLatestQuery(isCurrentPage)
const listLoading = listQuery.loading
const listError = ref('')
const listPanel = ref<InstanceType<typeof MrrDataTablePanel>>()
const listTable = ref<TableInstance>()
const listFailure = ref<InstanceType<typeof AppError>>()
const typeFailure = ref<InstanceType<typeof AppError>>()
const exportLoading = ref(false)
const typesFailed = ref(false)
const archiveTypes = ref<string[]>([])
const statisticsListData = ref<StatisticsListResult>({
  total: 0,
  size: 100,
  totalPages: 0,
  page: 1,
  list: [],
})

const tableViewport = useDesktopTableViewport(listTable, () => statisticsListData.value.list)
const currentPage = ref(1)
const pageSize = ref(100)
const listSearchKeyword = ref('')
const listSearchType = ref('')
const listSearchDateRange = ref<string[] | null>([])
interface ListSort { prop: string, order: 'ascending' | 'descending' }
const tableSort = ref<ListSort>({ prop: 'date', order: 'descending' })

// KeepAlive 瘦身：本页不再缓存组件实例（routes meta.cache: false），只保存筛选状态。
// setup 阶段读回上次的明细筛选（关键词/类型/日期范围/每页条数/排序），
// onMounted 的 refreshAll 即按恢复条件加载类型与明细；筛选变化时自动保存。
interface StatisticsFilterSnapshot {
  keyword: string
  type: string
  dateRange: string[] | null
  pageSize: number
  sort: ListSort
  submitted: StatisticsFilterParams
}
const filterCache = useListFilterCache<StatisticsFilterSnapshot>('statistics')
const cachedFilters = canRead.value ? filterCache.restore() : undefined
if (cachedFilters) {
  listSearchKeyword.value = cachedFilters.keyword ?? ''
  listSearchType.value = cachedFilters.type ?? ''
  listSearchDateRange.value = cachedFilters.dateRange ? [...cachedFilters.dateRange] : []
  if (Number.isSafeInteger(cachedFilters.pageSize) && cachedFilters.pageSize > 0) {
    pageSize.value = cachedFilters.pageSize
  }
  if (cachedFilters.sort?.prop) {
    tableSort.value = { ...cachedFilters.sort }
  }
}
// 同一个内存快照分别记住输入内容和查询条件，返回页面不能自动提交草稿。
const submittedFilters = ref<StatisticsFilterParams>(cachedFilters?.submitted ?? {})
const draftChanged = computed(() => JSON.stringify(buildStatisticsFilters()) !== JSON.stringify(submittedFilters.value))
watch([listSearchKeyword, listSearchType, listSearchDateRange, pageSize, tableSort, submittedFilters], () => {
  if (!isCurrentPage()) { return }
  filterCache.save({
    keyword: listSearchKeyword.value,
    type: listSearchType.value,
    dateRange: listSearchDateRange.value ? [...listSearchDateRange.value] : null,
    pageSize: pageSize.value,
    sort: { ...tableSort.value },
    submitted: { ...submittedFilters.value },
  })
}, { deep: true })
const loadedFilters = ref<StatisticsFilterParams>()
const canExportList = computed(() => {
  const loaded = loadedFilters.value
  const draft = buildStatisticsFilters()
  return Boolean(isCurrentPage() && !listLoading.value && loaded
    && loaded.keyword === draft.keyword && loaded.type === draft.type
    && loaded.startDate === draft.startDate && loaded.endDate === draft.endDate)
})

// type 是病案（档案袋）级类型（如「住院病案」「未扫描」），不是页面类型字典；
// 接口返回顺序不稳定，这里按名称排序并把「未扫描」压到最后。
const typeOptions = computed(() => Array.from(new Set(archiveTypes.value)).sort(compareArchiveTypeLabels))

function loadTypes() {
  return typesQuery.run(({ signal }) => {
    typesFailed.value = false
    return getTypeStatistics(signal)
  }, ({ data }) => {
    if (!Array.isArray(data)) { throw new TypeError('未取得有效病案类型') }
    archiveTypes.value = data.map(item => String(item.type || '').trim()).filter(Boolean)
  }, { onError: () => { typesFailed.value = true } })
}

async function retryTypes() {
  await loadTypes()
  await nextTick()
  if (!isCurrentPage() || typesQuery.loading.value) { return }
  focusRetryResult(document.getElementById('statistics-list-type'), typeFailure.value)
}

const yearShortcuts = computed(() => {
  const currentYear = new Date().getFullYear()
  return Array.from({ length: 3 }, (_, index) => {
    const year = currentYear - index
    return {
      text: `${year} 年`,
      value: () => [new Date(year, 0, 1), new Date(year, 11, 31)],
    }
  })
})

function getBackendSortOrder(order: string) {
  return order === 'ascending' ? 'asc' : 'desc'
}

function buildStatisticsFilters(): StatisticsFilterParams {
  const params: StatisticsFilterParams = {}
  if (listSearchKeyword.value.trim()) {
    params.keyword = listSearchKeyword.value.trim()
  }
  if (listSearchType.value) {
    params.type = listSearchType.value
  }
  if (listSearchDateRange.value?.length === 2) {
    params.startDate = listSearchDateRange.value[0]
    params.endDate = listSearchDateRange.value[1]
  }
  return params
}

function loadStatisticsList(filters = buildStatisticsFilters()) {
  return listQuery.run(({ signal }) => {
    submittedFilters.value = filters
    loadedFilters.value = undefined
    listError.value = ''
    const { prop, order } = tableSort.value
    return getStatisticsList({
      page: currentPage.value,
      size: pageSize.value,
      sortBy: prop || 'date',
      sortOrder: getBackendSortOrder(order),
      ...filters,
    }, signal)
  }, (res) => {
    const raw = requirePageResult(res.data, '病案列表')
    statisticsListData.value = { ...raw, totalPages: raw.totalPages ?? 0 }
    loadedFilters.value = filters
  }, {
    onError(error) {
      if (isSessionAccessDenied(error)) { denyStatistics(); return }
      const message = error instanceof Error ? error.message : '未知错误'
      listError.value = `加载病案列表失败：${message}`
    },
  })
}

function reloadList() {
  return loadStatisticsList(submittedFilters.value)
}

async function retryList() {
  await reloadList()
  await nextTick()
  if (!isCurrentPage() || listLoading.value) { return }
  focusRetryResult(listPanel.value?.$el, listFailure.value)
}

async function refreshAll() {
  await Promise.all([loadTypes(), reloadList()])
}

function handleListSearch() {
  currentPage.value = 1
  loadStatisticsList()
}

function handleDateRangeChange() {
  handleListSearch()
}

function resetListSearch() {
  listSearchKeyword.value = ''
  listSearchType.value = ''
  listSearchDateRange.value = []
  currentPage.value = 1
  loadStatisticsList()
}

function handleListPageChange(page: number) {
  currentPage.value = page
  void reloadList()
}

function handleListSizeChange(size: number) {
  pageSize.value = size
  currentPage.value = 1
  void reloadList()
}

function handleSortChange({ prop, order }: { prop: string | null, order: ListSort['order'] | null }) {
  // 服务器默认按日期倒序。取消列排序时也让表头显示该顺序，由 sort-change 发起一次请求。
  if (!prop || !order) {
    listTable.value?.sort('date', 'descending')
    return
  }
  tableSort.value = { prop, order }
  currentPage.value = 1
  void reloadList()
}

async function handleExportTable() {
  const filters = loadedFilters.value
  if (!isCurrentPage() || !filters || !canExportList.value || exportLoading.value) {
    return
  }
  const year = filters.startDate?.slice(0, 4)
  const scope = year && filters.startDate === `${year}-01-01` && filters.endDate === `${year}-12-31` ? year : 'all'
  const requestId = ++exportRequestId
  const ownsExport = () => isCurrentPage() && requestId === exportRequestId && filters === loadedFilters.value
  exportLoading.value = true
  try {
    const response = await exportStatisticsCsv(filters)
    if (!ownsExport() || !canExportList.value) { return }
    const payload: unknown = response instanceof Blob ? response : response.data
    if (!(payload instanceof Blob)) {
      throw new TypeError('导出接口未返回有效文件')
    }

    const blob = payload.type
      ? payload
      : new Blob([payload], { type: 'text/csv;charset=utf-8;' })
    const date = new Date().toISOString().slice(0, 10)
    downloadBlob(blob, `statistics-${scope}-${date}.csv`)
    ElMessage.success('表格导出成功')
  }
  catch (error: unknown) {
    if (!ownsExport()) { return }
    if (isSessionAccessDenied(error)) { denyStatistics(); return }
    if (canExportList.value) {
      const message = error instanceof Error ? error.message : '未知错误'
      ElMessage.error(`导出失败：${message}`)
    }
  }
  finally {
    if (requestId === exportRequestId) { exportLoading.value = false }
  }
}

function invalidateRequests() {
  typesQuery.cancel()
  archiveTypes.value = []
  typesFailed.value = false
  listQuery.cancel()
  exportRequestId++
  exportLoading.value = false
  loadedFilters.value = undefined
}

function clearStatistics() {
  invalidateRequests()
  filterCache.clear()
  submittedFilters.value = {}
  statisticsListData.value = { total: 0, size: 100, totalPages: 0, page: 1, list: [] }
  listError.value = ''
  currentPage.value = 1
  pageSize.value = 100
  listSearchKeyword.value = ''
  listSearchType.value = ''
  listSearchDateRange.value = []
  tableSort.value = { prop: 'date', order: 'descending' }
}

function denyStatistics() {
  clearStatistics()
  listError.value = '统计访问权限已失效，请重新确认权限后重试'
}

watch(canRead, (allowed) => {
  if (allowed) { void refreshAll(); return }
  clearStatistics()
}, { flush: 'sync' })
onBeforeUnmount(() => { disposed = true; invalidateRequests() })
onMounted(refreshAll)
</script>

<template>
  <MrrPageShell class="statistics-archives-page">
    <MrrPageHeader
      title="病案数据"
      description="按病案类型和归档日期筛选，导出已查询的病案明细。"
    >
      <template #workspace>
        <MrrWorkspaceSwitch workspace="scan" current="/statistics-archives" />
      </template>
    </MrrPageHeader>

    <MrrDataTablePanel
      ref="listPanel"
      class="list-card mrr-focus-surface"
      role="region"
      aria-label="病案明细列表"
      tabindex="-1"
      title="病案明细列表"
      icon="i-lucide:file-text"
      :loading="listLoading && statisticsListData.list.length > 0"
      :result-key="statisticsListData.list"
    >
      <template #actions>
        <el-button
          type="success"
          plain
          :icon="Download"
          :loading="exportLoading"
          :disabled="!canExportList"
          :title="canExportList ? '导出当前筛选结果，单次最多 100,000 条' : '查询当前筛选条件后可导出'"
          @click="handleExportTable"
        >
          导出表格
        </el-button>
      </template>

      <template #filters>
        <AppError v-if="typesFailed" ref="typeFailure" size="compact" message="病案类型暂不可用，仍可按编号和日期查询。" retry-text="重试加载类型" @retry="retryTypes" />
        <MrrFilterBar class="list-search-bar" embedded :draft-changed="draftChanged" :focus-ring="false">
          <el-input
            v-model="listSearchKeyword"
            placeholder="病案号 / 上架号 / 操作员"
            clearable
            class="search-keyword mrr-filter-field--keyword"
            aria-label="病案明细关键词"
            @keyup.enter="handleListSearch"
          >
            <template #prefix>
              <FaIcon name="i-lucide:search" aria-hidden="true" />
            </template>
          </el-input>
          <!-- 下拉选中后 placeholder 就消失了，必须有常驻标签说明这是哪个条件（DESIGN.md §4.3）。 -->
          <el-select
            id="statistics-list-type"
            v-model="listSearchType"
            placeholder=""
            clearable
            class="search-type mrr-single-select"
            aria-label="病案类型"
            @change="handleListSearch"
          >
            <template #prefix>
              <label for="statistics-list-type" class="mrr-filter-prefix">病案类型</label>
            </template>
            <el-option label="全部" value="" />
            <el-option
              v-for="item in typeOptions"
              :key="item"
              :label="item"
              :value="item"
            />
          </el-select>
          <MrrFilterDateRange
            v-model="listSearchDateRange" label="归档日期" class="search-date"
            :shortcuts="yearShortcuts" @change="handleDateRangeChange"
          />
          <template #actions>
            <MrrFilterActionButton action="search" :pending="listLoading" :busy="listLoading" @click="handleListSearch">
              查询
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" :pending="listLoading" :busy="listLoading" @click="resetListSearch">
              重置
            </MrrFilterActionButton>
          </template>
        </MrrFilterBar>
      </template>

      <AppLoading v-if="listLoading && !statisticsListData.list.length" type="table" :rows="8" />
      <AppError v-else-if="listError" ref="listFailure" :message="listError" @retry="retryList" />
      <AppEmpty v-else-if="!statisticsListData.list.length" :description="Object.keys(submittedFilters).length ? '没有符合查询条件的病案明细' : '暂无病案明细数据'" />
      <!-- 读取失败保留排序，失去读取权限时一并清空表格内部状态。 -->
      <el-table
        v-if="canRead"
        v-show="!listError && statisticsListData.list.length > 0"
        ref="listTable"
        v-bind="tableViewport"
        :data="statisticsListData.list"
        :default-sort="tableSort"
        stripe
        empty-text="暂无病案明细数据"
        @sort-change="handleSortChange"
      >
        <el-table-column v-bind="tableSequenceColumn(pageRowOffset(statisticsListData.page, statisticsListData.size), statisticsListData.list.length)" />
        <el-table-column prop="bah" label="病案号" min-width="136" sortable="custom" show-overflow-tooltip />
        <el-table-column prop="sjh" label="上架号" min-width="136" show-overflow-tooltip />
        <el-table-column prop="date" label="日期" min-width="132" sortable="custom" show-overflow-tooltip />
        <el-table-column prop="type" label="病案类型" min-width="120" show-overflow-tooltip />
        <el-table-column prop="pages" label="页数" width="88" sortable="custom" />
        <el-table-column prop="openerNo" label="操作员" min-width="112" show-overflow-tooltip />
        <el-table-column prop="cid" label="设备 ID（CID）" min-width="150" show-overflow-tooltip />
      </el-table>

      <template v-if="!listError && statisticsListData.total > 0" #pagination>
        <TablePagination
          :page="currentPage"
          :size="pageSize"
          :total="statisticsListData.total"
          :sizes="[20, 50, 100, 200]"
          @page-change="handleListPageChange"
          @size-change="handleListSizeChange"
        />
      </template>
    </MrrDataTablePanel>
  </MrrPageShell>
</template>

<style scoped>
/*
 * 病案类型下拉带常驻标签（4 字）后，默认 144px 会把值压到只剩一两个字。这里取
 * 172px，标签与「住院病案」这类值都能完整显示。同一行的搜索框是 flex: 1，
 * 加宽后由它吸收差额，不会把查询按钮挤到第二行。
 */
.list-search-bar :deep(.search-type) {
  flex: 0 1 172px;
  width: 172px;
}

.list-search-bar.mrr-filter-bar--narrow :deep(.search-type) {
  grid-column: 1 / -1;
  width: 100%;
}
</style>
