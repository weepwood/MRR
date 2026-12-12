import type { SystemStatusIncident } from '@/api/modules/system-status'
import { describe, expect, it } from 'vitest'
import { buildTimeline, DAY_MINUTES, minuteLabel, overlapsRun } from './timeline'

const date = '2026-05-15'

describe('status timeline', () => {
  it('keeps sparse unordered observations on their clock minutes and does not bridge gaps', () => {
    const track = buildTimeline(date, [
      { startedAt: '2026-05-15T23:59:00', status: 'DOWN' },
      { startedAt: '2026-05-15T00:02:00', status: 'UP' },
      { startedAt: '2026-05-15T00:00:00', status: 'UP' },
      { startedAt: '2026-05-15T23:59:00', status: 'UP' },
      { startedAt: '2026-05-16T00:24:00', status: 'DOWN' },
      { startedAt: 'invalid', status: 'DOWN' },
    ])
    expect(track.counts).toEqual({ UP: 2, DOWN: 1, NO_DATA: 1437 })
    expect(track.runs.map(run => [run.start, run.end, run.status])).toEqual([
      [0, 1, 'UP'],
      [1, 2, 'NO_DATA'],
      [2, 3, 'UP'],
      [3, 1439, 'NO_DATA'],
      [1439, 1440, 'DOWN'],
    ])
    expect(minuteLabel(DAY_MINUTES)).toBe('24:00')
  })

  it('keeps a completely unobserved day unknown', () => {
    expect(buildTimeline(date, []).runs).toEqual([{ start: 0, end: DAY_MINUTES, status: 'NO_DATA' }])
  })

  it('links only intersecting incidents, including ongoing and sub-minute events', () => {
    const incident: SystemStatusIncident = { startedAt: '2026-05-14T21:00:00', endedAt: '2026-05-15T00:01:00', ongoing: false, durationSeconds: 10860, reason: 'test' }
    const run = { start: 1, end: 2, status: 'DOWN' } as const
    expect(overlapsRun(incident, date, run)).toBe(false)
    expect(overlapsRun({ ...incident, endedAt: '2026-05-15T00:01:03' }, date, run)).toBe(true)
    expect(overlapsRun({ ...incident, endedAt: null, ongoing: true }, date, run)).toBe(true)
    expect(overlapsRun({ ...incident, startedAt: '2026-05-15T00:02:00', ongoing: true }, date, run)).toBe(false)
  })
})
