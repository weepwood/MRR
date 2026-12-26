export const CURRENT_WINDOW_MS = 120_000
const MAX_SAMPLES = 12
const MAX_JOIN_GAP_MS = 32_000

export interface CurrentResourceValues {
  load: number | null
  heap: number | null
  connections: number | null
  databaseBytes: number | null
}

export interface CurrentResourceSample extends CurrentResourceValues {
  at: number
}

export function nonNegativeMetric(value: unknown, percentage = false): number | null {
  if (typeof value !== 'string' && typeof value !== 'number') { return null }
  const raw = String(value).trim()
  if (!raw || (!percentage && raw.endsWith('%'))) { return null }
  const text = percentage ? raw.replace(/%$/, '').trim() : raw
  if (!text) { return null }
  const numeric = Number(text)
  return Number.isFinite(numeric) && numeric >= 0 && (!percentage || numeric <= 100) ? numeric : null
}

export function recordCurrentSample(previous: CurrentResourceSample[], sample: CurrentResourceSample) {
  return [...previous.filter(item => item.at >= sample.at - CURRENT_WINDOW_MS && item.at < sample.at), sample].slice(-MAX_SAMPLES)
}

// A missing sample terminates a line; it never becomes a zero or a bridge.
export function buildCurrentTrend(samples: CurrentResourceSample[], key: keyof CurrentResourceValues, minutes: 1 | 2 = 2) {
  // Anchor every card to the same recorded instant, even when paused or a metric is missing.
  const latest = samples.at(-1)?.at ?? 0
  const duration = minutes * 60_000
  const start = latest - duration
  const windowSamples = samples.filter(sample => sample.at >= start && sample.at <= latest)
  const valid = windowSamples.flatMap(({ [key]: value }) => value === null ? [] : [value])
  const lo = valid.length ? Math.min(...valid) : 0
  const hi = valid.length ? Math.max(...valid) : 0
  const paths: string[][] = []
  let current: string[] = []
  let previousAt: number | undefined
  let peakAt: number | null = null
  for (const sample of windowSamples) {
    if (previousAt != null && sample.at - previousAt > MAX_JOIN_GAP_MS) {
      if (current.length > 1) { paths.push(current) }
      current = []
    }
    previousAt = sample.at
    const value = sample[key]
    if (value === null) {
      if (current.length > 1) { paths.push(current) }
      current = []
      continue
    }
    if (value === hi) { peakAt = sample.at }
    const x = (sample.at - start) * 120 / duration
    const y = hi === lo ? 16 : 28 - (value - lo) * 24 / (hi - lo)
    current.push(`${x.toFixed(2)},${y.toFixed(2)}`)
  }
  if (current.length > 1) { paths.push(current) }
  return {
    paths: paths.map(points => points.join(' ')),
    average: valid.length ? valid.reduce((sum, value) => sum + value, 0) / valid.length : null,
    count: valid.length,
    peakAt,
    peak: valid.length ? hi : null,
  }
}
