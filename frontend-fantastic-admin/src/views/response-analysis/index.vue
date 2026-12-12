<script setup lang="ts">
import type { ResponseMetricAnalysis } from '@/api/types'
import { RefreshCw as Refresh } from 'lucide-vue-next'
import { computed, defineAsyncComponent, onMounted, ref } from 'vue'
import { getResponseMetricAnalysis } from '@/api/modules/response-metrics'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'

defineOptions({ name: 'ResponseAnalysisSection' })

const ResponseTrendChart = defineAsyncComponent(() => import('./components/ResponseTrendChart.vue'))
const ANALYSIS_DAYS = 365

const loading = ref(false)
const error = ref('')
const hasLoaded = ref(false)
const analysis = ref<ResponseMetricAnalysis | null>(null)

const isEmpty = computed(() => {
  if (!analysis.value) { return true }
  return (analysis.value.overview.totalRequests ?? 0) === 0
    && (analysis.value.overview.frontendSampleCount ?? 0) === 0
    && analysis.value.trend.length === 0
    && analysis.value.slowEndpoints.length === 0
})

function formatNumber(value: number | undefined) {
  return (value ?? 0).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}

function formatPercent(value: number | undefined) {
  return `${formatNumber(value)}%`
}

function formatDuration(value: number | undefined) {
  return `${formatNumber(value)} ms`
}

function errorRate(errorCount: number, requestCount: number) {
  return requestCount > 0 ? errorCount / requestCount * 100 : 0
}

async function loadData() {
  if (loading.value) { return }
  loading.value = true
  error.value = ''
  try {
    const response = await getResponseMetricAnalysis(ANALYSIS_DAYS)
    analysis.value = response.data ?? null
    hasLoaded.value = true
  }
  catch {
    error.value = '响应分析数据加载失败'
  }
  finally {
    loading.value = false
  }
}

onMounted(loadData)
</script>

<template>
  <div class="analysis-stack">
    <MrrSectionCard class="response-trend-card" title="接口响应分析" icon="i-lucide:gauge" description="最近 365 天 · 独立刷新，不随运行指标轮询">
      <template #actions>
        <el-button :loading="loading" @click="loadData">
          <el-icon><Refresh /></el-icon>
          刷新分析
        </el-button>
      </template>

      <AppError v-if="error && !hasLoaded" :message="`${error}，请稍后重试或检查后端服务状态。`" retry-text="重新加载" @retry="loadData" />

      <AppEmpty v-else-if="hasLoaded && isEmpty && !error" icon="i-lucide:activity" description="近一年暂无响应指标数据" />

      <!-- 首次加载用骨架屏；刷新时保留上一份结果，只在卡片上叠加 v-loading。 -->
      <AppLoading v-else-if="!hasLoaded" type="stats" :cols="4" />

      <template v-else>
        <el-alert v-if="error" type="warning" :closable="false" show-icon title="刷新失败，保留上次响应分析结果。">
          <el-button text type="primary" @click="loadData">
            重试分析
          </el-button>
        </el-alert>
        <AppEmpty v-if="isEmpty" icon="i-lucide:activity" description="上次读取暂无响应指标数据" />
        <template v-else-if="analysis">
          <dl class="response-summary" aria-label="近一年响应指标总览">
            <div><dt>总请求数</dt><dd>{{ formatNumber(analysis.overview.totalRequests) }}</dd></div>
            <div><dt>HTTP 成功率（2xx）</dt><dd>{{ formatPercent(analysis.overview.successRate) }}</dd></div>
            <div><dt>客户端 P95</dt><dd>{{ formatDuration(analysis.overview.p95ClientDurationMs) }}</dd></div>
            <div><dt>服务端平均耗时</dt><dd>{{ formatDuration(analysis.overview.avgServerDurationMs) }}</dd></div>
          </dl>
          <h3 class="trend-title">
            近一年响应趋势
          </h3>
          <ResponseTrendChart v-if="analysis?.trend.length" :data="analysis.trend" />
          <AppEmpty v-else icon="i-lucide:chart-line" description="近一年暂无趋势数据" />
        </template>
      </template>
    </MrrSectionCard>

    <MrrSectionCard v-if="analysis && !isEmpty" v-loading="loading" class="slow-endpoint-card" icon="i-lucide:timer" title="慢接口排行" description="按最近一年客户端 P95 响应耗时排序">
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
            {{ formatDuration(row.avgServerDurationMs) }}
          </template>
        </el-table-column>
      </el-table>
      <AppEmpty v-else icon="i-lucide:gauge" description="暂无慢接口数据" />
    </MrrSectionCard>
  </div>
</template>

<style scoped>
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
