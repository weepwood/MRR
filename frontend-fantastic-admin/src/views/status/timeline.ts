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
