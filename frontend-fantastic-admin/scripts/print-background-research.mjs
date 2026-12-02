// Isolated synthetic comparison. CLAHE is research-only, not shipped in the Worker.
import { defaultEnhancement, enhancePixels } from '../src/views/statistics/archive/utils/print-enhancement.ts'

const width = 512
const height = 768
const count = width * height

// Independent clipped-histogram / CDF / bilinear prototype; not an OpenCV port.
function clahe(source, clipLimit = 2, guarded = false) {
  const grid = 8
  const tw = width / grid
  const th = height / grid
  const area = tw * th
  const maps = new Float32Array(grid * grid * 256)
  const papers = new Uint8Array(grid * grid)
  const allowed = new Uint8Array(grid * grid)
  for (let ty = 0; ty < grid; ty++) {
    for (let tx = 0; tx < grid; tx++) {
      const histogram = new Uint32Array(256)
      for (let y = ty * th; y < (ty + 1) * th; y++) {
        for (let x = tx * tw; x < (tx + 1) * tw; x++) { histogram[source[y * width + x]]++ }
      }
      let paper = 0; let seen = 0
      for (; paper < 255; paper++) {
        seen += histogram[paper]
        if (seen >= area * 0.8) { break }
      }
      let dark = 0
      for (let v = 0; v <= paper - 12; v++) { dark += histogram[v] }
      papers[ty * grid + tx] = paper
      allowed[ty * grid + tx] = paper >= 175 && dark / area <= 0.3 ? 1 : 0
      const cap = Math.max(1, Math.floor(clipLimit * area / 256))
      let excess = 0
      for (let i = 0; i < 256; i++) {
        excess += Math.max(0, histogram[i] - cap)
        histogram[i] = Math.min(cap, histogram[i])
      }
      let cumulative = 0
      const offset = (ty * grid + tx) * 256
      for (let i = 0; i < 256; i++) {
        // Fractional redistribution conserves all mass without residual bin bias.
        cumulative += histogram[i] + excess / 256
        maps[offset + i] = 255 * cumulative / area
      }
    }
  }
  const result = new Uint8ClampedArray(count)
  for (let y = 0; y < height; y++) {
    const gy = Math.max(0, Math.min(grid - 1, (y + 0.5) / th - 0.5))
    const y0 = Math.floor(gy); const y1 = Math.min(grid - 1, y0 + 1); const fy = gy - y0
    for (let x = 0; x < width; x++) {
      const gx = Math.max(0, Math.min(grid - 1, (x + 0.5) / tw - 0.5))
      const x0 = Math.floor(gx); const x1 = Math.min(grid - 1, x0 + 1); const fx = gx - x0
      const v = source[y * width + x]
      const top = maps[(y0 * grid + x0) * 256 + v] * (1 - fx) + maps[(y0 * grid + x1) * 256 + v] * fx
      const bottom = maps[(y1 * grid + x0) * 256 + v] * (1 - fx) + maps[(y1 * grid + x1) * 256 + v] * fx
      if (!guarded) { result[y * width + x] = top * (1 - fy) + bottom * fy; continue }
      // Contrast relative to estimated paper, not global CDF brightness.
      // Any suspect neighbor blocks the interpolated correction.
      const ids = [y0 * grid + x0, y0 * grid + x1, y1 * grid + x0, y1 * grid + x1]
      const weights = [(1 - fx) * (1 - fy), fx * (1 - fy), (1 - fx) * fy, fx * fy]
      let delta = 0
      for (let j = 0; j < 4; j++) {
        const id = ids[j]
        if (!allowed[id]) { delta = 0; break }
        const difference = papers[id] - v
        if (difference <= 12) { continue }
        const gain = maps[id * 256 + papers[id]] - maps[id * 256 + v] - difference
        delta += weights[j] * Math.min(18, Math.max(0, gain)) * Math.min(1, (difference - 12) / 12) * 0.6
      }
      result[y * width + x] = v - delta
    }
  }
  return result
}

function sample(kind) {
  const source = new Uint8ClampedArray(count)
  const mask = new Uint8Array(count)
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const i = y * width + x
      const stroke = kind === 'dense' ? y % 12 < 5 : y % 32 >= 12 && y % 32 < (kind === 'faint' ? 13 : 15) && x % 24 >= 4 && x % 24 < 19
      const paper = kind === 'uniform' ? 235 : kind === 'shadow' ? 175 + 60 * x / (width - 1) : kind === 'faint' ? 190 + 30 * Math.sin(x / 130) : 205 + 25 * Math.sin(y / 200)
      const noise = ((x * 17 + y * 31) % 11 - 5) * (kind === 'faint' ? 2 : 1)
      mask[i] = stroke ? 1 : 0
      source[i] = paper - (stroke ? kind === 'faint' ? 12 : 35 : 0) + noise
    }
  }
  return { source, mask }
}
function run(source, settings) {
  const rgba = new Uint8ClampedArray(count * 4)
  for (let i = 0; i < count; i++) { rgba[i * 4] = rgba[i * 4 + 1] = rgba[i * 4 + 2] = source[i]; rgba[i * 4 + 3] = 255 }
  enhancePixels(rgba, width, height, { ...defaultEnhancement(), ...settings })
  return Uint8ClampedArray.from(source, (_, i) => rgba[i * 4])
}
function metrics(values, mask) {
  let bg = 0; let bg2 = 0; let bgCount = 0; let ink = 0; let inkCount = 0; let bgBlack = 0; let inkBlack = 0; let inkWhite = 0
  for (let i = 0; i < count; i++) {
    const v = values[i]
    if (mask[i]) { ink += v; inkCount++; if (!v) { inkBlack++ }; if (v === 255) { inkWhite++ } }
    else { bg += v; bg2 += v * v; bgCount++; if (!v) { bgBlack++ } }
  }
  const round = v => +v.toFixed(2)
  return { paper: round(bg / bgCount), paperSD: round(Math.sqrt(Math.max(0, bg2 / bgCount - (bg / bgCount) ** 2))), contrast: round(bg / bgCount - ink / inkCount), inkWhite: round(100 * inkWhite / inkCount), inkBlack: round(100 * inkBlack / inkCount), paperBlack: round(100 * bgBlack / bgCount) }
}
for (const kind of ['uniform', 'shadow', 'faint', 'dense']) {
  const { source, mask } = sample(kind)
  const normalized = run(source, { backgroundNormalize: 100 })
  for (const [mode, values] of Object.entries({ original: source, illumination: run(source, { illumination: 100 }), normalize: normalized, clahe: clahe(source), guardedClahe: clahe(normalized, 2, true), normalizeOtsu: run(source, { backgroundNormalize: 100, mode: 'otsu' }), adaptive: run(source, { mode: 'adaptive' }) })) {
    console.log(JSON.stringify({ kind, mode, ...metrics(values, mask) }))
  }
}

// Mixed-region challenge: smooth grayscale photo-like patch with light midtones.
const mixed = sample('shadow')
for (let y = 384; y < 576; y++) {
  for (let x = 256; x < 448; x++) { mixed.source[y * width + x] = 195 + Math.round(25 * Math.sin(x / 14) * Math.cos(y / 20)) }
}
const mixedOutput = clahe(mixed.source, 2, true)
let changed = 0; let maxChange = 0
for (let y = 384; y < 576; y++) {
  for (let x = 256; x < 448; x++) {
    const i = y * width + x
    const delta = Math.abs(mixed.source[i] - mixedOutput[i])
    if (delta) { changed++ }
    maxChange = Math.max(maxChange, delta)
  }
}
console.log(JSON.stringify({ kind: 'smooth-light-photo', changed, total: 192 * 192, maxChange }))
// A small light photographic detail on bright paper can look exactly like ink to a histogram gate.
const ambiguous = new Uint8ClampedArray(count).fill(235)
for (let y = 190; y < 206; y++) {
  for (let x = 190; x < 206; x++) { ambiguous[y * width + x] = 205 + Math.round(5 * Math.sin(x / 6) * Math.cos(y / 6)) }
}
const ambiguousOutput = clahe(ambiguous, 2, true)
let ambiguousChanged = 0; let ambiguousMax = 0
for (let i = 0; i < count; i++) {
  const delta = Math.abs(ambiguous[i] - ambiguousOutput[i])
  if (delta) { ambiguousChanged++ }
  ambiguousMax = Math.max(ambiguousMax, delta)
}
console.log(JSON.stringify({ kind: 'small-light-photo-counterexample', changed: ambiguousChanged, photoPixels: 256, maxChange: ambiguousMax }))
