import type { ShallowRef } from 'vue'
import type {
  DailySystemAvailability,
  MinuteSystemAvailability,
  SystemStatusIncident,
  SystemStatusSummary,
} from '@/api/modules/system-status'
import dayjs from 'dayjs'
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  getDailySystemAvailability,
  getMinuteSystemAvailability,
  getSystemStatusIncidents,
  getSystemStatusSummary,
} from '@/api/modules/system-status'
import useVisibleInterval from '@/utils/composables/useVisibleInterval'
import { formatDurationSeconds as formatDuration } from '@/utils/display-format'
import { buildEventRows, buildTimeline, eventTrackRange, minuteLabel } from './timeline'

/** 公共状态页的数据读取、刷新节奏与时间轴交互。 */
export function usePublicStatus(templateRefs: {
  eventList: Readonly<ShallowRef<HTMLElement | null>>
  trackRegion: Readonly<ShallowRef<HTMLElement | null>>
}) {
  const { eventList, trackRegion } = templateRefs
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

  const today = ref(currentDate())
  const detailDate = computed(() => selectedDate.value ?? today.value)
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
    if (summaryStale.value) {
      return {
        title: '暂时无法确认当前状态',
        description: `上次检查结果为「${stateLabels[currentState.value]}」，请稍后刷新。`,
      }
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
    return hasCoverage.value && typeof percentage === 'number' ? `${percentage.toFixed(3)}%` : '暂无数据'
  })

  const currentDurationText = computed(() => {
    const since = summary.value?.currentStatusSince
    if (!since || !dayjs(since).isValid()) {
      return '暂无持续时间数据'
    }
    return `当前状态已持续 ${formatDuration(Math.max(0, dayjs().diff(dayjs(since), 'second')))}`
  })

  let historyDate = ''
  async function refreshHistory() {
    const date = currentDate()
    const [days, events] = await Promise.allSettled([
      getDailySystemAvailability(HISTORY_DAYS),
      getSystemStatusIncidents(HISTORY_DAYS),
    ])
    dailyStale.value = days.status !== 'fulfilled' || !Array.isArray(days.value.data)
    incidentsStale.value = events.status !== 'fulfilled' || !Array.isArray(events.value.data)
    if (days.status === 'fulfilled' && Array.isArray(days.value.data)) {
      historyDate = date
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
      await Promise.all([refreshSummary(), refreshHistory(), selectDay(null)])
      initialFailed.value = !summary.value
    }
    finally {
      loading.value = false
    }
  }

  async function refreshSummary() {
    try {
      const { data } = await getSystemStatusSummary(HISTORY_DAYS)
      summaryStale.value = data == null
      if (data) { summary.value = data }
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
      // 自动刷新不覆盖正在查阅的历史日期。手动刷新同时校准日历和事件。
      await Promise.all([
        refreshSummary(),
        manual || dailyStale.value || incidentsStale.value || historyDate !== currentDate() ? refreshHistory() : undefined,
        minuteLoading.value || (!manual && selectedDate.value) ? undefined : selectDay(selectedDate.value, 'refresh'),
      ])
    }
    finally {
      refreshing.value = false
    }
  }

  function formatDateTime(value?: string | null) {
    return value && dayjs(value).isValid() ? dayjs(value).format('YYYY-MM-DD HH:mm:ss') : '暂无数据'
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

  const months = computed(() => [...new Set(daily.value.map(item => item.date.slice(0, 7)))])

  function dailyCellStyle(item: DailySystemAvailability) {
    return {
      '--calendar-row': months.value.indexOf(item.date.slice(0, 7)) + 1,
      '--calendar-column': Number(item.date.slice(-2)) + 1,
    }
  }

  async function selectDay(date: string | null, mode: 'select' | 'refresh' = 'select') {
    const requested = date ?? currentDate()
    // 只允许同日刷新沿用已有轨道。切日（包括跨午夜）失败时不能给旧轨道换日期。
    const keepTrack = mode === 'refresh' && !minuteFailed.value && requested === detailDate.value
    if (!keepTrack) {
      selectedEventKey.value = undefined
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
      minuteStale.value = keepTrack
      minuteFailed.value = !keepTrack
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
    // 按月排版时，同一列是相同的日号。月末和首尾不完整月份取最近的可见日期。
    function vertical(offset: number) {
      const current = daily.value[index]
      if (!current || columns !== 32) { return index + offset * columns }
      const month = months.value[months.value.indexOf(current.date.slice(0, 7)) + offset]
      if (!month) { return index }
      const desired = Number(current.date.slice(-2))
      let nearest = index
      let distance = Infinity
      daily.value.forEach((item, i) => {
        if (!item.date.startsWith(month)) { return }
        const difference = Math.abs(Number(item.date.slice(-2)) - desired)
        if (difference < distance) {
          distance = difference
          nearest = i
        }
      })
      return nearest
    }
    const targets: Record<string, number> = {
      ArrowLeft: index - 1,
      ArrowRight: index + 1,
      ArrowUp: vertical(-1),
      ArrowDown: vertical(1),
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
    stateLabels,
    tickMinutes,
    currentState,
    eventRows,
    anomalyCount,
    selectedEventKey,
    selectedTrackEvent,
    selectedEventTitle,
    canLocate,
    selectTrackEvent,
    revealSelectedEvent,
    selectRun,
    eventDay,
    revealEventDay,
    statusCopy,
    uptimeText,
    currentDurationText,
    formatDateTime,
    dailyTitle,
    dailyCellStyle,
    months,
    selectDay,
    moveDay,
    refreshCurrentStatus,
  }
}
