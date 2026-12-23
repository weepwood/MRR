<script setup lang="ts">
import type { StatisticsRecord } from '@/api/types'
import { ElMessage } from 'element-plus'
import {
  Download,
} from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  exportStatisticsCsv,
  getStatisticsList,
  getTypeStatistics,
} from '@/api/modules/statistics'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { compareArchiveTypeLabels } from '@/constants/archive-types'
import { useUserStore } from '@/store/modules/user'
import { rangePickerPopperOptions } from '@/ui/provider/picker-options'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { pageRowOffset, tableSequenceColumn } from '@/utils/table-sequence'

defineOptions({ name: 'StatisticsArchiveDataPage' })

const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
let disposed = false
let typeRequest: AbortController | undefined
let exportRequestId = 0
function isCurrentPage() { return !disposed && canRead.value }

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

const listLoading = ref(false)
const listError = ref('')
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

const currentPage = ref(1)
const pageSize = ref(100)
const listSearchKeyword = ref('')
const listSearchType = ref('')
const listSearchDateRange = ref<string[] | null>([])
const tableSort = ref({ prop: 'date', order: 'descending' })

// KeepAlive 瘦身：本页不再缓存组件实例（routes meta.cache: false），只保存筛选状态。
// setup 阶段读回上次的明细筛选（关键词/类型/日期范围/每页条数/排序），
// onMounted 的 refreshAll 即按恢复条件加载类型与明细；筛选变化时自动保存。
interface StatisticsFilterSnapshot {
  keyword: string
  type: string
  dateRange: string[] | null
  pageSize: number
  sort: { prop: string, order: string }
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
watch([listSearchKeyword, listSearchType, listSearchDateRange, pageSize, tableSort], () => {
  if (!isCurrentPage()) { return }
  filterCache.save({
    keyword: listSearchKeyword.value,
    type: listSearchType.value,
    dateRange: listSearchDateRange.value ? [...listSearchDateRange.value] : null,
    pageSize: pageSize.value,
    sort: { ...tableSort.value },
  })
}, { deep: true })
let listRequest: AbortController | undefined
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

async function loadTypes() {
  if (!isCurrentPage()) { return }
  typesFailed.value = false
  typeRequest?.abort()
  typeRequest = new AbortController()
  const { signal } = typeRequest
  try {
    const { data } = await getTypeStatistics(signal)
    if (isCurrentPage() && !signal.aborted) {
      archiveTypes.value = (data ?? []).map(item => String(item.type || '').trim()).filter(Boolean)
    }
  }
  catch {
    if (isCurrentPage() && !signal.aborted) { typesFailed.value = true }
  }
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

async function loadStatisticsList() {
  if (!isCurrentPage()) { return }
  listRequest?.abort()
  listRequest = new AbortController()
  const { signal } = listRequest
  const current = () => isCurrentPage() && !signal.aborted
  const filters = buildStatisticsFilters()
  loadedFilters.value = undefined
  listLoading.value = true
  listError.value = ''
  try {
    const { prop, order } = tableSort.value
    const res = await getStatisticsList({
      page: currentPage.value,
      size: pageSize.value,
      sortBy: prop || 'date',
      sortOrder: getBackendSortOrder(order),
      ...filters,
    }, signal)
    if (!current()) {
      return
    }
    const raw = res.data ?? { list: [], total: 0, page: 1, size: 20 }
    statisticsListData.value = {
      ...raw,
      totalPages: raw.totalPages ?? 0,
      list: Array.isArray(raw.list)
        ? raw.list.filter((item): item is StatisticsRecord => item != null)
        : [],
    }
    loadedFilters.value = filters
  }
  catch (error: unknown) {
    if (current()) {
      const message = error instanceof Error ? error.message : '未知错误'
      listError.value = `加载病案列表失败：${message}`
    }
  }
  finally {
    if (current()) {
      listLoading.value = false
    }
  }
}

async function refreshAll() {
  await Promise.all([loadTypes(), loadStatisticsList()])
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

function handleListSizeChange() {
  currentPage.value = 1
  loadStatisticsList()
}

function handleSortChange({ prop, order }: { prop: string | null, order: string | null }) {
  tableSort.value = { prop: prop || 'date', order: order || 'descending' }
  loadStatisticsList()
}

async function handleExportTable() {
  const filters = loadedFilters.value
  if (!filters || !canExportList.value || exportLoading.value) {
    return
  }
  const year = filters.startDate?.slice(0, 4)
  const scope = year && filters.startDate === `${year}-01-01` && filters.endDate === `${year}-12-31` ? year : 'all'
  const requestId = ++exportRequestId
  const current = () => isCurrentPage() && requestId === exportRequestId && canExportList.value && filters === loadedFilters.value
  exportLoading.value = true
  try {
    const response = await exportStatisticsCsv(filters)
    if (!current()) { return }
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
    if (current()) {
      const message = error instanceof Error ? error.message : '未知错误'
      ElMessage.error(`导出失败：${message}`)
    }
  }
  finally {
    if (requestId === exportRequestId) { exportLoading.value = false }
  }
}

function invalidateRequests() {
  typeRequest?.abort()
  archiveTypes.value = []
  typesFailed.value = false
  listRequest?.abort()
  exportRequestId++
  listLoading.value = false
  exportLoading.value = false
  loadedFilters.value = undefined
}

watch(canRead, (allowed) => {
  if (allowed) { void refreshAll(); return }
  invalidateRequests()
  filterCache.clear()
  statisticsListData.value = { total: 0, size: 100, totalPages: 0, page: 1, list: [] }
  listError.value = ''
  currentPage.value = 1
  pageSize.value = 100
  listSearchKeyword.value = ''
  listSearchType.value = ''
  listSearchDateRange.value = []
  tableSort.value = { prop: 'date', order: 'descending' }
}, { flush: 'sync' })
onBeforeUnmount(() => { disposed = true; invalidateRequests() })
onMounted(refreshAll)
</script>

<template>
  <MrrPageShell class="statistics-archives-page">
    <MrrPageHeader
      class="mrr-workspace-header"
      title="病案数据"
      description="按病案类型和归档日期筛选，导出已查询的病案明细。"
    >
      <template #actions>
        <MrrWorkspaceSwitch workspace="scan" current="/statistics-archives" />
      </template>
    </MrrPageHeader>

    <MrrDataTablePanel
      class="list-card"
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
        <AppError v-if="typesFailed" size="compact" message="病案类型暂不可用，仍可按编号和日期查询。" retry-text="重试加载类型" @retry="loadTypes" />
        <MrrFilterBar class="list-search-bar" embedded :focus-ring="false">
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
          <el-date-picker
            v-model="listSearchDateRange"
            aria-label="归档日期范围"
            type="daterange"
            :popper-options="rangePickerPopperOptions"
            :shortcuts="yearShortcuts"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            value-format="YYYY-MM-DD"
            class="search-date mrr-filter-field--range"
            @change="handleDateRangeChange"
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
      <AppError v-else-if="listError" :message="listError" @retry="loadStatisticsList" />
      <AppEmpty v-else-if="!statisticsListData.list.length" description="暂无病案明细数据" />
      <!-- Keep the table mounted so sorting survives error/retry. -->
      <el-table
        v-show="!listError && statisticsListData.list.length > 0"
        :data="statisticsListData.list"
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

      <template v-if="!listError" #pagination>
        <el-pagination
          v-model:current-page="currentPage"
          v-model:page-size="pageSize"
          :total="statisticsListData.total ?? 0"
          :page-sizes="[20, 50, 100, 200]"
          layout="total, prev, pager, next, jumper, sizes"
          @current-change="loadStatisticsList"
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
</style>
