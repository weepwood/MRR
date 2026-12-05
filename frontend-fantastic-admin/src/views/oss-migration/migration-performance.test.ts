import { describe, expect, it } from 'vitest'
import { migrationPerformance } from './migration-performance'

describe('自动迁移效率口径', () => {
  const job = { status: 'running', activeProcessingMs: 20000, processedImages: 22, failedImages: 2, processedBytes: 20971520, currentArchiveTotal: 100, currentArchiveMigrated: 40 }
  it('uses successful attempts and measured active time, never a fabricated global ETA', () => {
    expect(migrationPerformance(job)).toEqual({ imagesPerSecond: 1, bytesPerSecond: 1048576, activeDuration: '20 秒', estimatedRemaining: '约 1 分 0 秒' })
  })
  it('suppresses estimates for paused, retry-wait, insufficient sample and old jobs', () => {
    for (const item of [{ ...job, status: 'paused' }, { ...job, nextRetryAt: '2026-12-04T01:02:03Z' }, { ...job, pauseRequested: true }, { ...job, processedImages: 3 }, undefined]) {
      expect(migrationPerformance(item).estimatedRemaining).toBe('—')
    }
    expect(migrationPerformance(undefined).imagesPerSecond).toBeUndefined()
  })
})
