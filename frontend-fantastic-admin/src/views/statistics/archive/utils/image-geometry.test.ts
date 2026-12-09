import { describe, expect, it } from 'vitest'
import { classifyImage, isLongImage } from './image-geometry'

describe('original image aspect ratio', () => {
  it.each([
    [595, 842, 'normal'],
    [500, 1000, 'normal'],
    [1500, 1000, 'normal'],
    [1600, 900, 'wide'],
    [3000, 1000, 'wide'],
    [3200, 400, 'ultrawide'],
    [600, 3200, 'tall'],
    [0, 0, 'normal'],
    [Infinity, 400, 'normal'],
  ])('classifies %s × %s as %s', (width, height, shape) => {
    expect(classifyImage(width as number, height as number)).toBe(shape)
  })
  it('only extreme ratios enter the dedicated reader', () => {
    expect(isLongImage('normal')).toBe(false)
    expect(isLongImage('wide')).toBe(false)
    expect(isLongImage('ultrawide')).toBe(true)
    expect(isLongImage('tall')).toBe(true)
  })
})
