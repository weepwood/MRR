import { describe, expect, it } from 'vitest'
import { comparePrintPixels } from '../print-compare'

const pixels = (values: number[]) => Uint8ClampedArray.from(values.flatMap(v => [v, v, v, 255]))
describe('print comparison sample', () => {
  it('reports paired changes, histograms and new clipped samples without modifying inputs', () => {
    const source = pixels([0, 50, 200, 255])
    const output = pixels([0, 0, 255, 255])
    const before = source.slice(); const after = output.slice()
    const result = comparePrintPixels(source, output)
    expect(result).toMatchObject({ count: 4, changed: 2, newBlack: 1, newWhite: 1, meanDifference: 26.25 })
    expect(result.originalHistogram.reduce((a, b) => a + b, 0)).toBe(4)
    expect(result.outputHistogram[0]).toBe(2)
    expect(result.outputHistogram[63]).toBe(2)
    expect(source).toEqual(before); expect(output).toEqual(after)
  })
  it('detects chromatic changes even if luminance is unchanged', () => {
    expect(comparePrintPixels(Uint8ClampedArray.from([100, 100, 100, 255]), Uint8ClampedArray.from([107, 98, 100, 255])).changed).toBe(1)
  })
  it('rejects empty, unequal and oversized samples', () => {
    expect(() => comparePrintPixels(pixels([]), pixels([]))).toThrow()
    expect(() => comparePrintPixels(pixels([5]), pixels([5, 6]))).toThrow()
    expect(() => comparePrintPixels(new Uint8ClampedArray(512 * 513 * 4), new Uint8ClampedArray(512 * 513 * 4))).toThrow()
  })
})
