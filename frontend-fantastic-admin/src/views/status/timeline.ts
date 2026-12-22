import type { MinuteSystemAvailability, SystemAvailabilityState, SystemStatusIncident } from '@/api/modules/system-status'
import dayjs from 'dayjs'

export const DAY_MINUTES = 24 * 60

export function minuteLabel(offset: number) {
  return [Math.floor(offset / 60), offset % 60].map(n => String(n).padStart(2, '0')).join(':')
}

export interface MinuteRun {
  start: number
  end: number
  status: SystemAvailabilityState
}

export function buildTimeline(date: string, samples: MinuteSystemAvailability[]) {
  // Use the same local calendar as the date filter. Never compact missing minutes.
  const cells = Array.from<SystemAvailabilityState>({ length: DAY_MINUTES }).fill('NO_DATA')
  for (const sample of samples) {
    const time = dayjs(sample.startedAt)
    if (!sample.startedAt || !time.isValid() || time.format('YYYY-MM-DD') !== date) { continue }
    const offset = time.hour() * 60 + time.minute()
    // A minute containing any observed failure stays marked, even for duplicate samples.
    if (sample.status === 'DOWN' || (sample.status === 'UP' && cells[offset] !== 'DOWN')) {
      cells[offset] = sample.status
    }
  }

  const runs: MinuteRun[] = []
  const counts = { UP: 0, DOWN: 0, NO_DATA: 0 }
  for (const [index, status] of cells.entries()) {
    counts[status]++
    const last = runs.at(-1)
    if (last?.status === status) { last.end++ }
    else { runs.push({ start: index, end: index + 1, status }) }
  }
  return { cells, counts, runs }
}

export function overlapsRun(incident: SystemStatusIncident, date: string, run: MinuteRun) {
  if (!incident.startedAt || (!incident.endedAt && !incident.ongoing)) { return false }
  const start = dayjs(incident.startedAt).valueOf()
  const end = incident.ongoing ? Infinity : dayjs(incident.endedAt).valueOf()
  const day = dayjs(date).startOf('day')
  return end > start && start < day.add(run.end, 'minute').valueOf() && end > day.add(run.start, 'minute').valueOf()
}

// Preserve server intervals exactly. Only unaccounted DOWN minutes become sample-only rows.
export function buildEventRows(date: string, runs: MinuteRun[], incidents: SystemStatusIncident[]) {
  type EventRow
    = | { source: 'record', at: number, incident: SystemStatusIncident, key: string }
      | { source: 'sample', at: number, start: number, end: number, key: string }

  const midnight = dayjs(date).startOf('day')
  const covered = new Int32Array(DAY_MINUTES + 1)
  const rows: EventRow[] = incidents.map((incident, index) => {
    const from = dayjs(incident.startedAt).valueOf()
    const until = incident.ongoing ? Infinity : incident.endedAt ? dayjs(incident.endedAt).valueOf() : Number.NaN
    if (incident.startedAt && until > from) {
      const start = Math.max(0, Math.floor((from - midnight.valueOf()) / 60_000))
      const end = Math.min(DAY_MINUTES, Math.ceil((until - midnight.valueOf()) / 60_000))
      if (start < end) {
        covered[start] = (covered[start] ?? 0) + 1
        covered[end] = (covered[end] ?? 0) - 1
      }
    }
    return { source: 'record', at: incident.startedAt && Number.isFinite(from) ? from : -Infinity, incident, key: `record-${incident.startedAt}-${index}` }
  })
  for (let i = 1; i < DAY_MINUTES; i++) {
    covered[i] = (covered[i] ?? 0) + (covered[i - 1] ?? 0)
  }
  for (const run of runs) {
    if (run.status !== 'DOWN') { continue }
    let cursor = run.start
    while (cursor < run.end) {
      if (covered[cursor]) {
        cursor++
        continue
      }
      const start = cursor
      while (cursor < run.end && !covered[cursor]) { cursor++ }
      rows.push({ source: 'sample', at: midnight.add(start, 'minute').valueOf(), start, end: cursor, key: `sample-${date}-${start}` })
    }
  }
  return rows.sort((a, b) => b.at - a.at)
}

export function formatIncidentRange(incident: SystemStatusIncident, selectedDate: string | null) {
  const start = dayjs(incident.startedAt)
  const end = dayjs(incident.endedAt)
  const hasStart = Boolean(incident.startedAt) && start.isValid()
  const hasEnd = Boolean(incident.endedAt) && end.isValid()
  const sameDay = hasStart && hasEnd && !incident.ongoing && start.isSame(end, 'day')
  const full = 'YYYY-MM-DD HH:mm:ss'
  const time = 'HH:mm:ss'
  const dateInHeading = (sameDay || incident.ongoing) && selectedDate === start.format('YYYY-MM-DD')
  const from = hasStart ? start.format(dateInHeading ? time : full) : '暂无数据'
  if (incident.ongoing) { return hasStart ? `${from} 至今` : '开始时间未知，仍在持续' }
  const to = hasEnd ? end.format(sameDay ? time : full) : '暂无数据'
  return `${from} 至 ${to}`
}
