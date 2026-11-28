export interface PrintEnhancement {
  mode: 'color' | 'gray' | 'binary' | 'adaptive' | 'sauvola'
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
  localRadius: number
  sauvolaK: number
}

export function defaultEnhancement(): PrintEnhancement {
  return { mode: 'color', brightness: 0, contrast: 0, gamma: 1, textDarken: 0, cleanBackground: 0, sharpness: 0, threshold: 170, blackPoint: 0, whitePoint: 255, preserveColor: true, illumination: 0, denoise: 0, localRadius: 15, sauvolaK: 0.2 }
}

export function validateEnhancement(s: PrintEnhancement) {
  if (!s || !['color', 'gray', 'binary', 'adaptive', 'sauvola'].includes(s.mode)) { throw new Error('影像增强模式无效') }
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
    ['localRadius', 3, 127],
    ['sauvolaK', 0.05, 0.5],
  ] as const) {
    if (!Number.isFinite(s[key]) || s[key] < min || s[key] > max) { throw new Error('影像增强参数无效') }
  }
  if (s.blackPoint >= s.whitePoint || typeof s.preserveColor !== 'boolean' || !Number.isInteger(s.localRadius)) { throw new Error('色阶或局部窗口无效') }
}

export function enhancementActive(s: PrintEnhancement) {
  return s.mode !== 'color' || !!(s.brightness || s.contrast || s.textDarken || s.cleanBackground || s.sharpness || s.gamma !== 1 || s.blackPoint !== 0 || s.whitePoint !== 255 || s.illumination || s.denoise)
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
  const column = new Float32Array(height)
  for (let x = 0; x < width; x++) {
    let sum = 0
    for (let y = 0; y <= Math.min(radius, height - 1); y++) { sum += out[y * width + x] }
    for (let y = 0; y < height; y++) {
      column[y] = sum / (Math.min(height - 1, y + radius) - Math.max(0, y - radius) + 1)
      if (y - radius >= 0) { sum -= out[(y - radius) * width + x] }
      if (y + radius + 1 < height) { sum += out[(y + radius + 1) * width + x] }
    }
    for (let y = 0; y < height; y++) { out[y * width + x] = column[y] }
  }
  return out
}

/** Non-destructive output only. Operates on one bounded image, never on source bytes. */
export function enhancePixels(data: Uint8ClampedArray, width: number, height: number, s: PrintEnhancement) {
  validateEnhancement(s)
  const count = width * height
  if (!Number.isSafeInteger(count) || count <= 0 || count > MAX_ENHANCE_PIXELS || data.length !== count * 4) { throw new Error('影像尺寸超出增强预算') }
  if (!enhancementActive(s)) { return }
  const tone = Uint8ClampedArray.from({ length: 256 }, (_, value) => toneMapping(value, s))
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
  const mean = s.mode === 'adaptive' || s.mode === 'sauvola' ? localMean(gray, width, height, s.localRadius) : null
  const second = s.mode === 'sauvola' ? localMean(gray, width, height, s.localRadius, true) : null
  for (let i = 0; i < count; i++) {
    if (protectedPixels?.[i]) { continue }
    const x = i % width; const y = Math.floor(i / width)
    const center = gray[i]
    const nearby = (gray[y * width + Math.max(0, x - 1)] + gray[y * width + Math.min(width - 1, x + 1)] + gray[Math.max(0, y - 1) * width + x] + gray[Math.min(height - 1, y + 1) * width + x]) / 4
    const value = clamp(center + (center - nearby) * s.sharpness / 100)
    const p = i * 4
    if (s.mode === 'binary' || s.mode === 'adaptive' || s.mode === 'sauvola') {
      const threshold = second && mean ? clamp(mean[i] * (1 + s.sauvolaK * (Math.sqrt(Math.max(0, second[i] - mean[i] ** 2)) / 128 - 1))) : mean ? clamp(mean[i] - (255 - s.threshold) / 5) : s.threshold
      data[p] = data[p + 1] = data[p + 2] = value < threshold ? 0 : 255
    }
    else if (s.mode === 'gray') { data[p] = data[p + 1] = data[p + 2] = value }
    else { for (let c = 0; c < 3; c++) { data[p + c] = clamp(data[p + c] + value - center) } }
  }
}
