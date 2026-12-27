import type { Locator } from '@playwright/test'
import { expect } from '@playwright/test'
import { settleGeometry } from './settled-geometry'

export function contrast(fg: number[], bg: number[]) {
  if (bg[3] !== 255) { throw new Error('未解析到不透明底色') }
  const luminance = (rgb: number[]) => {
    const [r, g, b] = rgb.slice(0, 3).map(v => v / 255).map(v => v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
  }
  const a = fg[3] / 255
  const text = luminance(fg.slice(0, 3).map((v, i) => v * a + bg[i] * (1 - a)))
  const surface = luminance(bg)
  return (Math.max(text, surface) + 0.05) / (Math.min(text, surface) + 0.05)
}

// 只测有纯色底的实际文字。用两个像素分别合成文字与底色，保留祖先的半透明层。
export async function expectReadable(locator: Locator, placeholder = false) {
  const item = locator.first()
  await expect(item).toBeVisible()
  await settleGeometry(item.page().locator('body'))
  const [fg, bg] = await item.evaluate((el, placeholder) => {
    const canvas = document.createElement('canvas')
    canvas.width = 2
    canvas.height = 1
    const ctx = canvas.getContext('2d')!
    const text = getComputedStyle(el, placeholder ? '::placeholder' : null)
    ctx.fillStyle = text.color
    ctx.globalAlpha = placeholder ? Number(text.opacity) : 1
    ctx.fillRect(0, 0, 1, 1)
    ctx.globalAlpha = 1
    for (let layer: Element | null = el; layer; layer = layer.parentElement) {
      const style = getComputedStyle(layer)
      if (style.backgroundImage !== 'none' && ctx.getImageData(1, 0, 1, 1).data[3] < 255) {
        throw new Error('图片或渐变底需另做视觉核对')
      }
      ctx.globalCompositeOperation = 'destination-over'
      ctx.fillStyle = style.backgroundColor
      ctx.fillRect(0, 0, 2, 1)
      if (style.opacity !== '1') {
        ctx.globalCompositeOperation = 'destination-in'
        ctx.fillStyle = `rgba(0,0,0,${style.opacity})`
        ctx.fillRect(0, 0, 2, 1)
      }
    }
    return [0, 1].map(x => [...ctx.getImageData(x, 0, 1, 1).data])
  }, placeholder)
  expect.soft(contrast(fg, bg), locator.toString()).toBeGreaterThanOrEqual(4.5)
}
