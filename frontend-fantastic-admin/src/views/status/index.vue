<script setup lang="ts">
import type {
  DailySystemAvailability,
  MinuteSystemAvailability,
  SystemStatusIncident,
  SystemStatusSummary,
} from '@/api/modules/system-status'
import dayjs from 'dayjs'
import { computed, nextTick, onMounted, ref } from 'vue'
import {
  getDailySystemAvailability,
  getMinuteSystemAvailability,
  getSystemStatusIncidents,
  getSystemStatusSummary,
} from '@/api/modules/system-status'
import serverLogo from '@/assets/images/server.svg'
import useVisibleInterval from '@/utils/composables/useVisibleInterval'
import { buildEventRows, buildTimeline, DAY_MINUTES, eventTrackRange, minuteLabel } from './timeline'

defineOptions({ name: 'PublicSystemStatusPage' })

const router = useRouter()
const homeHref = router.resolve('/').href
const demoStatus = import.meta.env.VITE_APP_MOCK === 'true' || import.meta.env.MODE === 'pages' || import.meta.env.MODE === 'mock'
const HISTORY_DAYS = 90
const summary = ref<SystemStatusSummary | null>(null)
const daily = ref<DailySystemAvailability[]>([])
const minutes = ref<MinuteSystemAvailability[]>([])
const incidents = ref<SystemStatusIncident[]>([])
const selectedDate = ref<string | null>(null)
const loading = ref(true)
const refreshing = ref(false)
const loadError = ref(false)
const initialFailed = ref(false)
const minuteLoading = ref(false)
const minuteFailed = ref(false)
const hoveredDay = ref<DailySystemAvailability>()
const focusedDay = ref<string>()
const tabDate = computed(() => focusedDay.value ?? selectedDate.value ?? daily.value.at(-1)?.date)
const hasCoverage = computed(() => (summary.value?.monitoredSeconds ?? 0) > 0)
const hintX = ref(0)
const hintY = ref(0)
const dismissedDay = ref<string>()

function previewDay(item: DailySystemAvailability, event: Event) {
  const cell = event.currentTarget as HTMLElement
  const track = cell.parentElement
  if (!track || dismissedDay.value === item.date) { return }
  const position = cell.getBoundingClientRect()
  const box = track.getBoundingClientRect()
  hintX.value = position.left + position.width / 2 - box.left
  hintY.value = box.bottom - position.top + 8
  hoveredDay.value = item
}

function hideDay() {
  hoveredDay.value = undefined
  dismissedDay.value = undefined
}

function dismissDay(date: string) {
  dismissedDay.value = date
  hoveredDay.value = undefined
}
const loadedDate = ref(currentDate())
const detailDate = computed(() => selectedDate.value ?? loadedDate.value)
const timeline = computed(() => buildTimeline(detailDate.value, minutes.value))
const stateLabels = { UP: '正常', DOWN: '异常', NO_DATA: '未采样' }
const tickMinutes = Array.from({ length: 25 }, (_, hour) => hour * 60)
let minuteRequestVersion = 0

function currentDate() {
  return dayjs().format('YYYY-MM-DD')
}

const currentState = computed(() => summary.value?.currentStatus ?? 'NO_DATA')
const filteredIncidents = computed(() => {
  if (!selectedDate.value) {
    return incidents.value
  }

  const dayStart = dayjs(selectedDate.value).startOf('day')
  const dayEnd = dayStart.add(1, 'day')
  return incidents.value.filter((incident) => {
    const incidentStart = dayjs(incident.startedAt)
    const incidentEnd = incident.endedAt ? dayjs(incident.endedAt) : dayjs()
    return incidentEnd.isAfter(dayStart) && incidentStart.isBefore(dayEnd)
  })
})
const eventRows = computed(() => buildEventRows(
  detailDate.value,
  minuteLoading.value || minuteFailed.value ? [] : timeline.value.runs,
  filteredIncidents.value,
))
const anomalyCount = computed(() => timeline.value.runs.filter(run => run.status === 'DOWN').length)

type StatusEvent = ReturnType<typeof buildEventRows>[number]
const selectedEventKey = ref<string>()
const eventList = ref<HTMLElement>()
const trackRegion = ref<HTMLElement>()
const positionableEvents = computed(() => {
  if (minuteFailed.value || minuteLoading.value) { return [] }
  return eventRows.value.flatMap((row) => {
    const range = row.source === 'sample' ? { start: row.start, end: row.end } : eventTrackRange(row.incident, detailDate.value)
    return range ? [{ key: row.key, range }] : []
  })
})
const selectedTrackEvent = computed(() => positionableEvents.value.find(event => event.key === selectedEventKey.value))
const selectedEventTitle = computed(() => {
  const row = eventRows.value.find(item => item.key === selectedTrackEvent.value?.key)
  if (!row) { return '' }
  return row.source === 'record' ? row.incident.reason : `分钟采样异常 ${minuteLabel(row.start)}–${minuteLabel(row.end)}`
})

function eventButton(key: string) {
  return Array.from(eventList.value?.querySelectorAll<HTMLButtonElement>('button[data-event-key]') ?? [])
    .find(button => button.dataset.eventKey === key)
}

function canLocate(row: StatusEvent) {
  return positionableEvents.value.some(event => event.key === row.key)
}

function focusTrack() {
  trackRegion.value?.focus({ preventScroll: true })
  trackRegion.value?.scrollIntoView({ block: 'nearest' })
}

function selectTrackEvent(row: StatusEvent) {
  if (!canLocate(row)) { return }
  selectedEventKey.value = selectedEventKey.value === row.key ? undefined : row.key
  if (selectedEventKey.value) { focusTrack() }
}

function revealSelectedEvent() {
  eventButton(selectedEventKey.value ?? '')?.focus()
}

function selectRun(start: number, end: number) {
  const matches = positionableEvents.value.filter(({ range }) => range.start < end && range.end > start)
  const match = matches.find(event => event.key === selectedEventKey.value) ?? matches[0]
  if (!match) { return }
  selectedEventKey.value = match.key
  revealSelectedEvent()
}

function eventDay(row: StatusEvent) {
  if (row.source !== 'record' || !row.incident.startedAt) { return null }
  const date = dayjs(row.incident.startedAt).format('YYYY-MM-DD')
  return date !== detailDate.value && daily.value.some(item => item.date === date) ? date : null
}

async function revealEventDay(row: StatusEvent) {
  if (row.source !== 'record') { return }
  const date = eventDay(row)
  if (!date) { return }
  const nextVersion = minuteRequestVersion + 1
  await selectDay(date)
  if (selectedDate.value !== date || minuteRequestVersion !== nextVersion || minuteFailed.value) { return }
  const current = eventRows.value.find(item => item.source === 'record' && item.incident === row.incident)
  if (current && canLocate(current)) { selectedEventKey.value = current.key }
  await nextTick()
  focusTrack()
}

const statusCopy = computed(() => {
  if (currentState.value === 'UP') {
    return {
      title: '所有服务正常运行',
      description: 'MRR 前后端与数据库健康检查均正常。',
    }
  }
  if (currentState.value === 'DOWN') {
    return {
      title: '服务当前存在异常',
      description: '系统已记录异常区间，恢复后状态会自动更新。',
    }
  }
  return {
    title: '正在收集运行数据',
    description: '尚未形成足够的服务运行历史。',
  }
})

const uptimeText = computed(() => {
  const percentage = summary.value?.uptimePercentage
  return hasCoverage.value && typeof percentage === 'number' ? `${percentage.toFixed(3)}%` : '暂无数据'
})

const currentDurationText = computed(() => {
  const since = summary.value?.currentStatusSince
  if (!since || !dayjs(since).isValid()) {
    return '暂无持续时间数据'
  }
  return `当前状态已持续 ${formatDuration(Math.max(0, dayjs().diff(dayjs(since), 'second')))}`
})

async function loadAll() {
  loading.value = true
  initialFailed.value = false
  const date = currentDate()
  loadError.value = false
  try {
    const [summaryResponse, dailyResponse, minuteResponse, incidentResponse] = await Promise.all([
      getSystemStatusSummary(HISTORY_DAYS),
      getDailySystemAvailability(HISTORY_DAYS),
      getMinuteSystemAvailability(date),
      getSystemStatusIncidents(HISTORY_DAYS),
    ])
    summary.value = summaryResponse.data ?? null
    daily.value = dailyResponse.data ?? []
    minutes.value = minuteResponse.data ?? []
    loadedDate.value = date
    incidents.value = incidentResponse.data ?? []
  }
  catch {
    initialFailed.value = true
  }
  finally {
    loading.value = false
  }
}

async function refreshCurrentStatus() {
  if (loading.value || refreshing.value) {
    return
  }
  if (initialFailed.value) {
    await loadAll()
    return
  }
  refreshing.value = true
  const date = currentDate()
  const requestVersion = selectedDate.value || minuteLoading.value ? null : ++minuteRequestVersion
  try {
    const [summaryResponse, minuteResponse] = await Promise.all([
      getSystemStatusSummary(HISTORY_DAYS),
      requestVersion === null ? Promise.resolve(null) : getMinuteSystemAvailability(date),
    ])
    summary.value = summaryResponse.data ?? summary.value
    if (minuteResponse?.data && requestVersion === minuteRequestVersion) {
      minutes.value = minuteResponse.data
      loadedDate.value = date
      minuteFailed.value = false
    }
    loadError.value = false
  }
  catch {
    loadError.value = true
  }
  finally {
    refreshing.value = false
  }
}

function formatDateTime(value?: string | null) {
  return value && dayjs(value).isValid() ? dayjs(value).format('YYYY-MM-DD HH:mm:ss') : '暂无数据'
}

function formatDuration(totalSeconds?: number) {
  if (typeof totalSeconds !== 'number' || !Number.isFinite(totalSeconds) || totalSeconds < 0) { return '暂无数据' }
  if (totalSeconds < 60) { return `${Math.floor(totalSeconds)} 秒` }
  const days = Math.floor(totalSeconds / 86_400)
  const hours = Math.floor(totalSeconds % 86_400 / 3_600)
  const minutes = Math.floor(totalSeconds % 3_600 / 60)
  const parts: string[] = []
  if (days) {
    parts.push(`${days} 天`)
  }
  if (hours) {
    parts.push(`${hours} 小时`)
  }
  if (minutes || parts.length === 0) {
    parts.push(`${minutes} 分钟`)
  }
  return parts.slice(0, 2).join(' ')
}

function dailyTitle(item: DailySystemAvailability) {
  if (!item.monitoredSeconds || item.status === 'NO_DATA') { return `${item.date} · 暂无数据` }
  const availability = typeof item.uptimePercentage === 'number'
    ? `${item.uptimePercentage.toFixed(3)}%`
    : '暂无数据'
  const downtimePercentage = item.monitoredSeconds
    ? `${(item.downtimeSeconds * 100 / item.monitoredSeconds).toFixed(3)}%`
    : '暂无数据'
  return `${item.date} · 可用率 ${availability} · 异常 ${downtimePercentage} · ${formatDuration(item.downtimeSeconds)}`
}

function dailyCellStyle(item: DailySystemAvailability) {
  if (item.status !== 'DOWN' || !item.monitoredSeconds) {
    return undefined
  }

  const downtimeRatio = Math.min(1, item.downtimeSeconds / item.monitoredSeconds)
  return { '--day-down-opacity': `${0.70 + downtimeRatio * 0.30}` }
}

async function selectDay(date: string | null) {
  selectedEventKey.value = undefined
  selectedDate.value = date
  const requested = date ?? currentDate()
  minuteLoading.value = true
  minuteFailed.value = false
  const requestVersion = ++minuteRequestVersion
  try {
    const response = await getMinuteSystemAvailability(requested)
    if (requestVersion === minuteRequestVersion) {
      minutes.value = response.data ?? []
      loadedDate.value = requested
    }
  }
  catch {
    if (requestVersion === minuteRequestVersion) { minuteFailed.value = true }
  }
  finally {
    if (requestVersion === minuteRequestVersion) { minuteLoading.value = false }
  }
}

function moveDay(event: KeyboardEvent, index: number) {
  const track = (event.currentTarget as HTMLElement).parentElement
  if (!track) { return }
  const columns = getComputedStyle(track).gridTemplateColumns.split(' ').length
  const targets: Record<string, number> = {
    ArrowLeft: index - 1,
    ArrowRight: index + 1,
    ArrowUp: index - columns,
    ArrowDown: index + columns,
    Home: 0,
    End: daily.value.length - 1,
  }
  if (typeof targets[event.key] !== 'number') { return }
  event.preventDefault()
  const destination = track.children.item(Math.min(daily.value.length - 1, Math.max(0, targets[event.key]!)))
  if (destination instanceof HTMLElement) { destination.focus() }
}

onMounted(() => {
  void loadAll()
})

// 公共状态页常被投屏或挂在后台标签：隐藏时暂停刷新，回到前台立即补一次。
useVisibleInterval(refreshCurrentStatus, 60_000)
</script>

<template>
  <main class="status-page">
    <div class="status-shell">
      <header class="status-header">
        <a class="brand" :href="homeHref" aria-label="返回 MRR">
          <span class="brand-mark"><img :src="serverLogo" alt=""></span>
          <span>
            <strong>服务状态</strong>
            <small>Medical Record Repository</small>
          </span>
        </a>
        <el-button class="refresh-button mrr-button-flow" :auto-insert-space="false" :disabled="refreshing || loading" :aria-busy="refreshing" @click="refreshCurrentStatus">
          <i class="i-lucide:refresh-cw" :class="{ spinning: refreshing }" aria-hidden="true" />
          刷新状态
        </el-button>
      </header>

      <p v-if="demoStatus" class="inline-warning">
        演示数据：以下状态为合成记录，不代表实际服务健康状况。
      </p>

      <section v-if="loading" class="state-panel loading-panel" aria-busy="true">
        <span class="loading-dot" />
        <div>
          <strong>正在读取运行历史</strong>
          <p>正在汇总最近 {{ HISTORY_DAYS }} 天的服务状态。</p>
        </div>
      </section>

      <section v-else-if="initialFailed" class="state-panel is-no-data" role="alert">
        <div class="state-copy">
          <h1>暂时无法读取服务状态</h1>
          <p>请点击“刷新状态”重试。当前无法判断服务是否正常。</p>
        </div>
      </section>

      <template v-else>
        <section
          class="state-panel"
          :class="`is-${currentState.toLowerCase().replace('_', '-')}`"
        >
          <div class="state-icon" aria-hidden="true">
            <i v-if="currentState === 'UP'" class="i-lucide:circle-check" />
            <i v-else-if="currentState === 'DOWN'" class="i-lucide:triangle-alert" />
            <i v-else class="i-lucide:clock" />
          </div>
          <div class="state-copy">
            <span class="eyebrow">当前服务状态</span>
            <h1>{{ statusCopy.title }}</h1>
            <p>{{ statusCopy.description }}</p>
            <small>{{ currentDurationText }}</small>
          </div>
          <div class="state-meta">
            <span>最近检查 · 每分钟更新</span>
            <strong>{{ formatDateTime(summary?.lastCheckedAt) }}</strong>
          </div>
        </section>

        <p v-if="loadError" class="inline-warning" role="alert">
          部分状态数据暂时无法刷新，页面正在显示最后一次成功获取的结果。
        </p>

        <section class="history-card">
          <div class="section-heading">
            <h2>最近 {{ HISTORY_DAYS }} 天运行记录</h2>
            <div class="legend" aria-label="状态图例">
              <span><i class="up" />正常</span>
              <span><i class="down" />存在异常</span>
              <span><i class="no-data" />暂无数据</span>
            </div>
          </div>
          <section class="summary-grid" aria-label="服务可用率汇总">
            <article class="summary-card">
              <span>服务可用率</span>
              <strong>{{ uptimeText }}</strong>
              <small>按已记录运行区间的实际时长计算</small>
            </article>
            <article class="summary-card">
              <span>已监控时长</span>
              <strong>{{ formatDuration(hasCoverage ? summary?.monitoredSeconds : undefined) }}</strong>
              <small>仅统计此窗口内实际监控的时长</small>
            </article>
            <article class="summary-card">
              <span>累计异常时长</span>
              <strong>{{ formatDuration(hasCoverage ? summary?.downtimeSeconds : undefined) }}</strong>
              <small>包含重启后根据心跳缺口补录的区间</small>
            </article>
          </section>

          <div v-if="daily.length" class="daily-track" role="group" aria-label="按方向键查看日期，回车筛选" @mouseleave="hideDay">
            <button
              v-for="(item, index) in daily"
              :key="item.date"
              type="button"
              class="day-cell"
              :class="[
                `is-${item.status.toLowerCase().replace('_', '-')}`,
                { 'is-selected': selectedDate === item.date },
              ]"
              :tabindex="tabDate === item.date ? 0 : -1"
              :aria-label="dailyTitle(item)"
              :aria-pressed="selectedDate === item.date"
              :style="dailyCellStyle(item)"
              @mouseenter="previewDay(item, $event)"
              @pointerdown="previewDay(item, $event)"
              @focus="previewDay(item, $event)"
              @blur="hideDay"
              @keydown.esc="dismissDay(item.date)"
              @keydown="moveDay($event, index)"
              @click="selectDay(selectedDate === item.date ? null : item.date)"
            />
            <span
              v-if="hoveredDay"
              class="day-tooltip"
              aria-hidden="true"
              :style="{ '--hint-x': `${hintX}px`, 'bottom': `${hintY}px` }"
            >{{ dailyTitle(hoveredDay) }}</span>
          </div>
          <p v-else class="no-records">
            暂无每日记录
          </p>
          <div v-if="daily.length" class="track-labels">
            <span>{{ daily.at(0)?.date ?? '—' }}</span>
            <span>{{ daily.at(-1)?.date ?? '—' }}</span>
          </div>
        </section>

        <section class="day-detail" aria-label="分时明细" :aria-busy="minuteLoading">
          <div class="section-heading">
            <h2>{{ detailDate }} · {{ selectedDate ? '所选日期' : '今日' }}</h2>
            <el-button v-if="selectedDate" type="primary" plain :auto-insert-space="false" class="clear-date-filter" @click="selectDay(null)">
              查看全部
            </el-button>
          </div>
          <p v-if="minuteLoading" role="status" class="no-records">
            正在读取当天运行记录…
          </p>
          <div v-else-if="minuteFailed" role="alert" class="day-preview">
            <span>当天分钟记录读取失败</span>
            <el-button @click="selectDay(selectedDate)">
              重试
            </el-button>
          </div>
          <template v-else>
            <section ref="trackRegion" class="availability-track" aria-label="全天运行时间轴" tabindex="-1">
              <div class="track-key">
                <span><i class="key-up" />正常 {{ timeline.counts.UP }} 分钟</span>
                <span><i class="key-down" />异常 {{ timeline.counts.DOWN }} 分钟</span>
                <span><i class="key-empty" />未采样 {{ timeline.counts.NO_DATA }} 分钟</span>
              </div>
              <svg viewBox="0 0 1440 1" preserveAspectRatio="none" role="img" :aria-label="`${detailDate} 全天运行时间轴，${anomalyCount} 段异常，${timeline.counts.NO_DATA} 分钟未采样`">
                <rect
                  v-for="run in timeline.runs"
                  :key="run.start"
                  :x="run.start"
                  :width="run.end - run.start"
                  height="1"
                  :class="`track-${run.status}`"
                  @click="run.status === 'DOWN' && selectRun(run.start, run.end)"
                >
                  <title>{{ minuteLabel(run.start) }}–{{ minuteLabel(run.end) }} · {{ stateLabels[run.status] }}</title>
                </rect>
                <rect
                  v-if="selectedTrackEvent"
                  class="track-selected"
                  :x="selectedTrackEvent.range.start"
                  :width="selectedTrackEvent.range.end - selectedTrackEvent.range.start"
                  height="1"
                  vector-effect="non-scaling-stroke"
                  aria-hidden="true"
                />
              </svg>
              <div class="track-axis" aria-hidden="true">
                <span
                  v-for="tick in tickMinutes"
                  :key="tick"
                  class="hour-tick"
                  :class="{ 'is-major': tick % 360 === 0 }"
                  :style="{ left: `${tick * 100 / DAY_MINUTES}%` }"
                >
                  <span v-if="tick % 180 === 0">{{ minuteLabel(tick) }}</span>
                </span>
              </div>
              <div v-if="selectedTrackEvent" class="track-selection">
                <span role="status">已定位：{{ selectedEventTitle }}</span>
                <el-button text type="primary" @click="revealSelectedEvent">
                  查看下方事件
                </el-button>
                <el-button text @click="selectedEventKey = undefined">
                  取消定位
                </el-button>
              </div>
              <p v-if="timeline.counts.NO_DATA === DAY_MINUTES" class="track-hint">
                当天暂无有效采样。
              </p>
            </section>
          </template>

          <section class="incidents-card linked-incidents" aria-label="异常运行区间">
            <div class="section-heading">
              <h2>{{ selectedDate ? `${selectedDate} 异常运行区间` : '异常运行区间' }}</h2>
              <span class="event-count">{{ eventRows.length }} 条</span>
            </div>
            <div v-if="eventRows.length" ref="eventList" class="incident-list">
              <article v-for="row in eventRows" :key="row.key" class="incident-row" :class="{ 'is-located': selectedTrackEvent?.key === row.key }" :data-source="row.source">
                <span class="incident-marker" aria-hidden="true" />
                <template v-if="row.source === 'record'">
                  <div class="incident-copy">
                    <div>
                      <strong>{{ row.incident.reason }}</strong>
                      <span v-if="row.incident.ongoing" class="ongoing-tag">处理中</span>
                    </div>
                    <p>
                      {{ formatDateTime(row.incident.startedAt) }}
                      <span>至</span>
                      {{ row.incident.ongoing ? '仍在持续' : formatDateTime(row.incident.endedAt) }}
                    </p>
                  </div>
                  <strong class="incident-duration">{{ formatDuration(row.incident.durationSeconds) }}</strong>
                </template>
                <template v-else>
                  <div class="incident-copy">
                    <strong>分钟采样异常</strong>
                    <p>{{ detailDate }} {{ minuteLabel(row.start) }}–{{ minuteLabel(row.end) }} · 暂无对应事件，实际中断时长未知</p>
                  </div>
                  <strong class="incident-duration">{{ row.end - row.start }} 个异常分钟</strong>
                </template>
                <el-button
                  v-if="canLocate(row)" class="incident-locate" text type="primary"
                  :data-event-key="row.key" :aria-pressed="selectedTrackEvent?.key === row.key" @click="selectTrackEvent(row)"
                >
                  在时间轴定位
                </el-button>
                <el-button v-else-if="eventDay(row)" class="incident-locate" text type="primary" @click="revealEventDay(row)">
                  查看当天
                </el-button>
              </article>
            </div>
            <p v-else class="no-records">
              {{ minuteFailed || minuteLoading ? '暂无事件记录，分钟数据尚未取得。' : '没有异常事件记录' }}
            </p>
          </section>
        </section>
      </template>

      <footer class="status-footer">
        <span>MRR 服务状态</span>
        <span>页面每 60 秒自动刷新当前状态</span>
      </footer>
    </div>
  </main>
</template>

<style scoped>
.status-page {
  min-height: 100vh;
  padding: var(--mrr-space-8) var(--mrr-space-5) var(--mrr-space-6);
  color: var(--mrr-foreground);
  background: var(--mrr-app-shell-bg);
}

.status-shell {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-page-gap);
  width: min(1152px, 100%);
  margin: 0 auto;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.status-header,
.section-heading,
.state-panel,
.incident-row,
.status-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.status-header {
  gap: var(--mrr-space-6);
}

.brand {
  display: inline-flex;
  gap: var(--mrr-space-3);
  align-items: center;
  color: inherit;
  text-decoration: none;
}

.brand-mark {
  display: block;
  flex: none;
  width: 40px;
  height: 40px;
}

.brand-mark img {
  display: block;
  width: 100%;
  height: 100%;
}

.brand > span:last-child {
  display: grid;
  gap: 2px;
}

.brand strong {
  font-size: var(--mrr-font-size-lg);
}

.brand small,
.state-copy small,
.summary-card small,
.status-footer,
.track-labels {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.refresh-button.el-button {
  padding: 0 var(--mrr-space-3);
  background: var(--mrr-card);
  border-radius: var(--mrr-radius-lg);
  box-shadow: var(--mrr-shadow-xs);
}

.refresh-button.el-button.is-disabled {
  cursor: wait;
  opacity: 0.65;
}

.spinning {
  animation: spin var(--mrr-motion-loop) linear infinite;
}

.state-panel,
.history-card,
.day-detail,
.incidents-card {
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
}

.state-panel {
  gap: var(--mrr-space-5);
  min-height: 132px;
  padding: var(--mrr-card-inset);
  overflow: hidden;
}

.state-panel.is-up {
  color: var(--mrr-tone-success-ink);

  --state-tint: var(--mrr-tone-success-soft);
}

.state-panel.is-down {
  color: var(--mrr-tone-danger-ink);

  --state-tint: var(--mrr-tone-danger-soft);
}

.state-panel.is-no-data {
  color: var(--mrr-muted-foreground);
}

.state-icon {
  display: grid;
  flex: 0 0 58px;
  place-items: center;
  width: 58px;
  height: 58px;
  font-size: 34px;
  background: var(--state-tint, var(--mrr-workspace-bg));
  border-radius: var(--mrr-radius-2xl);
}

.state-copy {
  flex: 1;
  min-width: 0;
}

.eyebrow {
  display: block;
  margin-bottom: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  font-weight: 700;
  color: inherit;
  letter-spacing: 0.06em;
}

.state-copy h1,
.section-heading h2 {
  margin: 0;
  color: var(--mrr-foreground);
  letter-spacing: -0.025em;
}

.state-copy h1 {
  font-size: clamp(var(--mrr-font-size-title-compact), 4vw, var(--mrr-font-size-title));
}

.state-copy p,
.section-heading p {
  margin: var(--mrr-space-2) 0 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.65;
  color: var(--mrr-muted-foreground);
}

.state-copy small {
  display: block;
  margin-top: var(--mrr-space-2);
}

.state-meta {
  display: grid;
  gap: 5px;
  min-width: 184px;
  padding-left: var(--mrr-space-5);
  border-left: 1px solid var(--mrr-border);
}

.state-meta span {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.state-meta strong {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-foreground);
}

.loading-panel {
  justify-content: flex-start;
  color: var(--mrr-primary);
}

.loading-dot {
  width: 16px;
  height: 16px;
  background: currentcolor;
  border-radius: 50%;
  box-shadow: 0 0 0 8px var(--mrr-tone-primary-soft);
  animation: pulse var(--mrr-motion-loop-soft) ease-in-out infinite;
}

.loading-panel p {
  margin: 5px 0 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.inline-warning {
  padding: var(--mrr-space-3);
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-tone-warning-ink);
  background: var(--mrr-tone-warning-soft);
  border: 1px solid var(--mrr-tone-warning-border);
  border-radius: var(--mrr-radius-lg);
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  padding-block: var(--mrr-space-5);
  margin-top: var(--mrr-space-4);
  border-top: 1px solid var(--mrr-border);
}

.summary-card {
  display: grid;
  gap: var(--mrr-space-2);
  align-content: start;
}

.summary-card + .summary-card {
  padding-inline-start: var(--mrr-space-5);
  border-inline-start: 1px solid var(--mrr-border);
}

.summary-card > span {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.summary-card strong {
  font-size: var(--mrr-font-size-metric);
  color: var(--mrr-foreground);
  letter-spacing: -0.03em;
}

.history-card,
.day-detail,
.incidents-card {
  padding: var(--mrr-card-inset);
}

.no-records,
.day-preview,
.event-count {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.event-count {
  flex: none;
}

.no-records {
  padding: var(--mrr-space-5) 0;
  text-align: center;
}

.day-preview {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-space-3);
  margin-top: var(--mrr-space-3);
  background: var(--mrr-workspace-bg);
  border-radius: var(--mrr-radius-md);
}

.day-preview > :first-child {
  font-weight: 550;
  color: var(--mrr-foreground);
}

.section-heading {
  gap: var(--mrr-space-3);
  align-items: center;
}

.section-heading h2 {
  font-size: var(--mrr-font-size-lg);
}

.legend {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  justify-content: flex-end;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.legend span {
  display: inline-flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.legend i {
  width: 9px;
  height: 9px;
  border-radius: 3px;
}

.legend .up,
.day-cell.is-up {
  background: var(--mrr-tone-success);
}

.legend .down,
.day-cell.is-down {
  background: var(--mrr-tone-danger);
}

.legend .no-data,
.day-cell.is-no-data {
  background: var(--mrr-border);
}

.day-cell.is-down {
  background-image: repeating-linear-gradient(135deg, transparent 0 4px, rgb(0 0 0 / 16%) 4px 6px);
  opacity: var(--day-down-opacity, 1);
}

.day-tooltip {
  position: absolute;
  left: clamp(0px, calc(var(--hint-x) - 130px), max(0px, 100% - 260px));
  z-index: 3;
  box-sizing: border-box;
  width: min(260px, 100%);
  padding: var(--mrr-space-2) var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  line-height: 1.55;
  color: var(--mrr-foreground);
  pointer-events: none;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  box-shadow: var(--mrr-shadow-sm);
}

.daily-track {
  --status-day-size: 32px;

  position: relative;
  display: grid;
  grid-template-columns: repeat(30, minmax(0, var(--status-day-size)));
  gap: 5px;
}

.day-cell {
  width: 100%;
  min-width: 0;
  height: 0;
  padding: 0 0 100%;
  cursor: pointer;
  border: 0;
  border-radius: 4px;
  transition: box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out);
}

@supports (aspect-ratio: 1) {
  .day-cell {
    height: auto;
    aspect-ratio: 1;
    padding-bottom: 0;
  }
}

.day-cell.is-selected,
.day-cell:focus-visible {
  z-index: 1;
  outline: 2px solid var(--mrr-foreground);
  outline-offset: 1px;
  opacity: 1;
}

.day-cell:hover {
  box-shadow: inset 0 0 0 2px var(--mrr-foreground);
}

.availability-track {
  margin-top: var(--mrr-space-4);
}

.availability-track svg {
  display: block;
  width: 100%;
  height: 24px;
  margin-block: var(--mrr-space-3) var(--mrr-space-2);
  overflow: hidden;
  border-radius: var(--mrr-radius-sm);
}

.track-UP { fill: var(--mrr-tone-success); }
.track-DOWN { cursor: pointer; fill: var(--mrr-tone-danger); }
.track-NO_DATA { fill: var(--mrr-border); }
.key-up { background: var(--mrr-tone-success); }
.key-down { background: var(--mrr-tone-danger); }
.key-empty { background: var(--mrr-border); }

.track-key {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) var(--mrr-space-3);
}

.track-key span {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
}

.track-key i {
  width: 9px;
  height: 9px;
  border-radius: 3px;
}

.track-key,
.track-axis,
.track-hint {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.track-axis {
  position: relative;
  height: 28px;
}

.hour-tick {
  position: absolute;
  top: 0;
  width: 0;
  height: 4px;
  border-left: 1px solid var(--mrr-muted-foreground);
}

.hour-tick.is-major {
  height: 8px;
}

.hour-tick > span {
  position: absolute;
  top: 10px;
  width: max-content;
  white-space: nowrap;
  transform: translateX(-50%);
}

.hour-tick:first-child > span {
  transform: none;
}

.hour-tick:last-child > span {
  transform: translateX(calc(-100% - 1px));
}

.track-selected {
  pointer-events: none;
  fill: none;
  stroke: var(--mrr-foreground);
  stroke-width: 2px;
}

.track-selection {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-sm);
}

.linked-incidents {
  padding: var(--mrr-space-4) 0 0;
  margin-top: var(--mrr-space-4);
  border: 0;
  border-top: 1px solid var(--mrr-border);
  border-radius: 0;
  box-shadow: none;
}

.incident-row.is-located {
  background: var(--mrr-workspace-bg);
}

.track-hint {
  margin: var(--mrr-space-2) 0 0;
}

.track-labels {
  display: flex;
  justify-content: space-between;
  margin-top: var(--mrr-space-2);
}

.clear-date-filter.el-button {
  flex: none;
  padding-inline: var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  border-radius: var(--mrr-radius-sm);
}

.incident-list {
  margin-top: var(--mrr-space-5);
  border-top: 1px solid var(--mrr-border);
}

.incident-row {
  gap: var(--mrr-space-3);
  padding: 17px 2px;
  border-bottom: 1px solid var(--mrr-border);
}

.incident-marker {
  flex: 0 0 9px;
  width: 9px;
  height: 9px;
  background: var(--mrr-tone-danger);
  border-radius: 50%;
  box-shadow: 0 0 0 5px var(--mrr-tone-danger-soft);
}

.incident-copy {
  flex: 1;
  min-width: 0;
}

.incident-copy > div {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.incident-copy strong,
.incident-duration {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-foreground);
}

.incident-copy p {
  margin: 5px 0 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.incident-copy p span {
  margin: 0 5px;
}

.ongoing-tag {
  padding: 2px var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-tone-danger);
  background: var(--mrr-tone-danger-soft);
  border-radius: var(--mrr-radius-pill);
}

.incident-duration {
  flex: none;
}

.status-footer {
  gap: var(--mrr-space-3);
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

@keyframes pulse {
  50% { opacity: 0.65; transform: scale(0.8); }
}

@media (max-width: 920px) {
  .daily-track {
    grid-template-columns: repeat(15, minmax(0, var(--status-day-size)));
  }
}

@media (max-width: 760px) {
  .status-page {
    padding: var(--mrr-space-4) var(--mrr-space-3);
  }

  .state-panel {
    flex-wrap: wrap;
    gap: var(--mrr-space-3);
    padding: var(--mrr-card-inset-compact);
  }

  .state-meta {
    display: flex;
    flex-wrap: wrap;
    gap: var(--mrr-space-2);
    justify-content: space-between;
    width: 100%;
    padding: var(--mrr-space-3) 0 0;
    border-top: 1px solid var(--mrr-border);
    border-left: 0;
  }

  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--mrr-space-3);
    padding-block: var(--mrr-space-3);
  }

  .summary-card:first-child {
    grid-column: 1 / -1;
  }

  .summary-card + .summary-card {
    padding: 0;
    border: 0;
  }

  .summary-card:not(:first-child) strong {
    font-size: var(--mrr-font-size-lg);
  }

  .section-heading {
    flex-wrap: wrap;
  }

  .legend {
    justify-content: flex-start;
  }
}

@media (max-width: 560px) {
  .status-header {
    gap: var(--mrr-space-2);
  }

  .brand small {
    display: none;
  }

  .state-icon {
    flex-basis: 40px;
    align-self: flex-start;
    width: 40px;
    height: 40px;
    font-size: 24px;
    border-radius: var(--mrr-radius-lg);
  }

  .history-card,
  .day-detail,
  .incidents-card {
    padding: var(--mrr-card-inset-compact);
  }

  .daily-track {
    grid-template-columns: repeat(10, minmax(0, var(--status-day-size)));
    gap: 4px;
  }

  .hour-tick:not(.is-major) > span {
    display: none;
  }

  .incident-row {
    display: grid;
    grid-template-columns: 9px minmax(0, 1fr);
    align-items: start;
  }

  .incident-marker {
    margin-top: 5px;
  }

  .incident-duration,
  .incident-locate {
    grid-column: 2;
  }

  .linked-incidents {
    padding: var(--mrr-space-4) 0 0;
  }

  .incident-copy > div,
  .status-footer {
    flex-wrap: wrap;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spinning,
  .loading-dot {
    animation: none;
  }

  .day-cell {
    transition: none;
  }
}
</style>
