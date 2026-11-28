import { describe, expect, it } from 'vitest'
import { createPrintPlan, defaultPrintSettings } from '../print-document'
import { defaultEnhancement, enhancementActive, enhancePixels, toneMapping, validateEnhancement } from '../print-enhancement'
import { supportsDirectPdf } from '../print-output'

const pixels = (values: number[]) => Uint8ClampedArray.from(values.flatMap(n => [n, n, n, 255]))
describe('print scan enhancement', () => {
  it('keeps default pixels intact and rejects invalid parameters', () => {
    const original = Uint8ClampedArray.from([30, 90, 200, 255])
    const data = original.slice()
    expect(enhancementActive(defaultEnhancement())).toBe(false)
    enhancePixels(data, 1, 1, defaultEnhancement())
    expect(data).toEqual(original)
    expect(() => validateEnhancement({ ...defaultEnhancement(), gamma: 0 })).toThrow()
    expect(() => enhancePixels(data, 2, 1, defaultEnhancement())).toThrow()
  })
  it('converts color to gray, preserves alpha and deepens text without darkening white', () => {
    const data = Uint8ClampedArray.from([50, 100, 200, 255])
    enhancePixels(data, 1, 1, { ...defaultEnhancement(), mode: 'gray' })
    expect(data[0]).toBe(data[1])
    expect(data[1]).toBe(data[2])
    expect(data[3]).toBe(255)
    const text = pixels([80, 210, 255])
    enhancePixels(text, 3, 1, { ...defaultEnhancement(), textDarken: 80 })
    expect(text[0]).toBeLessThan(80)
    expect(text[8]).toBe(255)
    const background = pixels([50, 210, 255])
    enhancePixels(background, 3, 1, { ...defaultEnhancement(), cleanBackground: 80 })
    expect(background[0]).toBe(50)
    expect(background[4]).toBeGreaterThan(210)
  })
  it('adjusts brightness, gamma and contrast and sharpens local edges', () => {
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
  it('supports decorated PDF within the existing client count limit', () => {
    const images = [{ bah: 'synthetic', imageUrl: '/image.jpg' }]
    expect(supportsDirectPdf(createPrintPlan(images, defaultPrintSettings()))).toBe(true)
    expect(supportsDirectPdf(createPrintPlan(images, { ...defaultPrintSettings(), pageNumbers: true }))).toBe(true)
    expect(supportsDirectPdf(createPrintPlan(images, { ...defaultPrintSettings(), showSystemWatermark: true }, 'system'))).toBe(true)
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
