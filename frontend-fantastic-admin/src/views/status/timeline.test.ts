import type { SystemStatusIncident } from '@/api/modules/system-status'
import { describe, expect, it } from 'vitest'
import { buildEventRows, buildTimeline, DAY_MINUTES, formatIncidentRange, minuteLabel, overlapsRun, snapshotIncident } from './timeline'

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

describe('unified availability rows', () => {
  const down = [{ start: 0, end: 6, status: 'DOWN' as const }]
  const event: SystemStatusIncident = { startedAt: '2026-05-15T00:01:38', endedAt: '2026-05-15T00:02:00', durationSeconds: 22, ongoing: false, reason: 'test' }

  it('keeps seconds intact and splits off only missing minute evidence', () => {
    const rows = buildEventRows(date, down, [event])
    expect(rows).toMatchObject([
      { source: 'sample', start: 2, end: 6 },
      { source: 'record', incident: event },
      { source: 'sample', start: 0, end: 1 },
    ])
  })

  it('does not collapse multiple events in one minute, or duplicate a covered sample', () => {
    const other = { ...event, startedAt: '2026-05-15T00:01:00', endedAt: '2026-05-15T00:01:10', durationSeconds: 10 }
    expect(buildEventRows(date, [{ start: 1, end: 2, status: 'DOWN' }], [event, other])).toMatchObject([{ incident: event }, { incident: other }])
  })

  it('honours midnight boundaries and ongoing events; no sample rows without observations', () => {
    const previous = { ...event, startedAt: '2026-05-14T23:59:38', endedAt: '2026-05-15T00:00:00' }
    const ongoing = { ...event, endedAt: null, ongoing: true }
    expect(buildEventRows(date, down, [previous, ongoing])).toMatchObject([{ incident: ongoing }, { start: 0, end: 1 }, { incident: previous }])
    expect(buildEventRows(date, [], [previous])).toMatchObject([{ incident: previous }])
    expect(buildEventRows(date, [{ start: 0, end: 1440, status: 'NO_DATA' }], [])).toEqual([])
  })
})

describe('incident range in the history dialog', () => {
  const outage: SystemStatusIncident = {
    startedAt: '2026-05-15T00:01:38',
    endedAt: '2026-05-15T00:02:00',
    reason: 'sample fixture',
    durationSeconds: 22,
    ongoing: false,
  }
  it('keeps seconds and prints the date only when absent from the heading', () => {
    expect(formatIncidentRange(outage, date)).toBe('00:01:38 至 00:02:00')
    expect(formatIncidentRange(outage, null)).toBe('2026-05-15 00:01:38 至 00:02:00')
  })
  it('keeps both dates across midnight', () => {
    expect(formatIncidentRange({ ...outage, startedAt: '2026-05-14T23:58:00' }, date)).toBe('2026-05-14 23:58:00 至 2026-05-15 00:02:00')
  })
  it('distinguishes ongoing events from missing timestamps', () => {
    expect(formatIncidentRange({ ...outage, endedAt: null, ongoing: true }, date)).toBe('00:01:38 至今')
    expect(formatIncidentRange({ ...outage, endedAt: null, ongoing: true }, '2026-05-16')).toBe('2026-05-15 00:01:38 至今')
    expect(formatIncidentRange({ ...outage, startedAt: '', endedAt: null }, date)).toBe('暂无数据 至 暂无数据')
  })
})

describe('按服务所在时区归属采样和事件', () => {
  it('同一秒在不同日历上正确归日，精确到午夜的结束时间不占用下一分钟', () => {
    const incident = { startedAt: '2026-05-14T16:00:20Z', endedAt: '2026-05-14T16:01:00Z', durationSeconds: 40, ongoing: false, reason: 'test' }
    const samples = [{ startedAt: '2026-05-14T16:00:00Z', status: 'DOWN' as const }]
    expect(buildTimeline(date, samples, 'UTC').counts.DOWN).toBe(0)
    const track = buildTimeline(date, samples, 'Asia/Shanghai')
    expect(track.cells[0]).toBe('DOWN')
    expect(buildEventRows(date, track.runs, [incident], 'Asia/Shanghai')).toHaveLength(1)
    expect(formatIncidentRange(incident, date, 'Asia/Shanghai')).toBe('00:00:20 至 00:01:00')
    expect(formatIncidentRange({ ...incident, observationLost: true }, date, 'Asia/Shanghai')).toContain('后续状态未知')
  })
})

it('事件读取失败时，旧的进行中记录不能遮住新出现的异常采样', () => {
  const incident = { startedAt: '2026-05-15T00:00:30Z', endedAt: null, durationSeconds: 30, ongoing: true, reason: 'test' }
  const frozen = snapshotIncident(incident)
  expect(incident.ongoing).toBe(true)
  expect(frozen).toMatchObject({ ongoing: false, observationLost: true, endedAt: '2026-05-15T00:01:00.000Z' })
  const rows = buildEventRows(date, [{ start: 0, end: 2, status: 'DOWN' }], [frozen], 'UTC')
  expect(rows[0]).toMatchObject({ source: 'sample', start: 1, end: 2 })
})
