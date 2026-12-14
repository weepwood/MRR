import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors } from './helpers/resize-errors'

for (const path of ['/logs', '/runtime-errors', '/audit-images', '/operations-center']) {
  test(`${path} 连续跨越筛选断点时不产生 ResizeObserver 循环`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    const errors = await trackResizeErrors(page)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(path)
    if (path === '/operations-center') {
      await expect(page.locator('.circuit-history-filters')).toBeVisible({ timeout: 15000 })
    }
    const dashboard = path === '/operations-center'
    const bar = page.locator(dashboard ? '.overview-dashboard' : '.mrr-filter-bar:visible').first()
    const compact = dashboard ? /overview-dashboard--compact/ : /mrr-filter-bar--narrow/
    await expect(bar).toBeVisible({ timeout: 15000 })
    for (const width of [1440, 768, 375, 320, 1440, 390, 1280]) {
      await page.setViewportSize({ width, height: 900 })
      await page.evaluate(async () => {
        for (let frame = 0; frame < 5; frame++) {
          await new Promise(requestAnimationFrame)
        }
      })
      await expect(bar).toBeVisible()
      if (width === 320) { await expect(bar).toHaveClass(compact) }
      if (width === 1440) { await expect(bar).not.toHaveClass(compact) }
    }
    expect(errors).toEqual([])
  })
}
