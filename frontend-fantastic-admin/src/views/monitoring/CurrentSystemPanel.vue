<script setup lang="ts">
import type { CurrentResourceSample, CurrentResourceValues } from './current-samples'
import { computed, ref } from 'vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { formatFileSize } from '@/utils/display-format'
import { buildCurrentTrend } from './current-samples'

const props = defineProps<{
  samples: CurrentResourceSample[]
  processors?: string
  connectionLimit?: number
  uptime?: string
  paused?: boolean
  stale?: boolean
}>()

const minutes = ref<1 | 2>(2)
const windows = [{ label: '1 分钟', value: 1 }, { label: '2 分钟', value: 2 }]
const clock = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' })
const sampleDescription = computed(() => {
  const latest = props.samples.at(-1)
  const mode = props.paused ? '自动刷新已暂停 · ' : ''
  return latest
    ? `${mode}截至 ${clock.format(latest.at)} 的 ${minutes.value} 分钟内实采值，缺测处断开。`
    : `${mode}尚无采样记录`
})

const metrics = [
  { key: 'load', label: '系统负载', icon: 'i-lucide:cpu', note: '操作系统负载平均值，非 CPU 使用率' },
  { key: 'heap', label: 'JVM 堆内存', icon: 'i-lucide:memory-stick', note: '应用堆内存使用率，非整机内存' },
  { key: 'connections', label: '数据库连接', icon: 'i-lucide:link', note: 'PostgreSQL 当前连接，非网络套接字' },
  { key: 'databaseBytes', label: '数据库容量', icon: 'i-lucide:database', note: '数据库本身大小，非磁盘使用率' },
] as const

function format(key: keyof CurrentResourceValues, value: number | null | undefined) {
  if (value == null) { return '暂无数据' }
  if (key === 'heap') { return `${value.toFixed(1)}%` }
  if (key === 'load') { return value.toFixed(2) }
  if (key === 'databaseBytes') { return formatFileSize(value) }
  return new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 }).format(value)
}

const cards = computed(() => metrics.map((metric) => {
  const latest = props.samples.at(-1)?.[metric.key]
  const trend = buildCurrentTrend(props.samples, metric.key, minutes.value)
  return {
    ...metric,
    value: format(metric.key, latest),
    trend,
  }
}))
</script>

<template>
  <section aria-label="系统当前状态">
    <MrrSectionCard title="系统当前状态" icon="i-lucide:activity">
      <template #actions>
        <el-segmented v-model="minutes" :options="windows" aria-label="资源趋势时间范围" />
      </template>
      <!-- 暂停状态与采样截止时间是实时状态，保留在卡片正文中可见。 -->
      <p class="current-status-note">
        {{ sampleDescription }}
      </p>
      <div class="current-grid">
        <div v-for="card in cards" :key="card.key" class="current-card" role="group" :aria-label="card.label">
          <div class="current-label">
            <FaIcon :name="card.icon" aria-hidden="true" />
            <span>{{ card.label }}</span>
            <span class="current-count">{{ card.trend.count }} 个有效点</span>
          </div>
          <strong class="current-value">{{ card.value }}</strong>
          <p class="current-note">
            {{ card.note }}
          </p>
          <template v-if="card.trend.paths.length">
            <div class="current-summary">
              <span>均值 {{ format(card.key, card.trend.average) }}</span>
              <span>峰值 {{ format(card.key, card.trend.peak) }}<span v-if="card.trend.peakAt !== null"> · {{ clock.format(card.trend.peakAt) }}</span></span>
            </div>
            <svg class="current-trend" viewBox="0 0 120 32" preserveAspectRatio="none" aria-hidden="true">
              <line class="current-baseline" x1="0" y1="28" x2="120" y2="28" vector-effect="non-scaling-stroke" />
              <polyline v-for="path in card.trend.paths" :key="path" :points="path" vector-effect="non-scaling-stroke" />
            </svg>
          </template>
          <p v-else class="current-note current-empty">
            {{ card.value === '暂无数据' ? '本次未取得有效采样' : '连续采样不足，暂无趋势' }}
          </p>
        </div>
      </div>
      <dl class="current-facts">
        <div><dt>应用运行时长</dt><dd>{{ props.uptime || '—' }}</dd></div>
        <div><dt>主机可用处理器</dt><dd>{{ props.processors || '—' }}</dd></div>
        <div><dt>数据库连接上限</dt><dd>{{ props.connectionLimit ?? '—' }}</dd></div>
      </dl>
      <p v-if="props.stale" class="current-note">
        部分辅助信息未更新，运行时长、处理器或连接上限可能是上次取得的值。
      </p>
    </MrrSectionCard>
  </section>
</template>

<style scoped>
.current-status-note {
  margin: 0 0 var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  line-height: 1.45;
  color: var(--mrr-muted-foreground);
}

.current-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--mrr-space-3);
}

.current-card {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-1);
  min-width: 0;
  min-height: 148px;
  padding: var(--mrr-space-3);
  background: var(--mrr-workspace-bg);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.current-label,
.current-summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.current-label > :first-child {
  color: var(--mrr-primary);
}

.current-count {
  margin-inline-start: auto;
  font-variant-numeric: tabular-nums;
}

.current-value {
  font-size: clamp(1.25rem, 1.9vw, 1.75rem);
  font-variant-numeric: tabular-nums;
  line-height: 1.25;
  overflow-wrap: anywhere;
}

.current-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.current-summary,
.current-empty {
  padding-top: var(--mrr-space-1);
  margin-top: auto;
}

.current-summary {
  justify-content: space-between;
}

.current-trend {
  display: block;
  width: 100%;
  height: 32px;
  fill: none;
  stroke: var(--mrr-primary);
  stroke-width: 1.5;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.current-baseline {
  stroke: var(--mrr-border-strong);
  stroke-width: 1;
  stroke-dasharray: 2 3;
}

.current-facts {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) var(--mrr-space-5);
  padding-top: var(--mrr-space-3);
  margin: 0;
  font-size: var(--mrr-font-size-xs);
}

.current-facts div { display: flex; flex-wrap: wrap; gap: var(--mrr-space-2); min-width: 0; overflow-wrap: anywhere; }
.current-facts dt { color: var(--mrr-muted-foreground); }
.current-facts dd { margin: 0; font-weight: var(--mrr-font-weight-label); }

@media (max-width: 1050px) {
  .current-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
