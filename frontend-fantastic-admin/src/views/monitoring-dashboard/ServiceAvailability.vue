<script setup lang="ts">
import type { SystemStatusIncident, SystemStatusSummary } from '@/api/modules/system-status'
import { useIntersectionObserver } from '@vueuse/core'
import { computed, onBeforeUnmount, ref } from 'vue'
import { getSystemStatusIncidents, getSystemStatusSummary } from '@/api/modules/system-status'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { isStatusSummary, observedAvailability, validIncidents } from '@/features/monitoring/availability'
import { snapshotIncident, statusTime } from '@/features/monitoring/timeline'
import { formatDurationSeconds as formatDuration } from '@/utils/display-format'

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
).slice(0, 3).map(item => incidentsFailed.value ? snapshotIncident(item) : item))
const availability = computed(() => observedAvailability(summary.value))
const limited = computed(() => summary.value?.frontendChecked === false
  && summary.value.monitoringEnabled !== false && !summary.value.heartbeatExpired && !summaryFailed.value)

function formatTime(value?: string | null) {
  try {
    const time = statusTime(value, summary.value?.zoneId)
    return value && time.isValid() ? time.format('YYYY-MM-DD HH:mm') : '暂无数据'
  }
  catch { return '暂无数据' }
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

  summaryFailed.value = summaryResult.status === 'rejected' || !isStatusSummary(summaryResult.value.data)
  incidentsFailed.value = incidentsResult.status === 'rejected' || !validIncidents(incidentsResult.value.data)
  if (summaryResult.status === 'fulfilled' && !summaryFailed.value) {
    summary.value = summaryResult.value.data ?? undefined
  }
  if (incidentsResult.status === 'fulfilled' && !incidentsFailed.value) {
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
      description="最近 90 天，按实际监测时长计算。此处与系统运行指标分开刷新。"
      icon="i-lucide:activity"
    >
      <template #title-suffix>
        <MrrStatusTag v-if="summaryFailed || summary?.heartbeatExpired" tone="warning" label="当前状态未知" />
        <MrrStatusTag v-else-if="summary?.monitoringEnabled === false" tone="neutral" label="监测已停用" />
        <MrrStatusTag v-else-if="limited && summary?.currentStatus === 'UP'" tone="success" label="已监测服务正常" />
        <MrrStatusTag v-else-if="summary" :status="summary.currentStatus" :label="stateLabels[summary.currentStatus]" />
      </template>
      <template #actions>
        <el-button :aria-disabled="loading" :aria-busy="loading" :class="{ 'is-disabled': loading }" @click="load">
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
          <p v-else-if="summary?.heartbeatExpired" class="status-note status-warning" role="status">
            服务心跳已超时，等待下一次健康检查。
          </p>
          <p v-else-if="limited" class="status-note">
            未配置前端健康检查。
          </p>
          <div class="mrr-stat-strip mrr-stat-strip--3" aria-label="90 天服务可用性摘要">
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">近 90 天可用率</span>
              <strong class="mrr-stat-tile__value">{{ availability.uptime }}</strong>
            </div>
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">累计中断时长</span>
              <strong class="mrr-stat-tile__value mrr-stat-tile__value--text">{{ formatDuration(availability.downtime) }}</strong>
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
                <MrrStatusTag :tone="incident.ongoing ? 'warning' : 'neutral'" :label="incident.observationLost ? '后续状态未知' : incident.ongoing ? '处理中' : formatDuration(incident.durationSeconds)" />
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
