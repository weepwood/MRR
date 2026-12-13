<script setup lang="ts">
import type { MrrBarSeries, MrrLineSeries } from '@/types/chart'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  getStatisticsDateSummary,
  getStatisticsSummary,
} from '@/api/modules/statistics'
import AppError from '@/components/AppError/index.vue'
import { MrrChartCard, MrrDualAxisChart } from '@/components/charts'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'

defineOptions({ name: 'StatisticsPage' })

const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
let disposed = false
let overviewRequestId = 0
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

const overviewError = ref('')
const overviewLoading = ref(false)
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
function formatDate(dateStr?: string) {
  if (!dateStr) {
    return '无日期'
  }
  return dateStr.replace(/\//g, '-')
}

function formatNumber(value: number, maximumFractionDigits = 0) {
  return Number(value || 0).toLocaleString('zh-CN', { maximumFractionDigits })
}

async function loadOverview() {
  if (!isCurrentPage()) { return }
  const requestId = ++overviewRequestId
  const current = () => isCurrentPage() && requestId === overviewRequestId
  overviewError.value = ''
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
      overviewError.value = `加载统计概览失败：${message}`
    }
  }
  finally {
    if (current()) { overviewLoading.value = false }
  }
}

function invalidateRequests() {
  overviewRequestId++
  overviewLoading.value = false
  overviewError.value = ''
}

watch(canRead, (allowed) => {
  if (allowed) { void loadOverview(); return }
  invalidateRequests()
  summaryData.value = { total: {}, byType: [] }
  dateSummaryData.value = []
}, { flush: 'sync' })
onBeforeUnmount(() => { disposed = true; invalidateRequests() })
onMounted(loadOverview)
</script>

<template>
  <MrrPageShell class="statistics-page">
    <MrrPageHeader
      class="mrr-workspace-header"
      title="病案扫描数据统计"
      description="汇总病案扫描规模，查看每日扫描页数和记录数变化。"
    >
      <template #actions>
        <MrrWorkspaceSwitch workspace="scan" current="/statistics" />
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

    <AppError v-if="overviewError" :message="overviewError" @retry="loadOverview" />
    <MrrChartCard
      v-else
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
  </MrrPageShell>
</template>

<style scoped>
.statistics-range-metric :deep(.mrr-metric-card__value) {
  line-height: 1.4;
  white-space: pre-line;
}
</style>
