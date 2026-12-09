import { describe, expect, it } from 'vitest'
import { createMockArchiveHistory } from './archive-history'
import { lookupMockArchiveImages } from './archive-images'
import { createDemoClock } from './clock'
import { createDemoRecords } from './records'

describe('synthetic archive history', () => {
  it('seeds 12 real mock lookups and two empty results with distinct stable IDs', () => {
    const clock = createDemoClock(new Date('2026-12-08T12:00:00Z'))
    const { scans } = createDemoRecords(clock)
    const history = createMockArchiveHistory(scans, clock)
    expect(history.filter(item => item.success)).toHaveLength(12)
    expect(history.filter(item => !item.success)).toHaveLength(2)
    expect(new Set(history.map(item => item.id)).size).toBe(history.length)
    expect(history.filter(item => item.favorite)).toHaveLength(2)
    for (const item of history) {
      const images = lookupMockArchiveImages(scans, item.bah, item.sjh)
      expect(images.length).toBe(item.imageCount)
      expect(images.length > 0).toBe(item.success)
      expect(Number.isFinite(Date.parse(item.searchedAt))).toBe(true)
    }
  })
})
