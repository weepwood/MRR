<script setup lang="ts">
import type { ResponseMetricAnalysis } from '@/api/types'
import { RefreshCw as Refresh } from 'lucide-vue-next'
import { computed, defineAsyncComponent, h, onActivated, onDeactivated, onMounted, onScopeDispose, ref } from 'vue'
import { getResponseMetricAnalysis } from '@/api/modules/response-metrics'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { formatNumber } from '@/utils/display-format'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

defineOptions({ name: 'ResponseAnalysisSection' })

// 图表依赖按需下载，加载与重试均保留已读取的年度数据。
const chartRevision = ref(0)
const ResponseTrendChart = defineAsyncComponent({
  loader: () => import('./components/ResponseTrendChart.vue'),
  delay: 0,
  loadingComponent: () => h(AppLoading, { 'type': 'stats', 'cols': 4, 'aria-label': '响应趋势图加载中' }),
  errorComponent: () => h(AppError, {
    size: 'compact',
    message: '趋势图加载失败，仍可查看摘要和慢接口排行。若重试失败，请刷新页面。',
    retryText: '重新加载趋势图',
    onRetry: () => { chartRevision.value++ },
  }),
})
const ANALYSIS_DAYS = 365

const loading = ref(false)
const error = ref('')
const hasLoaded = ref(false)
const refreshedAt = ref('')
const container = ref<HTMLElement>()
const analysis = ref<ResponseMetricAnalysis | null>(null)
const hasServerRequests = computed(() => (analysis.value?.overview.totalRequests ?? 0) > 0)
const hasClientSamples = computed(() => analysis.value?.overview.frontendSampleCount !== 0)

function jumpTo(section: 'trend' | 'ranking') {
  const target = container.value?.querySelector<HTMLElement>(section === 'trend' ? '.response-trend-card' : '.slow-endpoint-card')
  target?.focus({ preventScroll: true })
  target?.scrollIntoView({ block: 'start' })
}

const isEmpty = computed(() => {
  if (!analysis.value) { return true }
  return (analysis.value.overview.totalRequests ?? 0) === 0
    && (analysis.value.overview.frontendSampleCount ?? 0) === 0
    && analysis.value.trend.length === 0
    && analysis.value.slowEndpoints.length === 0
})

function formatPercent(value: number | undefined) {
  if (value == null || !Number.isFinite(value)) { return '—' }
  return `${formatNumber(value, 2)}%`
}

function formatDuration(value: number | undefined) {
  if (value == null || !Number.isFinite(value) || value < 0) { return '—' }
  return `${formatNumber(value, 2)} ms`
}

function errorRate(errorCount: number, requestCount: number) {
  return requestCount > 0 && Number.isFinite(errorCount) ? errorCount / requestCount * 100 : undefined
}

let pending: AbortController | undefined
let active = false
let interrupted = false
async function loadData() {
  if (!active || pending) { return }
  const request = new AbortController()
  pending = request
  loading.value = true
  try {
    const response = await getResponseMetricAnalysis(ANALYSIS_DAYS, request.signal)
    if (request.signal.aborted) { return }
    const data = response.data
    if (!data?.overview || !Array.isArray(data.trend) || !Array.isArray(data.slowEndpoints)) {
      throw new Error('响应分析数据不完整')
    }
    analysis.value = data
    refreshedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
    error.value = ''
    hasLoaded.value = true
  }
  catch (exception) {
    if (request.signal.aborted) { return }
    if (isSessionAccessDenied(exception)) {
      analysis.value = null
      refreshedAt.value = ''
      hasLoaded.value = false
    }
    error.value = '响应分析数据加载失败'
  }
  finally {
    if (pending === request) {
      pending = undefined
      loading.value = false
    }
  }
}

function suspend() {
  active = false
  if (!pending) { return }
  interrupted = true
  pending.abort()
  pending = undefined
  loading.value = false
}

onMounted(() => { active = true; void loadData() })
onDeactivated(suspend)
onScopeDispose(suspend)
onActivated(() => {
  active = true
  if (interrupted) {
    interrupted = false
    void loadData()
  }
})
</script>

<template>
  <div ref="container" class="analysis-stack" :aria-busy="loading">
    <MrrSectionCard class="response-trend-card mrr-focus-surface" tabindex="-1" title="接口响应分析" icon="i-lucide:gauge" description="最近 365 天 · 独立刷新，不随运行指标轮询">
      <template #actions>
        <el-button v-if="analysis?.slowEndpoints.length" text type="primary" @click="jumpTo('ranking')">
          慢接口排行
          <el-icon><FaIcon name="i-lucide:arrow-down" /></el-icon>
        </el-button>
        <el-button :loading="loading" @click="loadData">
          <el-icon><Refresh /></el-icon>
          刷新分析
        </el-button>
      </template>

      <div class="analysis-scope">
        <span>最近 365 天 · 单独刷新</span>
        <span v-if="analysis?.overview.frontendSampleCount != null">浏览器采样 {{ formatNumber(analysis.overview.frontendSampleCount) }} 次</span>
        <span v-if="refreshedAt">上次成功刷新 {{ refreshedAt }}</span>
      </div>
      <AppError v-if="error && !hasLoaded" :message="`${error}，请稍后重试或检查后端服务状态。`" retry-text="重新加载" @retry="loadData" />

      <AppEmpty v-else-if="hasLoaded && isEmpty && !error" icon="i-lucide:activity" description="近一年暂无响应指标数据" />

      <!-- 首次加载用骨架屏；刷新时保留上一份结果，只在卡片上叠加 v-loading。 -->
      <AppLoading v-else-if="!hasLoaded" type="stats" :cols="4" />

      <template v-else>
        <el-alert v-if="error" type="warning" :closable="false" show-icon title="刷新失败，保留上次响应分析结果。">
          <el-button text type="primary" :disabled="loading" @click="loadData">
            重试分析
          </el-button>
        </el-alert>
        <AppEmpty v-if="isEmpty" icon="i-lucide:activity" description="上次读取暂无响应指标数据" />
        <template v-else-if="analysis">
          <dl class="response-summary" aria-label="近一年响应指标总览">
            <div><dt>服务端请求数</dt><dd>{{ formatNumber(analysis.overview.totalRequests) }}</dd></div>
            <div><dt>HTTP 成功率（2xx）</dt><dd>{{ hasServerRequests ? formatPercent(analysis.overview.successRate) : '—' }}</dd></div>
            <div><dt>客户端 P95</dt><dd>{{ hasClientSamples ? formatDuration(analysis.overview.p95ClientDurationMs) : '—' }}</dd></div>
            <div><dt>服务端平均耗时</dt><dd>{{ hasServerRequests && analysis.overview.serverDurationSampleCount !== 0 ? formatDuration(analysis.overview.avgServerDurationMs) : '—' }}</dd></div>
          </dl>
          <h3 class="trend-title">
            近一年响应趋势
          </h3>
          <ResponseTrendChart v-if="analysis?.trend.length" :key="chartRevision" :data="analysis.trend" :client-samples="analysis.overview.frontendSampleCount" />
          <AppEmpty v-else icon="i-lucide:chart-line" description="近一年暂无趋势数据" />
        </template>
      </template>
    </MrrSectionCard>

    <MrrSectionCard v-if="analysis && !isEmpty" v-loading="loading" class="slow-endpoint-card mrr-focus-surface" tabindex="-1" icon="i-lucide:timer" title="慢接口排行" description="按最近一年客户端 P95 响应耗时排序">
      <template #actions>
        <el-button text type="primary" @click="jumpTo('trend')">
          返回分析概览
          <el-icon><FaIcon name="i-lucide:arrow-up" /></el-icon>
        </el-button>
      </template>
      <el-table
        v-if="analysis?.slowEndpoints.length"
        :data="analysis.slowEndpoints"
        stripe
        empty-text="暂无慢接口数据"
      >
        <el-table-column type="index" label="排名" width="64" align="center" />
        <el-table-column prop="method" label="方法" width="84">
          <template #default="{ row }">
            <span class="endpoint-mono">{{ row.method }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="routePattern" label="接口模板" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="endpoint-mono">{{ row.routePattern }}</span>
          </template>
        </el-table-column>
        <!-- 数值列右对齐，按个位对齐便于比较；P95 是本表的排序依据，加粗突出。 -->
        <el-table-column prop="requestCount" label="请求数" width="92" align="right" />
        <el-table-column label="错误率" width="96" align="right">
          <template #default="{ row }">
            {{ formatPercent(errorRate(row.errorCount, row.requestCount)) }}
          </template>
        </el-table-column>
        <el-table-column label="客户端平均" width="116" align="right">
          <template #default="{ row }">
            {{ formatDuration(row.avgClientDurationMs) }}
          </template>
        </el-table-column>
        <el-table-column label="客户端 P95" width="116" align="right">
          <template #default="{ row }">
            <strong class="endpoint-p95">{{ formatDuration(row.p95ClientDurationMs) }}</strong>
          </template>
        </el-table-column>
        <el-table-column label="服务端平均" width="116" align="right">
          <template #default="{ row }">
            {{ row.serverDurationSampleCount === 0 ? '—' : formatDuration(row.avgServerDurationMs) }}
          </template>
        </el-table-column>
      </el-table>
      <AppEmpty v-else icon="i-lucide:gauge" description="暂无慢接口数据" />
    </MrrSectionCard>
  </div>
</template>

<style scoped>
.analysis-scope {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-4);
  margin-bottom: var(--mrr-space-4);
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.response-trend-card,
.slow-endpoint-card {
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-space-3));
}

.response-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--mrr-space-4);
  padding-bottom: var(--mrr-space-4);
  margin: 0;
  border-bottom: 1px solid var(--mrr-border);
}

.response-summary dt {
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.response-summary dd {
  margin: var(--mrr-space-1) 0 0;
  font-size: clamp(16px, 1.4vw, 22px);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.trend-title {
  margin: var(--mrr-space-4) 0;
  font-size: 14px;
  font-weight: 650;
}

@media (max-width: 960px) {
  .response-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.endpoint-mono {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
}

.endpoint-p95 {
  font-weight: 600;
}

.analysis-stack {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-page-gap);
  min-width: 0;
}
</style>
