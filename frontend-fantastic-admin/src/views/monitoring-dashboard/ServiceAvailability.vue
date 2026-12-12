<script setup lang="ts">
import type { SystemStatusIncident, SystemStatusSummary } from '@/api/modules/system-status'
import { useIntersectionObserver } from '@vueuse/core'
import dayjs from 'dayjs'
import { computed, onBeforeUnmount, ref } from 'vue'
import { getSystemStatusIncidents, getSystemStatusSummary } from '@/api/modules/system-status'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'

const HISTORY_DAYS = 90
const section = ref<HTMLElement>()
const summary = ref<SystemStatusSummary>()
const incidents = ref<SystemStatusIncident[]>()
const started = ref(false)
const loading = ref(false)
const summaryFailed = ref(false)
const incidentsFailed = ref(false)
let disposed = false

const stateLabels = { UP: '服务正常', DOWN: '服务异常', NO_DATA: '暂无状态' }
const recentIncidents = computed(() => [...(incidents.value ?? [])].sort((a, b) =>
  Number(b.ongoing) - Number(a.ongoing) || b.startedAt.localeCompare(a.startedAt),
).slice(0, 3))
const hasCoverage = computed(() => (summary.value?.monitoredSeconds ?? 0) > 0)
const uptime = computed(() => {
  const rate = summary.value?.uptimePercentage
  return hasCoverage.value && typeof rate === 'number' && Number.isFinite(rate) ? `${rate.toFixed(3)}%` : '暂无数据'
})

function formatTime(value?: string | null) {
  return value && dayjs(value).isValid() ? dayjs(value).format('YYYY-MM-DD HH:mm') : '暂无数据'
}

function formatDuration(value?: number) {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) { return '暂无数据' }
  if (value < 60) { return `${Math.floor(value)} 秒` }
  const days = Math.floor(value / 86_400)
  const hours = Math.floor(value % 86_400 / 3_600)
  const minutes = Math.floor(value % 3_600 / 60)
  return [days ? `${days} 天` : '', hours ? `${hours} 小时` : '', minutes ? `${minutes} 分钟` : ''].filter(Boolean).slice(0, 2).join(' ')
}

async function load() {
  if (loading.value) { return }
  started.value = true
  loading.value = true
  const [summaryResult, incidentsResult] = await Promise.allSettled([
    getSystemStatusSummary(HISTORY_DAYS),
    getSystemStatusIncidents(HISTORY_DAYS),
  ])
  if (disposed) { return }

  summaryFailed.value = summaryResult.status === 'rejected'
  incidentsFailed.value = incidentsResult.status === 'rejected'
  if (summaryResult.status === 'fulfilled') {
    summary.value = summaryResult.value.data ?? undefined
  }
  if (incidentsResult.status === 'fulfilled') {
    incidents.value = incidentsResult.value.data ?? []
  }
  loading.value = false
}

useIntersectionObserver(computed(() => started.value ? undefined : section.value), ([entry]) => {
  if (entry?.isIntersecting && !started.value) { void load() }
}, { rootMargin: '160px 0px' })

onBeforeUnmount(() => { disposed = true })
</script>

<template>
  <section ref="section" aria-label="服务可用性状态">
    <MrrSectionCard
      title="服务可用性状态"
      description="最近 90 天，以实际监控时长为分母；与系统运行指标分开刷新。"
      icon="i-lucide:activity"
    >
      <template #title-suffix>
        <MrrStatusTag v-if="summary" :status="summary.currentStatus" :label="stateLabels[summary.currentStatus] || '暂无状态'" />
      </template>
      <template #actions>
        <el-button :loading="loading" @click="load">
          刷新可用性
        </el-button>
        <router-link class="el-button" :to="{ name: 'publicStatus' }" target="_blank" rel="noopener noreferrer">
          完整状态页
        </router-link>
      </template>

      <div class="status-overview" :aria-busy="loading">
        <p v-if="!started || (loading && !summary && !incidents)" class="status-note" role="status">
          {{ started ? '正在读取可用性记录…' : '滚动到此处后加载，也可手动刷新。' }}
        </p>
        <template v-else>
          <p v-if="summaryFailed" class="status-note status-warning" role="status">
            {{ summary ? '可用性摘要刷新失败，保留上次结果。' : '暂时无法读取可用性摘要。' }}
          </p>
          <div class="mrr-stat-strip mrr-stat-strip--3" aria-label="90 天服务可用性摘要">
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">近 90 天可用率</span>
              <strong class="mrr-stat-tile__value">{{ uptime }}</strong>
            </div>
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">累计中断时长</span>
              <strong class="mrr-stat-tile__value mrr-stat-tile__value--text">{{ formatDuration(hasCoverage ? summary?.downtimeSeconds : undefined) }}</strong>
            </div>
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">最近检查</span>
              <strong class="mrr-stat-tile__value mrr-stat-tile__value--text">{{ formatTime(summary?.lastCheckedAt) }}</strong>
            </div>
          </div>
          <div class="status-incidents">
            <h3>最近中断事件</h3>
            <p v-if="incidentsFailed" class="status-note status-warning" role="status">
              {{ incidents ? '最近事件刷新失败，保留上次结果。' : '暂时无法读取最近事件。' }}
            </p>
            <ul v-if="recentIncidents.length" class="status-events">
              <li v-for="incident in recentIncidents" :key="`${incident.startedAt}-${incident.endedAt}`" class="status-event">
                <div>
                  <strong>{{ incident.reason }}</strong>
                  <div class="status-note">
                    {{ formatTime(incident.startedAt) }} 至
                    <span>{{ incident.ongoing ? '仍在持续' : formatTime(incident.endedAt) }}</span>
                  </div>
                </div>
                <MrrStatusTag :tone="incident.ongoing ? 'warning' : 'neutral'" :label="incident.ongoing ? '处理中' : formatDuration(incident.durationSeconds)" />
              </li>
            </ul>
            <p v-else-if="!incidentsFailed" class="status-note">
              近 90 天未记录中断事件。
            </p>
          </div>
        </template>
      </div>
    </MrrSectionCard>
  </section>
</template>

<style scoped>
.status-overview,
.status-incidents,
.status-events {
  display: grid;
  gap: var(--mrr-space-2);
  min-width: 0;
}

.status-incidents {
  padding-top: var(--mrr-space-2);
}

.status-incidents h3 {
  margin: 0;
  font-size: var(--mrr-font-size-sm);
}

.status-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.status-warning {
  color: var(--mrr-tone-warning-ink);
}

.status-events {
  padding: 0;
  margin: 0;
  list-style: none;
}

.status-event {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: flex-start;
  justify-content: space-between;
  padding-top: var(--mrr-space-2);
  overflow-wrap: anywhere;
  border-top: 1px solid var(--mrr-border);
}

.status-event > .mrr-status-tag {
  flex: none;
}
</style>
