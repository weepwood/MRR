import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp } from 'vue'
import { usePublicStatus } from './use-public-status'

const api = vi.hoisted(() => ({
  getSystemStatusSummary: vi.fn(),
  getDailySystemAvailability: vi.fn(),
  getMinuteSystemAvailability: vi.fn(),
  getSystemStatusIncidents: vi.fn(),
}))
vi.mock('@/api/modules/system-status', () => api)
vi.mock('vue-router', () => ({ useRouter: () => ({ resolve: () => ({ href: '/home' }) }) }))
vi.mock('@/utils/composables/useVisibleInterval', () => ({ default: vi.fn() }))

const dates = ['2026-05-01', '2026-05-02', '2026-05-03']
const days = dates.map(date => ({ date, status: 'UP' as const, monitoredSeconds: 3600, downtimeSeconds: 0 }))
const summary = {
  currentStatus: 'UP',
  zoneId: 'UTC',
  rangeEndedAt: '2026-05-03T18:00:00Z',
  currentStatusSince: '2026-05-03T17:00:00Z',
}
const sample = (date: string) => ({ startedAt: `${date}T02:00:00Z`, status: 'DOWN' })
const flush = () => new Promise<void>(resolve => setTimeout(resolve, 0))
let app: ReturnType<typeof createApp>
let state: ReturnType<typeof usePublicStatus>
function mount() {
  app = createApp({
    setup() {
      state = usePublicStatus()
      return () => null
    },
  })
  app.mount(document.createElement('div'))
}

beforeEach(() => {
  vi.resetAllMocks()
  api.getSystemStatusSummary.mockResolvedValue({ data: summary })
  api.getDailySystemAvailability.mockResolvedValue({ data: days })
  api.getSystemStatusIncidents.mockResolvedValue({ data: [] })
  api.getMinuteSystemAvailability.mockImplementation(async date => ({ data: [sample(date)] }))
})
afterEach(() => {
  app.unmount()
  document.body.replaceChildren()
})

describe('public status history', () => {
  it('keeps the newest selection when older requests succeed or fail late', async () => {
    mount()
    await flush()
    expect(state.homeHref).toBe('/home')
    expect(state.detailDate.value).toBe(dates[2])
    expect(api.getDailySystemAvailability).toHaveBeenCalledWith(90)
    let resolveOld!: (v: unknown) => void
    let rejectOld!: (e: Error) => void
    api.getMinuteSystemAvailability.mockReturnValueOnce(new Promise((resolve) => { resolveOld = resolve }))
      .mockReturnValueOnce(new Promise((_, reject) => { rejectOld = reject }))
    const first = state.selectDay(dates[0])
    const second = state.selectDay(dates[2])
    await state.selectDay(dates[1])
    resolveOld({ data: [] })
    rejectOld(new Error('late'))
    await Promise.all([first, second])
    expect(state.outages.value).toHaveLength(1)
    expect(state.detailDate.value).toBe(dates[1])
    expect(state.previousDay.value).toBe(dates[0])
    expect(state.nextDay.value).toBe(dates[2])
    expect(state.minuteFailed.value).toBe(false)
    expect(state.minuteLoading.value).toBe(false)
    await state.refreshCurrentStatus()
    expect(api.getMinuteSystemAvailability).toHaveBeenCalledTimes(4)
    await state.refreshCurrentStatus(true)
    expect(api.getMinuteSystemAvailability).toHaveBeenCalledTimes(5)
  })

  it('recovers from initial failure, preserves only same-day snapshots and clears them on rollover', async () => {
    api.getSystemStatusSummary.mockResolvedValueOnce({ data: { currentStatus: 'invalid' } })
    mount()
    await state.refreshCurrentStatus()
    await flush()
    expect(state.initialFailed.value).toBe(true)
    expect(state.statusCopy.value.title).toContain('暂时无法确认')
    await state.refreshCurrentStatus()
    expect(state.initialFailed.value).toBe(false)
    expect(state.lastSample.value?.status).toBe('DOWN')
    api.getDailySystemAvailability.mockResolvedValueOnce({ data: [days[0], days[0]] })
    api.getSystemStatusIncidents.mockRejectedValueOnce(new Error('down'))
    api.getMinuteSystemAvailability.mockResolvedValueOnce({ data: [{ status: 'invalid' }] })
    const refresh = state.refreshCurrentStatus()
    await state.refreshCurrentStatus()
    await refresh
    expect(state.minuteStale.value).toBe(true)
    expect(state.incidentsStale.value).toBe(true)
    expect(state.dailyStale.value).toBe(true)
    expect(state.daily.value).toEqual(days)
    expect(state.outages.value).toHaveLength(1)
    api.getSystemStatusSummary.mockResolvedValueOnce({ data: { ...summary, rangeEndedAt: '2026-05-04T00:01:00Z' } })
    api.getMinuteSystemAvailability.mockRejectedValueOnce(new Error('unavailable'))
    await state.refreshCurrentStatus()
    expect(state.detailDate.value).toBe('2026-05-04')
    expect(state.minuteFailed.value).toBe(true)
    expect(state.minuteStale.value).toBe(false)
    expect(state.outages.value).toHaveLength(0)
    expect(state.refreshing.value).toBe(false)
  })

  it('filters incidents to the selected day and refreshes calendar navigation and hints', async () => {
    api.getSystemStatusIncidents.mockResolvedValue({ data: [
      { startedAt: '2026-05-01T23:59:00Z', endedAt: '2026-05-02T00:03:00Z', ongoing: false, durationSeconds: 240, reason: 'network' },
      { startedAt: '2026-05-03T08:00:00Z', ongoing: true, durationSeconds: 5, reason: 'network' },
    ] })
    mount()
    await flush()
    expect(state.eventGroups.value.some(group => group.canOpen)).toBe(true)
    await state.selectDay(dates[1])
    expect(state.eventGroups.value.map(group => group.date)).toEqual([dates[1]])
    const track = document.createElement('div')
    track.style.gridTemplateColumns = '10px 10px'
    document.body.append(track)
    const cells = days.map(() => track.appendChild(document.createElement('button')))
    cells[0].onfocus = event => state.previewDay(days[0], event)
    cells[0].onkeydown = event => state.moveDay(event, 0)
    cells[0].focus()
    expect(state.tabDate.value).toBe(dates[0])
    expect(state.hoveredDay.value).toEqual(days[0])
    expect(state.hintY.value).toBe(8)
    state.dismissDay(dates[0])
    cells[0].dispatchEvent(new FocusEvent('focus'))
    expect(state.hoveredDay.value).toBeUndefined()
    cells[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown' }))
    expect(document.activeElement).toBe(cells[2])
    state.leaveDay()
    expect(state.tabDate.value).toBe(dates[1])
    expect(state.dailyTitle(days[0])).toContain('可用率')
    expect(state.dailyTitle({ ...days[0], status: 'NO_DATA' })).toContain('暂无数据')
    expect(state.formatDateTime(null)).toBe('暂无数据')
    expect(state.formatDateTime(summary.rangeEndedAt)).toBe('2026-05-03 18:00:00')
  })

  it.each([
    [{ monitoringEnabled: false }, '监测已停用'],
    [{ heartbeatExpired: true }, '心跳已超时'],
    [{ frontendChecked: false }, '已监测的服务'],
    [{}, '所有服务正常'],
    [{ currentStatus: 'DOWN' }, '存在异常'],
    [{ currentStatus: 'NO_DATA' }, '正在收集'],
  ])('reports the correct state for %o', async (change, title) => {
    api.getSystemStatusSummary.mockResolvedValueOnce({ data: { ...summary, ...change } })
    mount()
    await flush()
    expect(state.statusCopy.value.title).toContain(title)
    expect(state.currentDurationText.value).toContain('已持续')
  })
})
