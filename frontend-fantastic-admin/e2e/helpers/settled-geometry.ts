import type { Locator } from '@playwright/test'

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
