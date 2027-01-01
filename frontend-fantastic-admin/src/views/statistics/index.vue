<script setup lang="ts">
import type { MrrBarSeries, MrrLineSeries } from '@/types/chart'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import {
  getStatisticsDateSummary,
  getStatisticsSummary,
} from '@/api/modules/statistics'
import { focusRetryResult } from '@/components/AppError/focus'
import AppError from '@/components/AppError/index.vue'
import { MrrChartCard, MrrDualAxisChart } from '@/components/charts'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useLatestQuery } from '@/composables/useLatestQuery'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { formatObservedCount, isObservedCount } from '@/utils/display-format'

defineOptions({ name: 'StatisticsPage' })

const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
const overview = useLatestQuery(() => canRead.value)
const overviewLoading = overview.loading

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
].some(value => isObservedCount(value) && value > 0))

const trendCard = ref<InstanceType<typeof MrrChartCard>>()
const trendFailure = ref<InstanceType<typeof AppError>>()

// 同时接受历史斜杠日期。非法日历日期不能自动滚动到下个月。
function statisticsDay(value: unknown) {
  if (typeof value !== 'string') { return }
  const parts = /^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$/.exec(value.trim())
  if (!parts) { return }
  const day = `${parts[1]}-${parts[2].padStart(2, '0')}-${parts[3].padStart(2, '0')}`
  const date = new Date(day)
  if (Number.isFinite(date.getTime()) && date.toISOString().startsWith(day)) { return day }
}

const sortedDateData = computed(() => dateSummaryData.value.flatMap((item) => {
  const date = statisticsDay(item?.date)
  return date ? [{ ...item, date }] : []
}).sort((left, right) => left.date.localeCompare(right.date)))

const trendCategories = computed(() => sortedDateData.value.map(item => item.date))
const hasDays = computed(() => !overviewLoading.value && trendCategories.value.length > 0)
const trendWidth = useLayoutWidth(computed<HTMLElement | undefined>(() => trendCard.value?.$el))
const wideTrend = computed(() => hasDays.value && trendWidth.value >= 1360)
const dateRange = computed(() => {
  const days = trendCategories.value
  return days.length ? `${days[0]}\n至 ${days[days.length - 1]}` : '暂无有效日期'
})

// ECharts 用 '-' 留空。两个序列分别汇总，任一天缺测时不以零替代或缩小分母。
function chartCount(value: unknown) {
  return isObservedCount(value) ? value : '-'
}

function summarizeDays(counts: (number | '-')[]) {
  if (!counts.length) { return }
  let total = 0
  let peak = -1
  let peakIndex = -1
  for (const [index, count] of counts.entries()) {
    if (count === '-') { return }
    total += count
    // 按日期排序后，并列峰值取最早一天。
    if (count > peak) {
      peak = count
      peakIndex = index
    }
  }
  return { peakIndex, peakDay: trendCategories.value[peakIndex], average: Number.isSafeInteger(total) ? Math.round(total / counts.length) : undefined }
}

const pageCounts = computed(() => sortedDateData.value.map(item => chartCount(item.totalPages ?? item.pages)))
const recordCounts = computed(() => sortedDateData.value.map(item => chartCount(item.recordCount)))
const pageSummary = computed(() => summarizeDays(pageCounts.value))
const recordSummary = computed(() => summarizeDays(recordCounts.value))
const trendBars = computed<MrrBarSeries<number | '-'>[]>(() => [{
  name: '扫描页数',
  data: pageCounts.value,
  highlightIndex: pageSummary.value?.peakIndex,
}])
// 逐日数据不做平滑，避免曲线超出相邻两日实际值。
const trendLines = computed<MrrLineSeries[]>(() => [{
  name: '扫描记录数',
  data: recordCounts.value,
  smooth: false,
}])

function loadOverview() {
  return overview.run(({ signal }) => {
    overviewError.value = ''
    return Promise.all([getStatisticsSummary(signal), getStatisticsDateSummary(signal)])
  }, ([summaryRes, dateRes]) => {
    const summary = summaryRes.data
    if (!summary || typeof summary !== 'object' || Array.isArray(summary) || !Array.isArray(dateRes.data)) {
      throw new TypeError('未取得有效统计概览')
    }
    summaryData.value = summary
    dateSummaryData.value = dateRes.data
  }, {
    onError(error) {
      const message = error instanceof Error ? error.message : '未知错误'
      overviewError.value = `加载统计概览失败：${message}`
    },
  })
}

async function retryOverview() {
  await loadOverview()
  await nextTick()
  if (!canRead.value || overviewLoading.value) { return }
  focusRetryResult(trendCard.value?.$el, trendFailure.value)
}

watch(canRead, (allowed) => {
  if (allowed) { void loadOverview(); return }
  overview.cancel()
  overviewError.value = ''
  summaryData.value = { total: {}, byType: [] }
  dateSummaryData.value = []
}, { flush: 'sync' })
onMounted(loadOverview)
</script>

<template>
  <MrrPageShell class="statistics-page">
    <MrrPageHeader
      title="病案扫描统计"
      description="汇总病案扫描规模，查看每日扫描页数和记录数变化。"
    >
      <template #workspace>
        <MrrWorkspaceSwitch workspace="scan" current="/statistics" />
      </template>
    </MrrPageHeader>

    <section v-if="hasMetricActivity" class="mrr-metric-grid mrr-metric-grid--four mrr-metric-grid--mobile-compact" aria-label="核心统计指标">
      <MrrMetricCard
        label="总记录数"
        icon="i-lucide:layout-grid"
        :value="formatObservedCount(summaryData.total?.totalRecords)"
      />
      <MrrMetricCard
        label="总扫描页数"
        icon="i-lucide:ticket"
        :value="formatObservedCount(summaryData.total?.totalPages)"
      />
      <MrrMetricCard
        label="扫描病案数"
        icon="i-lucide:file-text"
        :value="formatObservedCount(summaryData.uniqueBAHCount)"
      />
      <MrrMetricCard
        label="统计时间范围"
        class="statistics-range-metric"
        icon="i-lucide:chart-no-axes-combined"
        compact-value
        :value="dateRange"
      />
    </section>

    <AppError v-if="overviewError" ref="trendFailure" :message="overviewError" @retry="retryOverview" />
    <MrrChartCard
      v-else
      ref="trendCard"
      class="mrr-focus-surface"
      :class="{ 'statistics-trend--wide': wideTrend }"
      role="region"
      aria-label="扫描趋势"
      tabindex="-1"
      title="扫描趋势"
      description="柱形展示扫描页数，折线展示扫描记录数。默认展示最近 90 个统计日，滚轮可调整范围。统计日仅含有效日期，缺少计数时对应均值或峰值显示为未知。"
      :loading="overviewLoading"
      :empty="!sortedDateData.length"
      empty-description="暂无扫描趋势数据"
    >
      <template v-if="hasDays" #actions>
        <el-tag size="small" type="success">
          共 {{ sortedDateData.length }} 个统计日
        </el-tag>
      </template>
      <template v-if="hasDays" #summary>
        <!--
          摘要只放顶部指标卡没有的信息：顶部是全库总量（总记录数 / 总扫描页数），
          这里按逐日数据给均值与峰值。两者口径不同（逐日数据不含无日期记录），
          同一屏重复同一个数字会让人分不清哪个才是准的，所以不再重复总量。
        -->
        <div class="mrr-stat-strip mrr-stat-strip--3" aria-label="已返回统计日的均值与峰值">
          <div class="mrr-stat-tile">
            <span class="mrr-stat-tile__label">统计日均页数</span>
            <strong class="mrr-stat-tile__value">{{ formatObservedCount(pageSummary?.average) }}</strong>
          </div>
          <div class="mrr-stat-tile">
            <span class="mrr-stat-tile__label">统计日均记录数</span>
            <strong class="mrr-stat-tile__value">{{ formatObservedCount(recordSummary?.average) }}</strong>
          </div>
          <div class="mrr-stat-tile">
            <span class="mrr-stat-tile__label">页数峰值日</span>
            <strong class="mrr-stat-tile__value mrr-stat-tile__value--text">{{ pageSummary?.peakDay ?? '未知' }}</strong>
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
        :height="wideTrend ? 'clamp(340px, 42vh, 540px)' : 340"
      />
    </MrrChartCard>
  </MrrPageShell>
</template>

<style scoped>
.statistics-range-metric :deep(.mrr-metric-card__value) {
  line-height: 1.4;
  white-space: pre-line;
}

.statistics-trend--wide :deep(> .el-card__body) {
  display: grid;
  grid-template-columns: clamp(184px, 13%, 240px) minmax(0, 1fr);
  gap: var(--mrr-space-5);
}

.statistics-trend--wide :deep(.mrr-chart-card__summary) {
  min-width: 0;
  margin: 0;
}

.statistics-trend--wide .mrr-stat-strip {
  grid-template-rows: repeat(3, minmax(0, 1fr));
  grid-template-columns: minmax(0, 1fr);
  height: 100%;
}

.statistics-trend--wide .mrr-stat-tile {
  gap: var(--mrr-space-2);
  align-content: center;
  padding-inline: var(--mrr-card-inset);
}

.statistics-trend--wide .mrr-stat-tile__value--text {
  font-size: var(--mrr-font-size-lg);
}
</style>
