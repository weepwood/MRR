import { describe, expect, it } from 'vitest'
import { createPrintPlan, defaultPrintSettings } from '../print-document'
import { defaultEnhancement, enhancementActive, enhancePixels, localMean, toneMapping, validateEnhancement } from '../print-enhancement'
import { supportsDirectPdf } from '../print-output'

const pixels = (values: number[]) => Uint8ClampedArray.from(values.flatMap(n => [n, n, n, 255]))
describe('print scan enhancement', () => {
  it.each(['gray', 'binary', 'color'] as const)('preserves byte semantics of global %s adjustments', (mode) => {
    const source = Uint8ClampedArray.from({ length: 1024 }, (_, i) => (i * 17 + Math.floor(i / 4)) % 256)
    source.set([120, 149, 125, 0, 120, 150, 125, 17])
    for (const preserveColor of [false, true]) {
      const s = { ...defaultEnhancement(), mode, gamma: 1.4, contrast: -8, brightness: 7, threshold: 121, preserveColor }
      const actual = source.slice()
      const expected = source.slice()
      for (let p = 0; p < source.length; p += 4) {
        const rgb = source.slice(p, p + 3)
        if (mode === 'color' && preserveColor && Math.max(...rgb) - Math.min(...rgb) >= 30) { continue }
        const mapped = rgb.map(value => toneMapping(value, s))
        const [r, g, b] = mapped
        const gray = Uint8Array.of(0.2126 * r + 0.7152 * g + 0.0722 * b)[0]
        expected.set(mode === 'color' ? mapped : mapped.fill(mode === 'gray' ? gray : gray < s.threshold ? 0 : 255), p)
      }
      enhancePixels(actual, 256, 1, s)
      expect(actual).toEqual(expected)
    }
  })

  it.each([[1, 1, 127], [9, 19, 3], [1027, 9, 3], [19, 2, 7]])('matches clipped neighborhoods at %i × %i, radius %i', (width, height, radius) => {
    const pixels = Uint8Array.from({ length: width * height }, (_, i) => (i * 71) % 256)
    for (const squared of [false, true]) {
      const expected = new Float32Array(pixels.length)
      for (let i = 0; i < pixels.length; i++) {
        const x = i % width
        const y = Math.floor(i / width)
        const left = Math.max(0, x - radius)
        const right = Math.min(width - 1, x + radius)
        const top = Math.max(0, y - radius)
        const bottom = Math.min(height - 1, y + radius)
        let sum = 0
        for (let row = top; row <= bottom; row++) {
          let rowSum = 0
          for (let col = left; col <= right; col++) {
            const v = pixels[row * width + col]
            rowSum += squared ? v * v : v
          }
          sum += Math.fround(rowSum / (right - left + 1))
        }
        expected[i] = sum / (bottom - top + 1)
      }
      expect(localMean(pixels, width, height, radius, squared)).toEqual(expected)
    }
  })

  it('keeps default pixels intact and rejects invalid parameters', () => {
    const original = Uint8ClampedArray.from([30, 90, 200, 255])
    const data = original.slice()
    expect(enhancementActive(defaultEnhancement())).toBe(false)
    enhancePixels(data, 1, 1, defaultEnhancement())
    expect(data).toEqual(original)
    expect(() => validateEnhancement({ ...defaultEnhancement(), gamma: 0 })).toThrow()
    expect(() => enhancePixels(data, 2, 1, defaultEnhancement())).toThrow()
  })
  it('rejects invalid individual dimensions before touching any pixels', () => {
    const source = pixels([80, 180])
    for (const [width, height] of [[-1, -2], [0.5, 4], [1, 2.5], [Infinity, 0], [0, 2]]) {
      const data = source.slice()
      expect(() => enhancePixels(data, width, height, { ...defaultEnhancement(), mode: 'binary' })).toThrow('影像尺寸')
      expect(data).toEqual(source)
    }
  })
  it('converts color to gray, preserves alpha and deepens text without darkening white', () => {
    const data = Uint8ClampedArray.from([50, 100, 200, 123])
    enhancePixels(data, 1, 1, { ...defaultEnhancement(), mode: 'gray' })
    expect(data[0]).toBe(data[1])
    expect(data[1]).toBe(data[2])
    expect(data[3]).toBe(123)
    const text = pixels([80, 210, 255])
    enhancePixels(text, 3, 1, { ...defaultEnhancement(), textDarken: 80 })
    expect(text[0]).toBeLessThan(80)
    expect(text[8]).toBe(255)
    const background = pixels([50, 210, 255])
    enhancePixels(background, 3, 1, { ...defaultEnhancement(), cleanBackground: 80 })
    expect(background[0]).toBe(50)
    expect(background[4]).toBeGreaterThan(210)
  })
  it('adjusts brightness and sharpens local edges', () => {
    const data = pixels([40, 120, 200])
    enhancePixels(data, 3, 1, { ...defaultEnhancement(), brightness: 10 })
    expect(data[4]).toBeGreaterThan(120)
    const edge = pixels([70, 150, 220])
    enhancePixels(edge, 3, 1, { ...defaultEnhancement(), sharpness: 100 })
    expect(edge[0]).toBeLessThan(70)
    expect(edge[8]).toBeGreaterThan(220)
  })
  it('applies fixed and local thresholds, handles uniform backgrounds', () => {
    const data = pixels([100, 180])
    enhancePixels(data, 2, 1, { ...defaultEnhancement(), mode: 'binary' })
    expect([data[0], data[4]]).toEqual([0, 255])
    const local = pixels([220, 220, 50, 220, 220])
    enhancePixels(local, 5, 1, { ...defaultEnhancement(), mode: 'adaptive' })
    expect([local[0], local[8], local[16]]).toEqual([255, 0, 255])
    const uniform = pixels([120, 120, 120, 120])
    enhancePixels(uniform, 2, 2, { ...defaultEnhancement(), mode: 'adaptive' })
    expect([...uniform]).toEqual(Array.from({ length: 16 }).fill(255))
  })
  it('separates two tonal groups automatically without treating the threshold itself as white', () => {
    const image = pixels([80, 80, 105, 105, 150, 150, 180, 180])
    enhancePixels(image, 8, 1, { ...defaultEnhancement(), mode: 'otsu' })
    expect(Array.from({ length: 8 }, (_, i) => image[i * 4])).toEqual([0, 0, 0, 0, 255, 255, 255, 255])
    const flat = pixels([180, 180, 180])
    const original = flat.slice()
    expect(() => enhancePixels(flat, 3, 1, { ...defaultEnhancement(), mode: 'otsu' })).toThrow('直方图')
    expect(flat).toEqual(original)
  })
  it('darkens local faint details conservatively without brightening paper or changing protected ink', () => {
    const image = pixels([210, 210, 190, 210, 210])
    enhancePixels(image, 5, 1, { ...defaultEnhancement(), localContrast: 100 })
    expect(image[8]).toBeLessThan(190)
    expect(image[8]).toBeGreaterThanOrEqual(166)
    expect([image[0], image[4], image[12], image[16]]).toEqual([210, 210, 210, 210])
    const flat = pixels([200, 200, 200])
    const original = flat.slice()
    enhancePixels(flat, 3, 1, { ...defaultEnhancement(), localContrast: 100 })
    expect(flat).toEqual(original)
    const colored = Uint8ClampedArray.from([210, 210, 210, 255, 190, 100, 110, 255, 210, 210, 210, 255])
    const mark = colored.slice(4, 8)
    enhancePixels(colored, 3, 1, { ...defaultEnhancement(), localContrast: 100 })
    expect(colored.slice(4, 8)).toEqual(mark)
    expect(() => validateEnhancement({ ...defaultEnhancement(), localContrast: 101 })).toThrow()
  })
  it('normalizes uneven paper conservatively while retaining faint strokes and colored marks', () => {
    const width = 256; const height = 64
    const data = pixels(Array.from({ length: width * height }, (_, i) => {
      const x = i % width; const y = Math.floor(i / width)
      return 175 + Math.round(x * 60 / (width - 1)) - (y === 32 ? 20 : 0)
    }))
    const source = data.slice()
    enhancePixels(data, width, height, { ...defaultEnhancement(), backgroundNormalize: 100 })
    const at = (x: number, y: number) => (y * width + x) * 4
    expect(data[at(32, 20)]).toBeGreaterThan(source[at(32, 20)])
    expect(data[at(224, 20)] - data[at(32, 20)]).toBeLessThan(20)
    expect(data[at(32, 20)] - data[at(32, 32)]).toBeGreaterThanOrEqual(19)
    expect(data[at(224, 20)] - data[at(224, 32)]).toBeGreaterThanOrEqual(19)
    const black = pixels([0, 0, 0])
    enhancePixels(black, 3, 1, { ...defaultEnhancement(), backgroundNormalize: 100 })
    expect(black).toEqual(pixels([0, 0, 0]))
    const colored = Uint8ClampedArray.from([170, 170, 170, 255, 180, 50, 60, 255, 170, 170, 170, 255])
    const mark = colored.slice(4, 8)
    enhancePixels(colored, 3, 1, { ...defaultEnhancement(), backgroundNormalize: 100 })
    expect(colored.slice(4, 8)).toEqual(mark)
    expect(() => validateEnhancement({ ...defaultEnhancement(), backgroundNormalize: 101 })).toThrow()
  })
  it('keeps background normalization bounded on odd dimensions and dark or saturated pixels', () => {
    const width = 259; const height = 131
    const source = pixels(Array.from({ length: width * height }, (_, i) => 160 + Math.floor(i % width / 4)))
    source.set([0, 0, 0, 123], 0)
    source.set([240, 245, 250, 170], 4)
    source.set([180, 30, 45, 90], 8)
    const output = source.slice()
    enhancePixels(output, width, height, { ...defaultEnhancement(), backgroundNormalize: 100 })
    expect(output.slice(0, 4)).toEqual(source.slice(0, 4))
    expect(output.slice(8, 12)).toEqual(source.slice(8, 12))
    expect(output[7]).toBe(170)
    expect(output[6] - output[4]).toBe(10)
    for (let i = 0; i < output.length; i += 4) {
      expect(output[i] - source[i]).toBeGreaterThanOrEqual(0)
      expect(output[i] - source[i]).toBeLessThanOrEqual(70)
      expect(output[i + 3]).toBe(source[i + 3])
    }
  })
  it('supports decorated PDF within the existing client count limit', () => {
    const images = [{ bah: 'synthetic', imageUrl: '/image.jpg' }]
    expect(supportsDirectPdf(createPrintPlan(images, defaultPrintSettings()))).toBe(true)
    expect(supportsDirectPdf(createPrintPlan(images, { ...defaultPrintSettings(), pageNumbers: true }))).toBe(true)
    expect(supportsDirectPdf(createPrintPlan(images, { ...defaultPrintSettings(), showSystemWatermark: true }, 'system'))).toBe(true)
    expect(supportsDirectPdf(createPrintPlan(Array.from({ length: 20 }, (_, id) => ({ ...images[0], id })), defaultPrintSettings()))).toBe(true)
    expect(supportsDirectPdf(createPrintPlan(Array.from({ length: 21 }, (_, id) => ({ ...images[0], id })), defaultPrintSettings()))).toBe(false)
  })
  it('uses the same global tone mapping in the graph and pixel output', () => {
    const values = Array.from({ length: 256 }, (_, i) => i)
    for (const settings of [
      { ...defaultEnhancement(), brightness: 12, contrast: 18, gamma: 1.4, blackPoint: 15, whitePoint: 230 },
      { ...defaultEnhancement(), brightness: -15, contrast: -20, gamma: 0.7, blackPoint: 5, whitePoint: 250 },
      { ...defaultEnhancement(), contrast: -50 },
    ]) {
      const data = pixels(values)
      enhancePixels(data, 256, 1, settings)
      const expected = Uint8ClampedArray.from(values.map((value) => {
        const clamp = (n: number) => Math.max(0, Math.min(255, n))
        const x = clamp((value - 127.5) * (1 + settings.contrast / 50) + 127.5 + settings.brightness * 2.55)
        return 255 * (clamp((x - settings.blackPoint) * 255 / (settings.whitePoint - settings.blackPoint)) / 255) ** (1 / settings.gamma)
      }))
      expect(Uint8ClampedArray.from(values.map(value => toneMapping(value, settings)))).toEqual(expected)
      expect(Uint8ClampedArray.from(values.map(value => data[value * 4]))).toEqual(expected)
    }
    expect(toneMapping(100, { ...defaultEnhancement(), brightness: 10 })).toBeGreaterThan(100)
    expect(toneMapping(100, { ...defaultEnhancement(), contrast: 20 })).toBeLessThan(100)
  })
  it('maps black and white levels and preserves saturated marks in color mode', () => {
    const levels = pixels([20, 120, 220])
    enhancePixels(levels, 3, 1, { ...defaultEnhancement(), blackPoint: 20, whitePoint: 220 })
    expect([levels[0], levels[4], levels[8]]).toEqual([0, 128, 255])
    const marks = Uint8ClampedArray.from([180, 35, 45, 255, 120, 120, 120, 255])
    enhancePixels(marks, 2, 1, { ...defaultEnhancement(), textDarken: 100, sharpness: 100, blackPoint: 20 })
    expect(Array.from(marks.slice(0, 4))).toEqual([180, 35, 45, 255])
    expect(marks[4]).toBeLessThan(120)
    expect(() => validateEnhancement({ ...defaultEnhancement(), blackPoint: 200, whitePoint: 100 })).toThrow()
  })
  it('corrects a shaded background, blends isolated noise and applies Sauvola', () => {
    const shadow = pixels([150, 150, 20, 150, 150])
    enhancePixels(shadow, 5, 1, { ...defaultEnhancement(), illumination: 80 })
    expect(shadow[0]).toBeGreaterThan(150)
    expect(shadow[8]).toBeLessThan(35)
    const noise = pixels([220, 220, 180, 220, 220])
    enhancePixels(noise, 5, 1, { ...defaultEnhancement(), denoise: 100 })
    expect(noise[8]).toBe(204)
    const local = pixels([210, 210, 40, 210, 210])
    enhancePixels(local, 5, 1, { ...defaultEnhancement(), mode: 'sauvola' })
    expect([local[0], local[8], local[16]]).toEqual([255, 0, 255])
  })
})
