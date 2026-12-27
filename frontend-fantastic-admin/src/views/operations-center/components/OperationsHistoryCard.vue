<script setup lang="ts">
import type { OperationsHistory, OperationsHistorySample } from '@/api/modules/operations'
import type { ECOption } from '@/plugins/echarts'
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { getOperationsHistory } from '@/api/modules/operations'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { focusRetryResult } from '@/components/AppError/focus'
import AppError from '@/components/AppError/index.vue'
import MrrChart from '@/components/charts/MrrChart.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { hasPermission } from '@/utils/session'

interface HistorySlot {
  at: number
  sample?: OperationsHistorySample
}

function prepareHistory(data: OperationsHistory, requestedHours: 24 | 168) {
  const from = Date.parse(data.from)
  const to = Date.parse(data.to)
  const bucketMs = 300_000
  const duration = requestedHours * 3_600_000
  const count = duration / bucketMs + 1
  if (data.hours !== requestedHours || data.bucketSeconds !== bucketMs / 1000 || typeof data.enabled !== 'boolean'
    || to - from !== duration || !Array.isArray(data.samples) || data.samples.length > count) {
    throw new TypeError('历史采样范围无效')
  }

  // 5 分钟一个位置，两端均可命中。直接按时间定位，禁止覆盖同一位置或跨缺口补零。
  const start = Math.floor(from / bucketMs)
  const slots: HistorySlot[] = Array.from({ length: count }, (_, i) => ({ at: (start + i) * bucketMs }))
  let previous = -1
  for (const row of data.samples) {
    const at = Date.parse(row.sampledAt)
    const index = Math.floor(at / bucketMs) - start
    if (!Number.isFinite(at) || at < from || at > to || index <= previous) {
      throw new TypeError('历史采样时间无效')
    }
    slots[index].sample = row
    previous = index
  }
  return { ...data, slots }
}

const hours = ref<24 | 168>(24)
const history = shallowRef<ReturnType<typeof prepareHistory>>()
const slots = computed(() => history.value?.slots ?? [])
const hasCapacity = computed(() => history.value?.samples.some(row => row.scanTotalBytes != null))
const refreshButton = ref<{ $el: HTMLButtonElement }>()
const failure = ref<InstanceType<typeof AppError>>()
const loading = ref(false)
const failed = ref(false)
let generation = 0
let controller: AbortController | undefined
const allowed = computed(() => hasPermission('system:read'))

function clear() {
  generation++
  controller?.abort()
  controller = undefined
  history.value = undefined
  failed.value = false
  loading.value = false
}

async function load() {
  clear()
  if (!allowed.value) { return }
  const current = generation
  controller = new AbortController()
  loading.value = true
  try {
    const result = await getOperationsHistory(hours.value, controller.signal)
    if (current === generation) {
      history.value = prepareHistory(result, hours.value)
    }
  }
  catch {
    if (current === generation) { failed.value = true }
  }
  finally {
    if (current === generation) { loading.value = false }
  }
}

watch([hours, allowed], () => void load(), { immediate: true, flush: 'sync' })
watch(() => useUserStore().token, clear, { flush: 'sync' })
onBeforeUnmount(clear)

async function retryHistory() {
  const request = load()
  const current = generation
  await request
  await nextTick()
  if (allowed.value && current === generation) {
    focusRetryResult(refreshButton.value?.$el, failure.value)
  }
}

const latest = computed(() => history.value?.samples.at(-1))
const changes = computed(() => {
  const values = slots.value
  const events: { at: number, message: string }[] = []
  for (let i = 1; i < values.length; i++) {
    const before = values[i - 1].sample
    const after = values[i].sample
    if (!before || !after) { continue }
    const messages: string[] = []
    if (before.mode !== after.mode) { messages.push(`${modeLabel(before.mode)} → ${modeLabel(after.mode)}`) }
    if (before.storageOpenNodes != null && after.storageOpenNodes != null && before.storageOpenNodes !== after.storageOpenNodes) {
      messages.push(`熔断冷却节点 ${before.storageOpenNodes} → ${after.storageOpenNodes}`)
    }
    if (messages.length) { events.push({ at: Date.parse(after.sampledAt), message: messages.join('；') }) }
  }
  return events.reverse().slice(0, 30)
})

function modeLabel(mode: OperationsHistorySample['mode']) {
  return { READ_WRITE: '正常读写', READ_ONLY_DEGRADED: '自动降级', READ_ONLY_MAINTENANCE: '主动维护' }[mode]
}

function chart(series: { name: string, value: (row: OperationsHistorySample) => number | null }[], minInterval?: number): ECOption {
  return {
    tooltip: { trigger: 'axis' },
    legend: series.length > 1 ? { top: 0, left: 0, right: 0, type: 'scroll' } : undefined,
    grid: { top: series.length > 1 ? 36 : 12, left: 12, right: 16, bottom: 28, containLabel: true },
    xAxis: {
      type: 'time',
      axisLabel: { hideOverlap: true, formatter: { day: '{MM}/{dd}', month: '{MM}/{dd}' } },
    },
    yAxis: { type: 'value', min: 0, minInterval },
    dataZoom: [{ type: 'inside' }],
    series: series.map((item) => {
      const data = slots.value.map(({ at, sample }): [number, number | null] => [at, sample ? item.value(sample) : null])
      // 只有相邻两侧都没有连线的点需要标记，连续七天的数据仍按折线绘制。
      const isolated = new Set<number>()
      data.forEach((point, index) => {
        if (point[1] != null && data[index - 1]?.[1] == null && data[index + 1]?.[1] == null) {
          isolated.add(index)
        }
      })
      return {
        name: item.name,
        type: 'line' as const,
        connectNulls: false,
        showSymbol: isolated.size > 0,
        showAllSymbol: true,
        symbol: isolated.size
          ? (_value: unknown, { dataIndex }: { dataIndex: number }) => isolated.has(dataIndex) ? 'circle' : 'none'
          : 'none',
        symbolSize: 7,
        data,
      }
    }),
  }
}
const resourceChart = computed(() => chart([
  { name: 'JVM 已用堆 (MiB)', value: row => Math.round(row.heapUsedBytes / 1048576) },
  { name: 'JVM 堆上限 (MiB)', value: row => Math.round(row.heapMaxBytes / 1048576) },
]))
const capacityChart = computed(() => chart([
  { name: '扫描表及索引 (GiB)', value: row => row.scanTotalBytes == null ? null : Math.round(row.scanTotalBytes / 1073741824 * 100) / 100 },
]))
const riskChart = computed(() => chart([
  { name: '关键检查失败', value: row => row.criticalFailures },
  { name: '熔断冷却节点', value: row => row.storageOpenNodes },
  { name: '存储等待', value: row => row.storageWaiting },
], 1))
</script>

<template>
  <MrrSectionCard v-if="allowed" title="运行历史与容量趋势" description="5 分钟最多一条样本，保留 7 天；缺失区间不补零，不代表持续可用性或完整故障审计。">
    <div class="history-toolbar">
      <el-segmented v-model="hours" aria-label="历史时间范围" :options="[{ label: '24 小时', value: 24 }, { label: '7 天', value: 168 }]" />
      <el-button ref="refreshButton" :aria-disabled="loading" :aria-busy="loading" :class="{ 'is-disabled': loading }" @click="!loading && load()">
        刷新历史
      </el-button>
    </div>
    <AppError v-if="failed" ref="failure" message="历史采样读取失败，请重试" @retry="retryHistory" />
    <AppLoading v-else-if="loading" type="text" :rows="3" />
    <AppEmpty v-else-if="history && !history.enabled" size="compact" description="持久历史采集尚未启用" />
    <AppEmpty v-else-if="!history?.samples.length" size="compact" description="当前范围暂无历史采样" />
    <template v-else>
      <p class="history-note">
        <span>已取得 {{ history.samples.length }} / {{ slots.length }} 个时段的采样</span>
        <span>最近采样 {{ formatDateTime(latest?.sampledAt) }}</span>
        <span>依赖检查 {{ formatDateTime(latest?.readinessCheckedAt) }}</span>
      </p>
      <div class="history-charts">
        <section class="history-chart-panel" aria-label="内存使用">
          <h3>JVM 堆内存</h3>
          <MrrChart :option="resourceChart" :height="240" aria-label="JVM 堆内存历史" />
        </section>
        <section class="history-chart-panel" aria-label="风险变化">
          <h3>风险与等待</h3>
          <MrrChart :option="riskChart" :height="240" aria-label="运维风险历史" />
        </section>
        <section class="history-chart-panel" aria-label="容量变化">
          <h3>扫描表与索引容量（GiB）</h3>
          <MrrChart
            :option="capacityChart" :height="240" aria-label="扫描表容量历史"
            :empty="!hasCapacity" empty-description="当前范围未采集到容量数据"
          />
        </section>
      </div>
      <h3 class="history-changes">
        相邻采样状态变化
      </h3>
      <AppEmpty v-if="!changes.length" size="compact" description="未观察到相邻采样的状态变化；不排除缺口内发生故障" />
      <ul v-else class="history-events">
        <li v-for="event in changes" :key="event.at">
          <time>{{ formatDateTime(new Date(event.at).toISOString()) }}</time>
          <span>{{ event.message }}</span>
        </li>
      </ul>
    </template>
  </MrrSectionCard>
</template>

<style scoped>
.history-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
}

.history-note {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-4);
  margin: var(--mrr-space-3) 0;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--el-text-color-secondary);
}

.history-charts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 320px), 1fr));
  gap: var(--mrr-space-3);
}

.history-chart-panel {
  min-width: 0;
  padding: var(--mrr-space-3);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.history-changes,
.history-chart-panel h3 {
  margin: 0 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  font-weight: var(--mrr-font-weight-heading);
  color: var(--mrr-card-foreground);
}

.history-changes {
  margin-top: var(--mrr-space-4);
}

.history-events {
  display: grid;
  gap: var(--mrr-space-2);
  padding: 0;
  list-style: none;
}

.history-events li {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  padding: var(--mrr-space-2);
  border-bottom: 1px solid var(--el-border-color-light);
}

.history-events time {
  color: var(--el-text-color-secondary);
}
</style>
