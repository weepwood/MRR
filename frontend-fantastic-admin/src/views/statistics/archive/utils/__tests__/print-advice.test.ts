import { describe, expect, it } from 'vitest'
import { advisePrintEnhancement } from '../print-advice'
import { defaultEnhancement, validateEnhancement } from '../print-enhancement'

const width = 256
const height = 256
function sample(kind: 'blank' | 'shadow' | 'faint' | 'photo' | 'stamp') {
  const data = new Uint8ClampedArray(width * height * 4)
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const p = (y * width + x) * 4
      const paper = kind === 'shadow' ? 185 + Math.round(x * 50 / (width - 1)) : 230
      const ink = kind !== 'blank' && y % 24 === 8 && x % 24 < 18
      const photo = kind === 'photo' && x >= 128 && y >= 128
      const v = photo ? 65 + (x + y) % 145 : paper - (ink ? 18 : 0)
      data.set([v, v, v, 255], p)
      if (kind === 'stamp' && x >= 128 && x < 148 && y >= 128 && y < 148) { data.set([210, 125, 140, 255], p) }
    }
  }
  return data
}
describe('conservative scan advice', () => {
  it('does not suggest transformations for blank, mixed photo or chromatic documents', () => {
    for (const kind of ['blank', 'photo', 'stamp'] as const) {
      const source = sample(kind)
      const snapshot = source.slice()
      expect(advisePrintEnhancement(source, width, height).settings).toEqual(defaultEnhancement())
      // Compare every byte, without Vitest recursively walking numeric keys on a large typed array.
      expect(source.length).toBe(snapshot.length)
      expect(source.findIndex((value, index) => value !== snapshot[index])).toBe(-1)
    }
  })
  it('offers only optional bounded color-preserving settings for faint and uneven paper', () => {
    const shadow = advisePrintEnhancement(sample('shadow'), width, height)
    expect(shadow.settings.backgroundNormalize).toBeGreaterThan(0)
    const faint = advisePrintEnhancement(sample('faint'), width, height)
    expect(faint.settings.localContrast).toBeGreaterThan(0)
    for (const advice of [shadow, faint]) {
      expect(advice.settings.mode).toBe('color')
      expect(advice.settings.preserveColor).toBe(true)
      expect(() => validateEnhancement(advice.settings)).not.toThrow()
    }
  })
  it('keeps a mixed table, gray photo and colored stamp sample unchanged by recommendation', () => {
    const data = sample('photo')
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < 128; x++) {
        const p = (y * width + x) * 4
        const v = y % 32 === 8 || x % 64 === 0 ? 198 : 230
        data.set([v, v, v, 255], p)
        if (x > 16 && x < 34 && y > 180 && y < 198) { data.set([210, 130, 140, 255], p) }
      }
    }
    const result = advisePrintEnhancement(data, width, height)
    expect(result.settings).toEqual(defaultEnhancement())
  })
  it('rejects invalid sample dimensions', () => {
    expect(() => advisePrintEnhancement(new Uint8ClampedArray(4), 0, 1)).toThrow()
    expect(() => advisePrintEnhancement(new Uint8ClampedArray(4), 257, 1)).toThrow()
    expect(() => advisePrintEnhancement(new Uint8ClampedArray(4), 1, 2)).toThrow()
  })
})
