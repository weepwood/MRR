<script setup lang="ts">
import type { StatisticsRecord } from '@/api/types'
import type { MrrBarSeries, MrrLineSeries } from '@/types/chart'
import { ElMessage } from 'element-plus'
import {
  Download,
  RefreshCw as Refresh,
} from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  exportStatisticsCsv,
  getStatisticsDateSummary,
  getStatisticsList,
  getStatisticsSummary,
} from '@/api/modules/statistics'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import { MrrChartCard, MrrDualAxisChart } from '@/components/charts'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { compareArchiveTypeLabels } from '@/constants/archive-types'
import { useUserStore } from '@/store/modules/user'
import { rangePickerPopperOptions } from '@/ui/provider/picker-options'
import useAuth from '@/utils/composables/useAuth'
import { pageRowOffset, tableSequenceColumn } from '@/utils/table-sequence'

defineOptions({ name: 'StatisticsPage' })

const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
let disposed = false
let overviewRequestId = 0
let exportRequestId = 0
function isCurrentPage() { return !disposed && canRead.value }

interface SummaryData {
  total?: { totalRecords?: number, totalPages?: number }
  uniqueBAHCount?: number
  byType?: Array<{ type?: string, recordCount?: number, totalPages?: number }>
}

interface DateStatItem {
  date: string
  recordCount?: number
  totalPages?: number
  pages?: number
}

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

const overviewLoading = ref(false)
const listLoading = ref(false)
const listError = ref('')
const exportLoading = ref(false)
const summaryData = ref<SummaryData>({
  total: { totalRecords: undefined, totalPages: undefined },
  uniqueBAHCount: undefined,
  byType: [],
})
const dateSummaryData = ref<DateStatItem[]>([])

/* 空库/空时间范围内数值指标全零时收纳指标区，为图表让出首屏（N5）。 */
const hasMetricActivity = computed(() => [
  summaryData.value.total?.totalRecords,
  summaryData.value.total?.totalPages,
  summaryData.value.uniqueBAHCount,
].some(value => Number(value ?? 0) > 0))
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
// onMounted 的 refreshAll 即按恢复条件加载概览与明细；筛选变化时自动保存。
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
let listRequestId = 0
const loadedFilters = ref<StatisticsFilterParams>()
const canExportList = computed(() => {
  const loaded = loadedFilters.value
  const draft = buildStatisticsFilters()
  return Boolean(isCurrentPage() && !listLoading.value && loaded
    && loaded.keyword === draft.keyword && loaded.type === draft.type
    && loaded.startDate === draft.startDate && loaded.endDate === draft.endDate)
})

const sortedDateData = computed<DateStatItem[]>(() => {
  const valid = (dateSummaryData.value ?? []).filter(
    item => item && item.date && item.date.trim() !== '' && item.date !== 'NULL',
  )
  return [...valid].sort((left, right) => {
    const leftDate = new Date(left.date.replace(/\//g, '-'))
    const rightDate = new Date(right.date.replace(/\//g, '-'))
    return leftDate.getTime() - rightDate.getTime()
  })
})

const dateRange = computed(() => {
  if (!sortedDateData.value.length) {
    return { start: '-', end: '-' }
  }
  return {
    start: formatDate(sortedDateData.value[0]?.date),
    end: formatDate(sortedDateData.value.at(-1)?.date),
  }
})

const trendCategories = computed(() => sortedDateData.value.map(item => formatDate(item.date)))
const trendBars = computed<MrrBarSeries[]>(() => [{
  name: '扫描页数',
  data: sortedDateData.value.map(item => Number(item.totalPages ?? item.pages ?? 0)),
}])
// 逐日数据不做平滑：样条在相邻两天骤降时会画出低于 0 或高于实际值的弧线，看起来像真实波动。
const trendLines = computed<MrrLineSeries[]>(() => [{
  name: '扫描记录数',
  data: sortedDateData.value.map(item => Number(item.recordCount ?? 0)),
  smooth: false,
}])

const trendRecordTotal = computed(() => sortedDateData.value.reduce(
  (total, item) => total + Number(item.recordCount ?? 0),
  0,
))
const trendPageTotal = computed(() => sortedDateData.value.reduce(
  (total, item) => total + Number(item.totalPages ?? item.pages ?? 0),
  0,
))
const averageDailyPages = computed(() => sortedDateData.value.length
  ? Math.round(trendPageTotal.value / sortedDateData.value.length)
  : 0)
const averageDailyRecords = computed(() => sortedDateData.value.length
  ? Math.round(trendRecordTotal.value / sortedDateData.value.length)
  : 0)
/* 峰值日按页数取，日期并列时取更早的一天，避免同值在不同刷新之间来回跳。 */
const peakPageDay = computed(() => {
  let peak: DateStatItem | undefined
  let peakPages = -1
  for (const item of sortedDateData.value) {
    const pages = Number(item.totalPages ?? item.pages ?? 0)
    if (pages > peakPages) {
      peak = item
      peakPages = pages
    }
  }
  return peak ? { date: formatDate(peak.date), pages: peakPages } : undefined
})
// type 是病案（档案袋）级类型（如「住院病案」「未扫描」），不是页面类型字典；
// 接口返回顺序不稳定，这里按名称排序并把「未扫描」压到最后。
const typeOptions = computed(() => Array.from(new Set(
  (summaryData.value.byType ?? [])
    .map(item => String(item.type || '').trim())
    .filter(Boolean),
)).sort(compareArchiveTypeLabels))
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

function formatDate(dateStr?: string) {
  if (!dateStr) {
    return '无日期'
  }
  return dateStr.replace(/\//g, '-')
}

function formatNumber(value: number, maximumFractionDigits = 0) {
  return Number(value || 0).toLocaleString('zh-CN', { maximumFractionDigits })
}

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

async function loadOverview() {
  if (!isCurrentPage()) { return }
  const requestId = ++overviewRequestId
  const current = () => isCurrentPage() && requestId === overviewRequestId
  overviewLoading.value = true
  try {
    const [summaryRes, dateRes] = await Promise.all([
      getStatisticsSummary(),
      getStatisticsDateSummary(),
    ])
    if (!current()) { return }
    summaryData.value = summaryRes.data ?? { byType: [], total: {} }
    dateSummaryData.value = Array.isArray(dateRes.data) ? dateRes.data : []
  }
  catch (error: unknown) {
    if (current()) {
      const message = error instanceof Error ? error.message : '未知错误'
      ElMessage.error(`加载统计概览失败：${message}`)
    }
  }
  finally {
    if (current()) { overviewLoading.value = false }
  }
}

async function loadStatisticsList() {
  if (!isCurrentPage()) { return }
  const requestId = ++listRequestId
  const current = () => isCurrentPage() && requestId === listRequestId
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
    })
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
  await Promise.all([loadOverview(), loadStatisticsList()])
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
  const current = () => isCurrentPage() && requestId === exportRequestId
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
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    const date = new Date().toISOString().slice(0, 10)
    link.href = url
    link.download = `statistics-${scope}-${date}.csv`
    try {
      document.body.appendChild(link)
      link.click()
    }
    finally {
      link.remove()
      window.setTimeout(() => URL.revokeObjectURL(url), 0)
    }
    ElMessage.success('表格导出成功')
  }
  catch (error: unknown) {
    if (current()) {
      const message = error instanceof Error ? error.message : '未知错误'
      ElMessage.error(`导出失败：${message}`)
    }
  }
  finally {
    if (current()) { exportLoading.value = false }
  }
}

function invalidateRequests() {
  overviewRequestId++
  listRequestId++
  exportRequestId++
  overviewLoading.value = false
  listLoading.value = false
  exportLoading.value = false
  loadedFilters.value = undefined
}

watch(canRead, (allowed) => {
  if (allowed) { void refreshAll(); return }
  invalidateRequests()
  filterCache.clear()
  summaryData.value = { total: {}, byType: [] }
  dateSummaryData.value = []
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
  <MrrPageShell class="statistics-page">
    <MrrPageHeader
      title="病案扫描数据统计"
      description="汇总病案扫描规模、每日变化与病案明细，在一个页面完成统计查看和数据检索。"
    >
      <template #actions>
        <el-button
          :icon="Refresh"
          :loading="overviewLoading || listLoading"
          @click="refreshAll"
        >
          刷新数据
        </el-button>
      </template>
    </MrrPageHeader>

    <section v-if="hasMetricActivity" class="mrr-metric-grid mrr-metric-grid--mobile-compact" aria-label="核心统计指标">
      <MrrMetricCard
        label="总记录数"
        icon="i-lucide:layout-grid"
        :value="formatNumber(summaryData.total?.totalRecords ?? 0)"
      />
      <MrrMetricCard
        label="总扫描页数"
        icon="i-lucide:ticket"
        :value="formatNumber(summaryData.total?.totalPages ?? 0)"
      />
      <MrrMetricCard
        label="扫描病案数"
        icon="i-lucide:file-text"
        :value="formatNumber(summaryData.uniqueBAHCount ?? 0)"
      />
      <MrrMetricCard
        label="统计时间范围"
        class="statistics-range-metric"
        icon="i-lucide:chart-no-axes-combined"
        compact-value
        :value="`${dateRange.start}\n至 ${dateRange.end}`"
      />
    </section>

    <MrrChartCard
      title="扫描趋势"
      description="柱形展示扫描页数，折线展示扫描记录数；默认展示最近 90 个有数据的统计日，可在图表内滚动鼠标滚轮调整时间范围"
      :loading="overviewLoading"
      :empty="!sortedDateData.length"
      empty-description="暂无扫描趋势数据"
    >
      <template #actions>
        <el-tag size="small" type="success">
          共 {{ sortedDateData.length }} 个统计日
        </el-tag>
      </template>
      <template #summary>
        <!--
          摘要只放顶部指标卡没有的信息：顶部是全库总量（总记录数 / 总扫描页数），
          这里按逐日数据给均值与峰值。两者口径不同（逐日数据不含无日期记录），
          同一屏重复同一个数字会让人分不清哪个才是准的，所以不再重复总量。
        -->
        <div class="mrr-stat-strip mrr-stat-strip--3" aria-label="已返回统计日的均值与峰值">
          <div class="mrr-stat-tile">
            <span class="mrr-stat-tile__label">统计日均页数</span>
            <strong class="mrr-stat-tile__value">{{ formatNumber(averageDailyPages) }}</strong>
          </div>
          <div class="mrr-stat-tile">
            <span class="mrr-stat-tile__label">统计日均记录数</span>
            <strong class="mrr-stat-tile__value">{{ formatNumber(averageDailyRecords) }}</strong>
          </div>
          <div class="mrr-stat-tile">
            <span class="mrr-stat-tile__label">页数峰值日</span>
            <strong class="mrr-stat-tile__value mrr-stat-tile__value--text">{{ peakPageDay ? peakPageDay.date : '—' }}</strong>
          </div>
        </div>
      </template>
      <MrrDualAxisChart
        :categories="trendCategories"
        :bars="trendBars"
        :lines="trendLines"
        :loading="overviewLoading"
        left-axis-name="扫描页数"
        right-axis-name="记录数"
        left-unit="页"
        right-unit="条"
        :initial-visible-count="90"
        :height="340"
      />
    </MrrChartCard>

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
.statistics-range-metric :deep(.mrr-metric-card__value) {
  line-height: 1.4;
  white-space: pre-line;
}

/*
 * 病案类型下拉带常驻标签（4 字）后，默认 144px 会把值压到只剩一两个字。这里取
 * 172px，标签与「住院病案」这类值都能完整显示。同一行的搜索框是 flex: 1，
 * 加宽后由它吸收差额，不会把查询按钮挤到第二行。
 */
.list-search-bar :deep(.search-type) {
  flex: 0 1 172px;
  width: 172px;
}

/*
 * 页面壳层与页头由 MrrPageShell / MrrPageHeader 统一提供；底部留白交给布局工作区。
 * 明细列表使用 MrrDataTablePanel + MrrFilterBar（与用户、记录等列表页同一结构）：
 * 此前自写的灰底搜索条、居中分页与 15px 卡头，与其他列表页的留白、对齐和分页位置都不一致。
 */
</style>
