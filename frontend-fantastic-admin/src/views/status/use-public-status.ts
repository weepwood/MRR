import type {
  DailySystemAvailability,
  MinuteSystemAvailability,
  SystemStatusIncident,
  SystemStatusSummary,
} from '@/api/modules/system-status'
import dayjs from 'dayjs'
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  getDailySystemAvailability,
  getMinuteSystemAvailability,
  getSystemStatusIncidents,
  getSystemStatusSummary,
} from '@/api/modules/system-status'
import { buildEventRows, buildTimeline, snapshotIncident, statusTime } from '@/features/monitoring/timeline'
import useVisibleInterval from '@/utils/composables/useVisibleInterval'
import { formatDurationSeconds as formatDuration } from '@/utils/display-format'

/** 公共状态页的数据读取、刷新节奏与日期筛选。 */
export function usePublicStatus() {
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
  const summaryStale = ref(false)
  const dailyStale = ref(false)
  const incidentsStale = ref(false)
  const minuteStale = ref(false)
  const initialFailed = ref(false)
  const minuteLoading = ref(false)
  const minuteFailed = ref(false)
  const hoveredDay = ref<DailySystemAvailability>()
  const tabDate = computed(() => {
    const preferred = selectedDate.value
    return daily.value.some(item => item.date === preferred) ? preferred : daily.value.at(-1)?.date
  })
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

  const zone = computed(() => summary.value?.zoneId)
  const today = ref(currentDate())
  const detailDate = computed(() => selectedDate.value ?? today.value)
  const timeline = computed(() => buildTimeline(detailDate.value, minutes.value, zone.value))
  const stateLabels = { UP: '正常', DOWN: '异常', NO_DATA: '未采样' }
  let minuteRequestVersion = 0

  function currentDate() {
    return statusTime(zone.value && summary.value?.rangeEndedAt ? summary.value.rangeEndedAt : Date.now(), zone.value).format('YYYY-MM-DD')
  }

  const currentState = computed(() => summary.value?.currentStatus ?? 'NO_DATA')
  const filteredIncidents = computed(() => {
    const records = incidentsStale.value ? incidents.value.map(snapshotIncident) : incidents.value
    if (!selectedDate.value) {
      return records
    }

    const dayStart = dayjs.utc(selectedDate.value).startOf('day')
    const dayEnd = dayStart.add(1, 'day')
    return records.filter((incident) => {
      const incidentStart = statusTime(incident.startedAt, zone.value)
      const incidentEnd = statusTime(incident.ongoing ? summary.value?.rangeEndedAt ?? Date.now() : incident.endedAt, zone.value)
      return incidentEnd.isAfter(dayStart) && incidentStart.isBefore(dayEnd)
    })
  })
  const eventRows = computed(() => buildEventRows(
    detailDate.value,
    minuteLoading.value || minuteFailed.value ? [] : timeline.value.runs,
    filteredIncidents.value,
    zone.value,
  ))
  const outages = computed(() => timeline.value.runs.filter(run => run.status === 'DOWN'))
  const lastSample = computed(() => timeline.value.runs.filter(run => run.status !== 'NO_DATA').at(-1))
  const historyOpen = ref(false)
  const eventGroups = computed(() => {
    const groups = new Map<string, typeof eventRows.value>()
    for (const row of eventRows.value) {
      const date = selectedDate.value ?? (Number.isFinite(row.at) ? dayjs.utc(row.at).format('YYYY-MM-DD') : '日期未知')
      const rows = groups.get(date)
      if (rows) { rows.push(row) }
      else { groups.set(date, [row]) }
    }
    const dates = new Set(daily.value.map(item => item.date))
    return Array.from(groups, ([date, rows]) => ({ date, rows, canOpen: !selectedDate.value && dates.has(date) }))
  })

  function revealEventDay(date: string) {
    historyOpen.value = false
    void selectDay(date)
  }

  const statusCopy = computed(() => {
    if (summaryStale.value) {
      return {
        title: '暂时无法确认当前状态',
        description: `上次检查结果为「${stateLabels[currentState.value]}」，请稍后刷新。`,
      }
    }
    if (summary.value?.monitoringEnabled === false) {
      return { title: '服务监测已停用', description: '仅展示已记录的历史数据。' }
    }
    if (summary.value?.heartbeatExpired) {
      return { title: '服务心跳已超时', description: '暂时无法确认当前状态，等待下一次健康检查。' }
    }
    if (currentState.value === 'UP' && summary.value?.frontendChecked === false) {
      return { title: '已监测的服务正常运行', description: '后端与数据库检查正常，未配置前端健康检查。' }
    }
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
    return hasCoverage.value && typeof percentage === 'number' && Number.isFinite(percentage) ? `${percentage.toFixed(3)}%` : '暂无数据'
  })

  const currentDurationText = computed(() => {
    const since = summary.value?.currentStatusSince
    if (!since || !dayjs(since).isValid()) {
      return '暂无持续时间数据'
    }
    return `当前状态已持续 ${formatDuration(Math.max(0, dayjs(summary.value?.rangeEndedAt ?? Date.now()).diff(dayjs(since), 'second')))}`
  })

  async function refreshHistory() {
    const [days, events] = await Promise.allSettled([
      getDailySystemAvailability(HISTORY_DAYS),
      getSystemStatusIncidents(HISTORY_DAYS),
    ])
    dailyStale.value = days.status !== 'fulfilled' || !Array.isArray(days.value.data)
    incidentsStale.value = events.status !== 'fulfilled' || !Array.isArray(events.value.data)
    if (days.status === 'fulfilled' && Array.isArray(days.value.data)) {
      daily.value = days.value.data
      if (hoveredDay.value) { hoveredDay.value = daily.value.find(day => day.date === hoveredDay.value?.date) }
    }
    if (events.status === 'fulfilled' && Array.isArray(events.value.data)) {
      incidents.value = events.value.data
    }
  }

  async function loadAll() {
    loading.value = true
    try {
      await Promise.all([refreshSummary().then(() => selectDay(null)), refreshHistory()])
      initialFailed.value = !summary.value
    }
    finally {
      loading.value = false
    }
  }

  async function refreshSummary() {
    try {
      const { data } = await getSystemStatusSummary(HISTORY_DAYS)
      if (!data || !Object.hasOwn(stateLabels, data.currentStatus)) { throw new TypeError('无效的服务状态') }
      if (data.zoneId) { statusTime(Date.now(), data.zoneId) }
      summary.value = data
      summaryStale.value = false
    }
    catch {
      summaryStale.value = true
    }
  }

  async function refreshCurrentStatus(manual = false) {
    if (loading.value || refreshing.value) {
      return
    }
    if (initialFailed.value) {
      await loadAll()
      return
    }
    refreshing.value = true
    try {
      // 更新事件和日历时保留用户选择。摘要返回后用服务端日期决定是否已跨日。
      await Promise.all([refreshHistory(), refreshSummary().then(async () => {
        if (minuteLoading.value) { return }
        if (!manual && selectedDate.value && selectedDate.value !== currentDate() && !minuteFailed.value && !minuteStale.value) { return }
        await selectDay(selectedDate.value, 'refresh')
      })])
    }
    finally {
      refreshing.value = false
    }
  }

  function formatDateTime(value?: string | null) {
    return value && dayjs(value).isValid() ? statusTime(value, zone.value).format('YYYY-MM-DD HH:mm:ss') : '暂无数据'
  }

  function dailyTitle(item: DailySystemAvailability) {
    if (!item.monitoredSeconds || item.status === 'NO_DATA') { return `${item.date} · 暂无数据` }
    const availability = Number.isFinite(item.uptimePercentage) && typeof item.uptimePercentage === 'number'
      ? `${item.uptimePercentage.toFixed(3)}%`
      : '暂无数据'
    const downtimePercentage = item.monitoredSeconds
      ? `${(item.downtimeSeconds * 100 / item.monitoredSeconds).toFixed(3)}%`
      : '暂无数据'
    return `${item.date} · 可用率 ${availability} · 异常 ${downtimePercentage} · ${formatDuration(item.downtimeSeconds)}`
  }

  async function selectDay(date: string | null, mode: 'select' | 'refresh' = 'select') {
    const requested = date ?? currentDate()
    // 只允许同日刷新沿用已有采样。切日（包括跨午夜）失败时不能给旧数据换日期。
    const keepSamples = mode === 'refresh' && !minuteFailed.value && requested === detailDate.value
    if (!keepSamples) {
      minutes.value = []
      selectedDate.value = date
      if (!date) { today.value = requested }
      minuteLoading.value = true
      minuteFailed.value = false
      minuteStale.value = false
    }
    const requestVersion = ++minuteRequestVersion
    try {
      const response = await getMinuteSystemAvailability(requested)
      if (requestVersion !== minuteRequestVersion) { return }
      if (!Array.isArray(response.data)) { throw new TypeError('分时记录不可用') }
      minuteStale.value = false
      minutes.value = response.data
    }
    catch {
      if (requestVersion !== minuteRequestVersion) { return }
      minuteStale.value = keepSamples
      minuteFailed.value = !keepSamples
    }
    finally {
      if (requestVersion === minuteRequestVersion) { minuteLoading.value = false }
    }
  }

  const dayIndex = computed(() => daily.value.findIndex(item => item.date === detailDate.value))
  const previousDay = computed(() => daily.value[dayIndex.value - 1]?.date)
  const nextDay = computed(() => dayIndex.value < 0 ? undefined : daily.value[dayIndex.value + 1]?.date)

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

  return {
    homeHref,
    demoStatus,
    HISTORY_DAYS,
    summary,
    daily,
    selectedDate,
    loading,
    refreshing,
    summaryStale,
    dailyStale,
    incidentsStale,
    previousDay,
    nextDay,
    minuteStale,
    initialFailed,
    minuteLoading,
    minuteFailed,
    hoveredDay,
    tabDate,
    hasCoverage,
    hintX,
    hintY,
    previewDay,
    hideDay,
    dismissDay,
    detailDate,
    timeline,
    currentState,
    eventGroups,
    outages,
    lastSample,
    historyOpen,
    revealEventDay,
    statusCopy,
    uptimeText,
    currentDurationText,
    formatDateTime,
    dailyTitle,
    selectDay,
    moveDay,
    refreshCurrentStatus,
  }
}
