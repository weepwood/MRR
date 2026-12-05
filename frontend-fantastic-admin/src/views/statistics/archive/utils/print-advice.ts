import { defaultEnhancement } from './print-enhancement'

export const PRINT_ADVICE_EDGE = 256

/** Heuristic on a small original-image sample, not document or photo recognition. */
export function advisePrintEnhancement(data: Uint8ClampedArray, width: number, height: number) {
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width < 1 || height < 1 || width > PRINT_ADVICE_EDGE || height > PRINT_ADVICE_EDGE || data.length !== width * height * 4) {
    throw new Error('影像分析样本尺寸无效')
  }
  const settings = defaultEnhancement()
  const keepOriginal = (reason: string) => ({ settings, reason })
  const histogram = new Uint32Array(256)
  let paperMin = 255; let paperMax = 0; let darkCount = 0; let darkDifference = 0
  const cols = Math.ceil(width / 32); const rows = Math.ceil(height / 32)
  for (let ty = 0; ty < rows; ty++) {
    for (let tx = 0; tx < cols; tx++) {
      histogram.fill(0)
      let count = 0; let chromatic = 0
      for (let y = Math.floor(ty * height / rows); y < Math.floor((ty + 1) * height / rows); y++) {
        for (let x = Math.floor(tx * width / cols); x < Math.floor((tx + 1) * width / cols); x++) {
          const p = (y * width + x) * 4
          if (data[p + 3] !== 255) { return keepOriginal('样本含透明区域，建议保持原图') }
          const r = data[p]; const g = data[p + 1]; const b = data[p + 2]
          if (Math.max(r, g, b) - Math.min(r, g, b) >= 20) { chromatic++ }
          histogram[Math.round(0.2126 * r + 0.7152 * g + 0.0722 * b)]++
          count++
        }
      }
      if (chromatic / count > 0.005) { return keepOriginal('样本含彩色区域，建议保持原图并人工检查印章或照片') }
      let paper = 0; let cumulative = 0
      for (; paper < 255; paper++) {
        cumulative += histogram[paper]
        if (cumulative >= count * 0.8) { break }
      }
      if (paper < 175) { return keepOriginal('样本含较暗区域，无法可靠判定为纸面，建议保持原图') }
      let tileDark = 0
      for (let v = 0; v <= paper - 12; v++) {
        tileDark += histogram[v]
        darkDifference += histogram[v] * (paper - v)
      }
      if (tileDark / count > 0.3) { return keepOriginal('样本含密集深色或连续灰阶区域，建议保持原图') }
      darkCount += tileDark
      paperMin = Math.min(paperMin, paper)
      paperMax = Math.max(paperMax, paper)
    }
  }
  if (darkCount / (width * height) < 0.005) { return keepOriginal('未发现足够的局部暗细节，建议保持原图') }
  if (paperMax - paperMin >= 24 && paperMin < 215) { settings.backgroundNormalize = 40 }
  if (darkDifference / darkCount <= 45) { settings.localContrast = 40 }
  const reason = settings.backgroundNormalize || settings.localContrast
    ? '样本呈现纸面亮度不均或低对比度细节，可尝试下列保守参数'
    : '样本未显示明确增强需求，建议保持原图'
  return { settings, reason }
}
