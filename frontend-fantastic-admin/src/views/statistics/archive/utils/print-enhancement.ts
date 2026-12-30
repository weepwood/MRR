export interface PrintEnhancement {
  mode: 'color' | 'gray' | 'binary' | 'otsu' | 'adaptive' | 'sauvola'
  brightness: number
  contrast: number
  gamma: number
  textDarken: number
  cleanBackground: number
  sharpness: number
  threshold: number
  blackPoint: number
  whitePoint: number
  preserveColor: boolean
  illumination: number
  denoise: number
  backgroundNormalize: number
  localContrast: number
  localRadius: number
  sauvolaK: number
}

export function defaultEnhancement(): PrintEnhancement {
  return { mode: 'color', brightness: 0, contrast: 0, gamma: 1, textDarken: 0, cleanBackground: 0, sharpness: 0, threshold: 170, blackPoint: 0, whitePoint: 255, preserveColor: true, illumination: 0, denoise: 0, backgroundNormalize: 0, localContrast: 0, localRadius: 15, sauvolaK: 0.2 }
}

export function validateEnhancement(s: PrintEnhancement) {
  if (!s || !['color', 'gray', 'binary', 'otsu', 'adaptive', 'sauvola'].includes(s.mode)) { throw new Error('影像增强模式无效') }
  for (const [key, min, max] of [
    ['brightness', -50, 50],
    ['contrast', -50, 50],
    ['gamma', 0.5, 2],
    ['textDarken', 0, 100],
    ['cleanBackground', 0, 100],
    ['sharpness', 0, 100],
    ['threshold', 0, 255],
    ['blackPoint', 0, 254],
    ['whitePoint', 1, 255],
    ['illumination', 0, 100],
    ['denoise', 0, 100],
    ['backgroundNormalize', 0, 100],
    ['localContrast', 0, 100],
    ['localRadius', 3, 127],
    ['sauvolaK', 0.05, 0.5],
  ] as const) {
    if (!Number.isFinite(s[key]) || s[key] < min || s[key] > max) { throw new Error('影像增强参数无效') }
  }
  if (s.blackPoint >= s.whitePoint || typeof s.preserveColor !== 'boolean' || !Number.isInteger(s.localRadius)) { throw new Error('色阶或局部窗口无效') }
}

export function enhancementActive(s: PrintEnhancement) {
  return s.mode !== 'color' || !!(s.brightness || s.contrast || s.textDarken || s.cleanBackground || s.sharpness || s.gamma !== 1 || s.blackPoint !== 0 || s.whitePoint !== 255 || s.illumination || s.denoise || s.backgroundNormalize || s.localContrast)
}

const clamp = (x: number) => Math.max(0, Math.min(255, x))
const luminance = (r: number, g: number, b: number) => 0.2126 * r + 0.7152 * g + 0.0722 * b
export const MAX_ENHANCE_PIXELS = 16_000_000

/** Global transfer curve, before local text and background adjustments. */
export function toneMapping(value: number, s: PrintEnhancement) {
  const x = clamp((value - 127.5) * (1 + s.contrast / 50) + 127.5 + s.brightness * 2.55)
  return 255 * (clamp((x - s.blackPoint) * 255 / (s.whitePoint - s.blackPoint)) / 255) ** (1 / s.gamma)
}

/** Separable clipped-window mean; optional second moment for Sauvola. */
export function localMean(gray: Uint8Array, width: number, height: number, radius: number, squared = false) {
  const out = new Float32Array(gray.length)
  const sample = (i: number) => squared ? gray[i] * gray[i] : gray[i]
  for (let y = 0; y < height; y++) {
    let sum = 0
    for (let x = 0; x <= Math.min(radius, width - 1); x++) { sum += sample(y * width + x) }
    for (let x = 0; x < width; x++) {
      out[y * width + x] = sum / (Math.min(width - 1, x + radius) - Math.max(0, x - radius) + 1)
      if (x - radius >= 0) { sum -= sample(y * width + x - radius) }
      if (x + radius + 1 < width) { sum += sample(y * width + x + radius + 1) }
    }
  }
  // Walk adjacent columns together. Keep the horizontal means until they leave
  // the window, preserving the original Float32 rounding and accumulation order.
  const strip = Math.min(width, 1024)
  const rows = Math.min(height, radius + 1)
  const history = new Float32Array(rows * strip)
  const sums = new Float64Array(strip)
  for (let left = 0; left < width; left += strip) {
    const length = Math.min(strip, width - left)
    sums.fill(0)
    for (let y = 0; y < rows; y++) {
      const src = y * width + left
      for (let x = 0; x < length; x++) { sums[x] += out[src + x] }
    }
    for (let y = 0; y < height; y++) {
      const slot = (y % rows) * strip
      const incoming = (y + radius) * width + left
      const current = y * width + left
      const n = Math.min(height - 1, y + radius) - Math.max(0, y - radius) + 1
      if (y > radius) {
        for (let x = 0; x < length; x++) { sums[x] -= history[slot + x] }
      }
      if (y > 0 && y + radius < height) {
        for (let x = 0; x < length; x++) { sums[x] += out[incoming + x] }
      }
      for (let x = 0; x < length; x++) {
        history[slot + x] = out[current + x]
        out[current + x] = sums[x] / n
      }
    }
  }
  return out
}

/** Otsu between-class variance; undefined for a single occupied intensity. */
export function otsuThreshold(histogram: Uint32Array) {
  let count = 0
  let total = 0
  for (let i = 0; i < 256; i++) {
    count += histogram[i]
    total += histogram[i] * i
  }
  let lowerCount = 0
  let lowerSum = 0
  let best = -1
  let threshold: number | undefined
  for (let i = 0; i < 255; i++) {
    lowerCount += histogram[i]
    lowerSum += histogram[i] * i
    const upperCount = count - lowerCount
    if (!lowerCount || !upperCount) { continue }
    const difference = lowerSum / lowerCount - (total - lowerSum) / upperCount
    const variance = lowerCount * upperCount * difference * difference
    if (variance > best) { best = variance; threshold = i }
  }
  return threshold
}

function sharpenedValue(gray: Uint8Array, width: number, height: number, i: number, strength: number) {
  const center = gray[i]
  if (!strength) { return center }
  const x = i % width; const y = Math.floor(i / width)
  const nearby = (gray[y * width + Math.max(0, x - 1)] + gray[y * width + Math.min(width - 1, x + 1)] + gray[Math.max(0, y - 1) * width + x] + gray[Math.min(height - 1, y + 1) * width + x]) / 4
  return clamp(center + (center - nearby) * strength / 100)
}

/**
 * Estimate bright paper per tile, then interpolate the bounded correction.
 * A percentile is less sensitive to sparse dark strokes than a mean.
 * This is not a segmentation or a guarantee that every tile contains paper.
 */
function normalizeBackground(data: Uint8ClampedArray, gray: Uint8Array, width: number, height: number, protectedPixels: Uint8Array | null, strength: number) {
  const cols = Math.ceil(width / 128)
  const rows = Math.ceil(height / 128)
  const lifts = new Float32Array(cols * rows)
  const histogram = new Uint32Array(256)
  for (let ty = 0; ty < rows; ty++) {
    for (let tx = 0; tx < cols; tx++) {
      histogram.fill(0)
      let count = 0
      for (let y = Math.floor(ty * height / rows); y < Math.floor((ty + 1) * height / rows); y++) {
        for (let x = Math.floor(tx * width / cols); x < Math.floor((tx + 1) * width / cols); x++) {
          const i = y * width + x
          if (!protectedPixels?.[i]) { histogram[gray[i]]++; count++ }
        }
      }
      if (!count) { continue }
      let cumulative = 0
      let paper = 0
      for (; paper < 255; paper++) {
        cumulative += histogram[paper]
        if (cumulative >= count * 0.8) { break }
      }
      // Do not interpret very dark regions as paper. Taper near the cutoff.
      lifts[ty * cols + tx] = Math.min(70, Math.max(0, 245 - paper)) * Math.max(0, Math.min(1, (paper - 100) / 40))
    }
  }
  for (let y = 0; y < height; y++) {
    const gy = Math.max(0, Math.min(rows - 1, (y + 0.5) * rows / height - 0.5))
    const y0 = Math.floor(gy); const y1 = Math.min(rows - 1, y0 + 1); const fy = gy - y0
    for (let x = 0; x < width; x++) {
      const i = y * width + x
      if (protectedPixels?.[i]) { continue }
      const gx = Math.max(0, Math.min(cols - 1, (x + 0.5) * cols / width - 0.5))
      const x0 = Math.floor(gx); const x1 = Math.min(cols - 1, x0 + 1); const fx = gx - x0
      const top = lifts[y0 * cols + x0] * (1 - fx) + lifts[y0 * cols + x1] * fx
      const bottom = lifts[y1 * cols + x0] * (1 - fx) + lifts[y1 * cols + x1] * fx
      const delta = (top * (1 - fy) + bottom * fy) * strength / 100 * Math.min(1, gray[i] / 80)
      const p = i * 4
      // A shared channel offset, limited by headroom, avoids channel clipping.
      const lift = Math.min(delta, 255 - Math.max(data[p], data[p + 1], data[p + 2]))
      for (let c = 0; c < 3; c++) { data[p + c] += lift }
      gray[i] = luminance(data[p], data[p + 1], data[p + 2])
    }
  }
}

/** Point operations need neither a full gray plane nor a color-protection mask. */
function applyGlobalTone(data: Uint8ClampedArray, tone: Uint8ClampedArray, { mode, preserveColor, threshold }: PrintEnhancement) {
  const output = mode === 'binary' ? Uint8Array.from({ length: 256 }, (_, i) => i < threshold ? 0 : 255) : null
  for (let p = 0; p < data.length; p += 4) {
    const r = data[p]
    const g = data[p + 1]
    const b = data[p + 2]
    if (mode === 'color') {
      if (preserveColor && Math.max(r, g, b) - Math.min(r, g, b) >= 30) { continue }
      data[p] = tone[r]
      data[p + 1] = tone[g]
      data[p + 2] = tone[b]
    }
    else {
      // Match truncation in the Uint8Array gray plane, including threshold ties.
      const gray = Math.trunc(luminance(tone[r], tone[g], tone[b]))
      data[p] = data[p + 1] = data[p + 2] = output ? output[gray] : gray
    }
  }
}

/** Non-destructive output only. Operates on one bounded image, never on source bytes. */
export function enhancePixels(data: Uint8ClampedArray, width: number, height: number, s: PrintEnhancement) {
  validateEnhancement(s)
  const count = width * height
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width <= 0 || height <= 0 || !Number.isSafeInteger(count) || count > MAX_ENHANCE_PIXELS || data.length !== count * 4) { throw new Error('影像尺寸超出增强预算') }
  if (!enhancementActive(s)) { return }
  const tone = Uint8ClampedArray.from({ length: 256 }, (_, value) => toneMapping(value, s))
  if ((s.mode === 'gray' || s.mode === 'binary' || s.mode === 'color')
    && !(s.textDarken || s.cleanBackground || s.sharpness || s.illumination || s.denoise || s.backgroundNormalize || s.localContrast)) {
    applyGlobalTone(data, tone, s)
    return
  }
  const gray = new Uint8Array(count)
  const protectedPixels = s.mode === 'color' && s.preserveColor ? new Uint8Array(count) : null
  for (let i = 0; i < count; i++) {
    const p = i * 4
    // Keep chromatic marks intact in color mode; weakly colored ink is not
    // guaranteed to be protected by this heuristic.
    if (protectedPixels && Math.max(data[p], data[p + 1], data[p + 2]) - Math.min(data[p], data[p + 1], data[p + 2]) >= 30) {
      protectedPixels[i] = 1
    }
    if (!protectedPixels?.[i]) {
      for (let c = 0; c < 3; c++) {
        data[p + c] = tone[data[p + c]]
      }
      const y = luminance(data[p], data[p + 1], data[p + 2])
      const delta = -s.textDarken / 100 * 140 * (1 - y / 255) * (y / 255)
        + s.cleanBackground / 100 * Math.max(0, y - 160) * (255 - y) / 24
      for (let c = 0; c < 3; c++) { data[p + c] = clamp(data[p + c] + delta) }
    }
    gray[i] = luminance(data[p], data[p + 1], data[p + 2])
  }
  if (s.backgroundNormalize) { normalizeBackground(data, gray, width, height, protectedPixels, s.backgroundNormalize) }
  if (s.illumination) {
    const background = localMean(gray, width, height, Math.max(31, s.localRadius))
    for (let i = 0; i < count; i++) {
      if (protectedPixels?.[i]) { continue }
      // Estimate low-frequency illumination; only lift, cap amplification
      // and taper the correction near black to protect dark strokes.
      const delta = Math.min(70, Math.max(0, 245 - background[i])) * s.illumination / 100 * Math.min(1, gray[i] / 160)
      for (let c = 0; c < 3; c++) { data[i * 4 + c] = clamp(data[i * 4 + c] + delta) }
      gray[i] = luminance(data[i * 4], data[i * 4 + 1], data[i * 4 + 2])
    }
  }
  if (s.denoise) {
    const source = gray.slice()
    const samples = new Uint8Array(9)
    for (let i = 0; i < count; i++) {
      if (protectedPixels?.[i]) { continue }
      const x = i % width; const y = Math.floor(i / width)
      let j = 0
      for (let dy = -1; dy <= 1; dy++) {
        for (let dx = -1; dx <= 1; dx++) {
          samples[j++] = source[Math.max(0, Math.min(height - 1, y + dy)) * width + Math.max(0, Math.min(width - 1, x + dx))]
        }
      }
      samples.sort()
      // A conservative median blend, with bounded change to avoid erasing fine strokes.
      const delta = Math.max(-24, Math.min(24, samples[4] - source[i])) * s.denoise / 100
      for (let c = 0; c < 3; c++) { data[i * 4 + c] = clamp(data[i * 4 + c] + delta) }
      gray[i] = luminance(data[i * 4], data[i * 4 + 1], data[i * 4 + 2])
    }
  }
  if (s.localContrast) {
    const background = localMean(gray, width, height, s.localRadius)
    for (let i = 0; i < count; i++) {
      if (protectedPixels?.[i]) { continue }
      // Only deepen locally darker details. A dead zone limits amplification
      // of small fluctuations; cap the maximum change to 24 gray levels.
      const delta = Math.min(24, Math.max(0, background[i] - gray[i] - 4) / 2) * s.localContrast / 100
      for (let c = 0; c < 3; c++) { data[i * 4 + c] = clamp(data[i * 4 + c] - delta) }
      gray[i] = luminance(data[i * 4], data[i * 4 + 1], data[i * 4 + 2])
    }
  }
  let automaticThreshold: number | undefined
  if (s.mode === 'otsu') {
    const histogram = new Uint32Array(256)
    for (let i = 0; i < count; i++) { histogram[Math.round(sharpenedValue(gray, width, height, i, s.sharpness))]++ }
    automaticThreshold = otsuThreshold(histogram)
    if (automaticThreshold === undefined) { throw new Error('直方图无法区分前景与背景，请切换原图或其他模式') }
  }
  const mean = s.mode === 'adaptive' || s.mode === 'sauvola' ? localMean(gray, width, height, s.localRadius) : null
  const second = s.mode === 'sauvola' ? localMean(gray, width, height, s.localRadius, true) : null
  for (let i = 0; i < count; i++) {
    if (protectedPixels?.[i]) { continue }
    const center = gray[i]
    const value = sharpenedValue(gray, width, height, i, s.sharpness)
    const p = i * 4
    if (automaticThreshold !== undefined) {
      data[p] = data[p + 1] = data[p + 2] = Math.round(value) <= automaticThreshold ? 0 : 255
    }
    else if (s.mode === 'binary' || s.mode === 'adaptive' || s.mode === 'sauvola') {
      const threshold = second && mean ? clamp(mean[i] * (1 + s.sauvolaK * (Math.sqrt(Math.max(0, second[i] - mean[i] ** 2)) / 128 - 1))) : mean ? clamp(mean[i] - (255 - s.threshold) / 5) : s.threshold
      data[p] = data[p + 1] = data[p + 2] = value < threshold ? 0 : 255
    }
    else if (s.mode === 'gray') { data[p] = data[p + 1] = data[p + 2] = value }
    else { for (let c = 0; c < 3; c++) { data[p + c] = clamp(data[p + c] + value - center) } }
  }
}
