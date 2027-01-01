import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const palette of ['mrr', 'gr8r']) {
  for (const colorScheme of ['light', 'dark']) {
    test(`${palette}/${colorScheme} 指标卡几何与只读表面稳定`, async ({ page }, info) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ palette, colorScheme }) => {
        localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
          app: { themePalette: palette, colorScheme, radius: 0.75, enableMotion: false, pageTitleStyle: 'card' },
          layout: { enableMobileAdaptation: true },
        }))
      }, { palette, colorScheme })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/statistics')
      const group = page.getByRole('region', { name: '核心统计指标' })
      const cards = group.locator('.mrr-metric-card')
      await expect(cards).toHaveCount(4)
      const card = cards.first()
      // Gr8r intentionally caps both card and icon radii at 10px; MRR follows --radius.
      const expectedCardRadius = palette === 'gr8r' ? '10px' : '12px'
      const expectedExpandedCardRadius = palette === 'gr8r' ? '10px' : '20px'
      const expectedExpandedIconRadius = palette === 'gr8r' ? '10px' : '18px'
      const icon = card.locator('.mrr-metric-card__icon')
      const body = card.locator('.el-card__body')
      await expect(card).toHaveCSS('border-radius', expectedCardRadius)
      await expect(icon).toHaveCSS('border-radius', '10px')
      await expect(icon).toHaveCSS('width', '48px')
      await expect(icon).toHaveCSS('height', '48px')
      await expect(icon).toHaveCSS('font-size', '28px')
      await expect(icon).toHaveCSS('border-top-color', 'rgba(0, 0, 0, 0)')
      await expect(icon).not.toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
      await expect(body).toHaveCSS('padding-left', '20px')
      await expect(body).toHaveCSS('column-gap', '16px')
      await expect.poll(() => card.evaluate((el) => {
        const body = el.querySelector('.el-card__body')!.getBoundingClientRect()
        const icon = el.querySelector('.mrr-metric-card__icon')!.getBoundingClientRect()
        return Math.abs((icon.top + icon.bottom) / 2 - (body.top + body.bottom) / 2)
      })).toBeLessThanOrEqual(1)
      const borderBefore = await card.evaluate(el => getComputedStyle(el).borderColor)
      await card.hover()
      await expect(card).toHaveCSS('border-color', borderBefore)
      await expect(card).toHaveCSS('transform', 'none')
      await group.screenshot({ path: info.outputPath('metrics-desktop.png'), animations: 'disabled' })
      await page.locator('html').evaluate(el => el.style.setProperty('--radius', '1.25rem'))
      await expect(card).toHaveCSS('border-radius', expectedExpandedCardRadius)
      await expect(icon).toHaveCSS('border-radius', expectedExpandedIconRadius)
      await page.setViewportSize({ width: 700, height: 900 })
      await expect(body).toHaveCSS('padding-left', '12px')
      await expect.poll(() => group.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
      await group.screenshot({ path: info.outputPath('metrics-700px.png'), animations: 'disabled' })
    })
  }
}
