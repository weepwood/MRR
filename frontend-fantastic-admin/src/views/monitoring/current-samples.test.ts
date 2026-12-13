import { describe, expect, it } from 'vitest'
import { buildCurrentTrend, nonNegativeMetric, recordCurrentSample } from './current-samples'

function sample(at: number, heap: number | null) {
  return { at, load: null, heap, connections: null, databaseBytes: null }
}

describe('system current samples', () => {
  it('distinguishes zero from unavailable Windows load or invalid input', () => {
    expect(nonNegativeMetric(0)).toBe(0)
    for (const value of ['-1', '', 'NaN', '5%', undefined, Number.POSITIVE_INFINITY]) {
      expect(nonNegativeMetric(value)).toBeNull()
    }
    expect(nonNegativeMetric('20.2%', true)).toBe(20.2)
    expect(nonNegativeMetric('101%', true)).toBeNull()
    expect(nonNegativeMetric(' % ', true)).toBeNull()
  })

  it('keeps two minutes at most, caps manual samples, and replaces a duplicate timestamp', () => {
    const burst = Array.from({ length: 15 }, (_, i) => sample(i, i)).reduce(recordCurrentSample, [])
    expect(burst).toHaveLength(12)
    expect(recordCurrentSample(burst, sample(14, 25)).at(-1)?.heap).toBe(25)
    expect(recordCurrentSample(burst, sample(120_020, 5))).toEqual([sample(120_020, 5)])
  })

  it('does not draw through missing values or a paused sampling gap', () => {
    const withMissing = buildCurrentTrend([sample(0, 0), sample(15_000, 25), sample(30_000, null), sample(45_000, 50)], 'heap')
    expect(withMissing.paths).toHaveLength(1)
    expect(withMissing.average).toBe(25)
    expect(withMissing.peak).toBe(50)
    const afterPause = buildCurrentTrend([sample(0, 0), sample(80_000, 80), sample(95_000, 90)], 'heap')
    expect(afterPause.paths[0]?.split(' ')).toHaveLength(2)
  })

  it('anchors both windows to the final observation including a missing latest metric', () => {
    const samples = [sample(0, 90), sample(30_000, 80), sample(60_000, 0), sample(75_000, 10), sample(90_000, 10), sample(120_000, null)]
    const short = buildCurrentTrend(samples, 'heap', 1)
    expect(short).toMatchObject({ count: 3, peakAt: 90_000, peak: 10 })
    expect(short.paths).toEqual(['0.00,28.00 30.00,4.00 60.00,4.00'])
    expect(short.average).toBeCloseTo(20 / 3)
    expect(buildCurrentTrend(samples, 'heap')).toMatchObject({ count: 5, peak: 90, peakAt: 0, average: 38 })
    expect(buildCurrentTrend(samples, 'load', 1)).toEqual({ paths: [], count: 0, peak: null, peakAt: null, average: null })
    expect(samples).toHaveLength(6)
  })

  it('uses recorded timestamps and preserves gaps without fabricating a line across the window edge', () => {
    const samples = [sample(59_999, 100), sample(60_000, 0), sample(120_000, 0)]
    expect(buildCurrentTrend(samples, 'heap', 1)).toEqual({ paths: [], count: 2, peak: 0, peakAt: 120_000, average: 0 })
    expect(buildCurrentTrend([], 'heap')).toMatchObject({ count: 0, peakAt: null, paths: [] })
  })
})
