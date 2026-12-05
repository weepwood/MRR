// Deterministic synthetic A4 scan only. No patient records or network access.
import { defaultEnhancement, enhancePixels, otsuThreshold } from '../src/views/statistics/archive/utils/print-enhancement.ts'

const width = 2480
const height = 3508
const count = width * height
const source = new Uint8ClampedArray(count * 4)
const mask = new Uint8Array(count)
for (let y = 0; y < height; y++) {
  for (let x = 0; x < width; x++) {
    const i = y * width + x
    const ink = y % 64 >= 20 && y % 64 < 23 && x % 48 >= 5 && x % 48 < 36
    const background = 175 + Math.round(60 * x / (width - 1))
    const noise = (x * 17 + y * 31) % 7 - 3
    mask[i] = ink ? 1 : 0
    source[i * 4] = source[i * 4 + 1] = source[i * 4 + 2] = background - (ink ? 25 : 0) + noise
    source[i * 4 + 3] = 255
  }
}
function metrics(data) {
  const sums = [0, 0]
  const counts = [0, 0]
  const blacks = [0, 0]
  for (let i = 0; i < count; i++) {
    const group = mask[i]
    const value = data[i * 4]
    sums[group] += value
    counts[group]++
    if (value === 0) { blacks[group]++ }
  }
  const mean = sums.map((sum, i) => sum / counts[i])
  const round = value => Number(value.toFixed(2))
  return { inkMean: round(mean[1]), backgroundMean: round(mean[0]), separation: round(mean[0] - mean[1]), inkBlackPercent: round(100 * blacks[1] / counts[1]), backgroundBlackPercent: round(100 * blacks[0] / counts[0]) }
}
for (const [name, extra] of Object.entries({ original: {}, local: { localContrast: 100 }, fixed: { mode: 'binary' }, otsu: { mode: 'otsu' }, adaptive: { mode: 'adaptive' }, sauvola: { mode: 'sauvola' }, localOtsu: { mode: 'otsu', localContrast: 100 } })) {
  const data = source.slice()
  const start = performance.now()
  enhancePixels(data, width, height, { ...defaultEnhancement(), ...extra })
  console.log(JSON.stringify({ name, ms: Math.round(performance.now() - start), ...metrics(data) }))
}
// Independent reference: minimize explicit within-class squared error by exhaustive enumeration.
for (let seed = 1; seed <= 50; seed++) {
  const histogram = Uint32Array.from({ length: 256 }, (_, i) => (i * seed * 19 + Math.floor(i / 7) * seed) % 31)
  let expected
  let best = Infinity
  for (let threshold = 0; threshold < 255; threshold++) {
    const counts = [0, 0]
    const sums = [0, 0]
    for (let i = 0; i < 256; i++) {
      const group = i <= threshold ? 0 : 1
      counts[group] += histogram[i]
      sums[group] += i * histogram[i]
    }
    if (!counts[0] || !counts[1]) { continue }
    const means = sums.map((sum, i) => sum / counts[i])
    let error = 0
    for (let i = 0; i < 256; i++) {
      error += histogram[i] * (i - means[i <= threshold ? 0 : 1]) ** 2
    }
    if (error < best) { best = error; expected = threshold }
  }
  if (otsuThreshold(histogram) !== expected) { throw new Error(`Threshold reference mismatch: ${seed}`) }
}
console.log('Independent exhaustive within-class minimization: 50/50')
