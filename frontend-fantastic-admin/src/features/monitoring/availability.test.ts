import { describe, expect, it } from 'vitest'
import { isStatusSummary, observedAvailability, validDailyHistory, validIncidents, validMinuteSamples } from './availability'

describe('公开状态与监控摘要的展示边界', () => {
  it('只接受支持的状态、有效时区与有效的服务端日期', () => {
    expect(isStatusSummary(null)).toBe(false)
    expect(isStatusSummary({ currentStatus: 'UP' })).toBe(true)
    expect(isStatusSummary({ currentStatus: 'DOWN', zoneId: 'Asia/Shanghai' })).toBe(true)
    expect(isStatusSummary({ currentStatus: 'NO_DATA', monitoringEnabled: false })).toBe(true)
    expect(isStatusSummary({ currentStatus: 'NO_DATA', zoneId: 'Invalid/Zone' })).toBe(false)
    expect(isStatusSummary({ currentStatus: 'UP', rangeEndedAt: 'invalid' })).toBe(false)
    expect(isStatusSummary({ currentStatus: 'OK' })).toBe(false)
  })

  it('没有覆盖时隐藏零值，真实零值和全部中断可以显示', () => {
    expect(observedAvailability({ monitoredSeconds: 0, downtimeSeconds: 0, uptimePercentage: 100 }))
      .toEqual({ monitored: undefined, downtime: undefined, uptime: '暂无数据' })
    expect(observedAvailability({ monitoredSeconds: 60, downtimeSeconds: 0, uptimePercentage: 100 }))
      .toEqual({ monitored: 60, downtime: 0, uptime: '100.000%' })
    expect(observedAvailability({ monitoredSeconds: 60, downtimeSeconds: 60, uptimePercentage: 0 }))
      .toEqual({ monitored: 60, downtime: 60, uptime: '0.000%' })
  })

  it('异常时长和越界百分比不参与展示，仍保留有效字段', () => {
    for (const rate of [Number.NaN, Number.POSITIVE_INFINITY, -1, 100.001, null]) {
      expect(observedAvailability({ monitoredSeconds: 60, downtimeSeconds: 10, uptimePercentage: rate }))
        .toEqual({ monitored: 60, downtime: 10, uptime: '暂无数据' })
    }
    for (const seconds of [Number.NaN, -1, 61]) {
      expect(observedAvailability({ monitoredSeconds: 60, downtimeSeconds: seconds, uptimePercentage: 99.7123 }))
        .toEqual({ monitored: 60, downtime: undefined, uptime: '99.712%' })
    }
  })

  it('无效日期、重复日期、错误事件行不能替换已有记录', () => {
    const day = { date: '2026-06-10', status: 'NO_DATA' }
    expect(validDailyHistory([day])).toBe(true)
    expect(validDailyHistory([day, day])).toBe(false)
    expect(validDailyHistory([{ ...day, date: '2026-02-30' }])).toBe(false)
    expect(validDailyHistory([null])).toBe(false)
    expect(validIncidents([{ startedAt: '2026-06-10T05:30:00Z' }])).toBe(true)
    expect(validIncidents([{}])).toBe(false)
    expect(validIncidents([null])).toBe(false)
    expect(validIncidents([])).toBe(true)
    expect(validMinuteSamples([null])).toBe(false)
    expect(validMinuteSamples([{ startedAt: '2026-06-10T05:30:00Z' }])).toBe(false)
    expect(validMinuteSamples([{ startedAt: '2026-06-10T05:30:00Z', status: 'NO_DATA' }])).toBe(true)
  })
})
