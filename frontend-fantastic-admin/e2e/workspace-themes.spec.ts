import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const themePalette of ['mrr', 'gr8r']) {
  test(`${themePalette} 深色主题下完整性、关联与迁移指标适应窄屏`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.addInitScript((themePalette) => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        app: { themePalette, colorScheme: 'dark', enableMotion: false },
        layout: { enableMobileAdaptation: true },
      }))
    }, themePalette)
    for (const [url, selector] of [
      ['/operations-center?tab=integrity', '.integrity-panel .mrr-metric-card'],
      ['/data-relations', '.relation-card'],
      ['/oss-migration', '.oss-migration-page .mrr-metric-card'],
    ]) {
      await page.setViewportSize({ width: 1100, height: 850 })
      await page.goto(url)
      const cards = page.locator(selector)
      await expect(cards.first()).toBeVisible()
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', themePalette)
      await expect(page.locator('html')).toHaveClass(/\bdark\b/)
      for (const width of [1100, 760, 390]) {
        await page.setViewportSize({ width, height: 850 })
        await expect.poll(() => cards.evaluateAll(nodes => nodes.length > 0 && nodes.every((node) => {
          const rect = node.getBoundingClientRect()
          return rect.width > 0 && rect.left >= -1 && rect.right <= innerWidth + 1 && node.scrollWidth <= node.clientWidth + 1
        }))).toBe(true)
      }
    }
  })
}
