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
  const numeric = Number(percentage ? raw.replace(/%$/, '') : raw)
  return Number.isFinite(numeric) && numeric >= 0 && (!percentage || numeric <= 100) ? numeric : null
}

export function recordCurrentSample(previous: CurrentResourceSample[], sample: CurrentResourceSample) {
  return [...previous.filter(item => item.at >= sample.at - CURRENT_WINDOW_MS && item.at < sample.at), sample].slice(-MAX_SAMPLES)
}

// A missing sample terminates a line; it never becomes a zero or a bridge.
export function buildCurrentTrend(samples: CurrentResourceSample[], key: keyof CurrentResourceValues) {
  const valid = samples.flatMap(({ [key]: value }) => value === null ? [] : [value])
  const latest = samples.at(-1)?.at ?? 0
  const lo = valid.length ? Math.min(...valid) : 0
  const hi = valid.length ? Math.max(...valid) : 0
  const paths: string[][] = []
  let current: string[] = []
  let previousAt: number | undefined
  for (const sample of samples) {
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
    const x = (sample.at - (latest - CURRENT_WINDOW_MS)) * 120 / CURRENT_WINDOW_MS
    const y = hi === lo ? 16 : 28 - (value - lo) * 24 / (hi - lo)
    current.push(`${x.toFixed(2)},${y.toFixed(2)}`)
  }
  if (current.length > 1) { paths.push(current) }
  return {
    paths: paths.map(points => points.join(' ')),
    average: valid.length ? valid.reduce((sum, value) => sum + value, 0) / valid.length : null,
    peak: valid.length ? hi : null,
  }
}
