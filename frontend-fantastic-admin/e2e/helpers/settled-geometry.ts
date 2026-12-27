import type { Locator, Page } from '@playwright/test'
import { expect } from '@playwright/test'

// 只等待取样前的有限动画。不关闭动画，后续交互仍按原精度测量。
export async function settleGeometry(root: Locator) {
  await root.evaluate(async (element) => {
    await document.fonts.ready
    const frame = () => new Promise<void>(resolve => requestAnimationFrame(() => resolve()))
    await frame()
    const motions = element.getAnimations({ subtree: true })
      .filter(animation => animation.playState === 'running' && Number.isFinite(animation.effect?.getComputedTiming().endTime))
    await Promise.allSettled(motions.map(animation => animation.finished))
    await frame()
  })
}

// Element Plus 在少于 1px 的空间不足时也会显示省略号，整数 scrollWidth 无法辨别。
export async function expectSegmentLabels(scope: Page | Locator, width: number, labels?: string[]) {
  const captions = scope.locator('.el-segmented__item-label')
  const measure = () => captions.evaluateAll(els => els.map((el) => {
    const box = el.getBoundingClientRect()
    if (!box.height || getComputedStyle(el).visibility === 'hidden') { return 'hidden' }
    const text = document.createRange()
    text.selectNodeContents(el)
    return box.width > 0 && text.getBoundingClientRect().width <= box.width ? 'fit' : 'clipped'
  }))
  const options = { message: `${width}px 下分段选项名称不能被截断`, timeout: 3000 }
  if (labels) {
    await expect(captions).toHaveText(labels)
    await expect.poll(measure, options).toEqual(labels.map(() => 'fit'))
  }
  else {
    // 页面矩阵允许当前页没有分段控件，也允许尚未展开的页签内有隐藏项。
    await expect.poll(measure, options).not.toContain('clipped')
  }
}

// 空输入框的 scrollWidth 不含占位文本。按实际字体测量，并扣除输入框自身的内边距。
// 报错仅包含序号和尺寸，不带表单内容。
export async function expectInputHints(inputs: Locator, width: number) {
  const sizes = await inputs.evaluateAll((nodes) => {
    const ctx = document.createElement('canvas').getContext('2d')!
    return nodes.map((node, index) => {
      if (!(node instanceof HTMLInputElement)) { throw new TypeError('必须测量原生输入框') }
      const text = getComputedStyle(node, '::placeholder')
      const style = getComputedStyle(node)
      ctx.font = `${text.fontWeight} ${text.fontSize} ${text.fontFamily}`
      const spacing = Number.parseFloat(text.letterSpacing) || 0
      return {
        index,
        available: node.clientWidth - Number.parseFloat(style.paddingLeft) - Number.parseFloat(style.paddingRight),
        required: Math.ceil(ctx.measureText(node.placeholder).width + spacing * node.placeholder.length),
      }
    })
  })
  expect(sizes.length).toBeGreaterThan(0)
  expect.soft(sizes.filter(({ required, available }) => !required || required > available), `${width}px 下输入提示应完整可读`).toEqual([])
}
