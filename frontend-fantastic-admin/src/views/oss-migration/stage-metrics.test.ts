import { describe, expect, it } from 'vitest'
import { formatStageBytes, stageMetrics } from './stage-metrics'

const job = {
  observedAttempts: 4,
  processedImages: 5,
  sourceReadNanos: 1000000000,
  objectCheckNanos: 500000000,
  putNanos: 2000000000,
  databaseNanos: 500000000,
  rateWaitNanos: 0,
  sourceBytes: 400,
  putRequestedBytes: 300,
  putConfirmedBytes: 100,
  reusedBytes: 100,
}
describe('分阶段迁移观测', () => {
  it('separates logical PUT payload, acknowledged writes and reuse', () => {
    const metrics = stageMetrics(job)!
    expect(metrics.rows.map(row => row.share)).toEqual([25, 12.5, 50, 12.5, 0])
    expect(metrics.largest).toBe('OSS PUT 调用')
    expect(metrics.completeCoverage).toBe(false)
    expect(metrics.payloads.map(item => item.bytes)).toEqual([400, 300, 100, 100])
  })
  it('does not invent observations for historical or partial data', () => {
    expect(stageMetrics({ processedImages: 10 })).toBeUndefined()
    expect(stageMetrics({ ...job, sourceReadNanos: null })).toBeUndefined()
    expect(stageMetrics({ ...job, observedAttempts: 0 })).toBeUndefined()
    expect(formatStageBytes(null)).toBe('—')
    expect(formatStageBytes(0)).toBe('0 B')
    expect(formatStageBytes(1048576)).toBe('1.00 MiB')
  })
})
