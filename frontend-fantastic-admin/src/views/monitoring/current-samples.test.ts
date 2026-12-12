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
})
