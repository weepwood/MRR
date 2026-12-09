import { describe, expect, it } from 'vitest'
import { defaultReaderDisplay, magnifierGeometry, readerFilter } from './reader-display'

describe('reader display adjustments', () => {
  it('uses neutral original display and bounds invalid parameters', () => {
    const settings = defaultReaderDisplay()
    expect(readerFilter(settings)).toBe('none')
    expect(readerFilter({ ...settings, brightness: 200, contrast: NaN, invert: true })).toBe('brightness(150%) contrast(100%) grayscale(0) invert(1)')
    expect(readerFilter({ ...settings, brightness: 50, grayscale: true }, true)).toBe('none')
  })
  it('keeps the sampled point at the lens center for scaled image geometry', () => {
    const result = magnifierGeometry({ left: 100, top: 200, width: 400, height: 200 }, { width: 200, height: 100 }, { x: 200, y: 250 }, 180, 2)
    expect(result).toEqual({ width: 400, height: 200, left: 90, top: 90 })
  })
})
