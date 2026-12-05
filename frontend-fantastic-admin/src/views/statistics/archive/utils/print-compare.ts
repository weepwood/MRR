export const PRINT_COMPARE_EDGE = 512

/** Paired RGB and rounded luminance statistics of bounded, aligned samples. */
export function comparePrintPixels(original: Uint8ClampedArray, output: Uint8ClampedArray) {
  if (!original.length || original.length !== output.length || original.length % 4 || original.length > PRINT_COMPARE_EDGE ** 2 * 4) { throw new Error('对照样本尺寸无效') }
  const count = original.length / 4
  const originalHistogram: number[] = []
  const outputHistogram: number[] = []
  for (let i = 0; i < 64; i++) { originalHistogram.push(0); outputHistogram.push(0) }
  let changed = 0; let newBlack = 0; let newWhite = 0; let difference = 0
  for (let p = 0; p < original.length; p += 4) {
    const a = Math.round(0.2126 * original[p] + 0.7152 * original[p + 1] + 0.0722 * original[p + 2])
    const b = Math.round(0.2126 * output[p] + 0.7152 * output[p + 1] + 0.0722 * output[p + 2])
    originalHistogram[a >> 2]++
    outputHistogram[b >> 2]++
    if (original[p] !== output[p] || original[p + 1] !== output[p + 1] || original[p + 2] !== output[p + 2]) { changed++ }
    if (b === 0 && a !== 0) { newBlack++ }
    if (b === 255 && a !== 255) { newWhite++ }
    difference += Math.abs(a - b)
  }
  return { count, changed, newBlack, newWhite, meanDifference: difference / count, originalHistogram, outputHistogram }
}
