import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 档案袋紧凑布局与独立操作`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ palette, scheme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { themePalette: palette, colorScheme: scheme, enableMotion: false }, layout: { enableMobileAdaptation: true } })), { palette, scheme })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/statistics-detail')
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
      const grid = page.locator('.archive-grid')
      const cards = grid.locator('.archive-folder-card')
      await expect(cards.first()).toBeVisible()
      await expect(cards.first().locator('.folder-top .folder-tab')).toHaveText('#1')
      await expect(cards.first().locator('.folder-footer .folder-date')).toBeVisible()
      await expect(cards.first().locator('.folder-code dt')).toHaveText(['病案号', '上架号'])
      const firstBody = cards.first().locator('.folder-card-body')
      const border = await firstBody.evaluate(el => getComputedStyle(el).borderColor)
      await cards.first().hover()
      await expect(firstBody).toHaveCSS('box-shadow', 'none')
      await expect(firstBody).toHaveCSS('border-color', border)
      await expect(cards.first().locator('.folder-tab')).toHaveCSS('border-left-width', '0px')
      await expect(cards.first().locator('.folder-tab')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
      await expect(grid.locator('.folder-layer')).toHaveCount(0)
      await expect(cards.first().locator('.folder-name')).toHaveText('演示患者甲')
      await expect(cards.first().locator('.folder-meta')).toContainText('心内科')
      await expect(cards.first().locator('.folder-date')).toHaveText(/^\d{4}-\d{2}-\d{2}$/)
      await expect.poll(() => cards.first().evaluate(el => el.getBoundingClientRect().height)).toBeLessThanOrEqual(196)
      const second = cards.nth(1)
      await expect(grid.locator('.archive-folder-card.is-selected, .folder-selected-label, .folder-select')).toHaveCount(0)
      const name = second.locator('.folder-name')
      await name.click()
      await expect(grid.locator('.archive-folder-card.is-selected, .folder-selected-label')).toHaveCount(0)
      const action = second.getByRole('button', { name: /查看影像/ })
      await action.focus()
      await expect(action).toBeFocused()
      // Statistics pages are registration values, not observed image counts (R6-B).
      await expect(second.locator('.folder-top .folder-page-count')).toHaveText('15 页')
      await expect(second.locator('.folder-top .folder-page-count')).not.toContainText('页影像')
      await expect(second.locator('.folder-top .folder-type')).toHaveCount(0)
      await expect(second.locator('.folder-footer .folder-page-count')).toHaveCount(0)
      const codes = second.locator('.folder-code-value')
      for (const code of await codes.all()) {
        await expect(code).toHaveCSS('font-weight', '400')
      }
      expect(await codes.nth(0).evaluate(el => getComputedStyle(el).fontSize)).toBe(await codes.nth(1).evaluate(el => getComputedStyle(el).fontSize))
      const bah = second.getByRole('button', { name: /复制病案号/ })
      const sjh = second.getByRole('button', { name: /复制上架号/ })
      await page.mouse.move(0, 0)
      await expect(bah).toHaveCSS('opacity', '0')
      await expect(sjh).toHaveCSS('opacity', '0')
      const before = await codes.first().boundingBox()
      await second.locator('.folder-code').first().hover()
      await expect(bah).toHaveCSS('opacity', '1')
      await expect(sjh).toHaveCSS('opacity', '0')
      expect(await codes.first().boundingBox()).toEqual(before)
      await page.mouse.move(0, 0)
      await sjh.focus()
      await expect(sjh).toHaveCSS('opacity', '1')
      await expect(sjh).toBeFocused()
      await action.focus()
      await expect(sjh).toHaveCSS('opacity', '0')
      await expect(action).toBeVisible()
      for (const width of [1920, 1440, 1100, 760, 390, 320]) {
        await page.setViewportSize({ width, height: 900 })
        await expect(cards.first()).toBeVisible()
        await expect.poll(() => grid.evaluate((el) => {
          const count = getComputedStyle(el).gridTemplateColumns.split(/\s+/).length
          const expected = Math.max(1, Math.floor((el.clientWidth + 12) / 312))
          const bounds = el.getBoundingClientRect()
          return count === expected && [...el.children].every((card) => {
            const rect = card.getBoundingClientRect()
            const fits = [...card.querySelectorAll<HTMLElement>('.folder-code, .folder-meta, .folder-top, .folder-footer')].every(item => item.scrollWidth <= item.clientWidth + 1)
            return fits && rect.left >= bounds.left - 1 && rect.right <= bounds.right + 1 && card.scrollWidth <= card.clientWidth + 1
          })
        })).toBe(true)
        await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
        await expect.poll(() => grid.evaluate((el) => {
          const columns = getComputedStyle(el).gridTemplateColumns.split(/\s+/).length
          return el.children.length % columns
        })).toBe(0)
      }
    })
  }
}

test.describe('触屏档案袋', () => {
  test.use({ hasTouch: true, isMobile: true, viewport: { width: 390, height: 844 } })
  test('无悬停能力时复制操作保持可见', async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.goto('/statistics-detail')
    const card = page.locator('.archive-folder-card').first()
    await expect(card).toBeVisible()
    expect(await page.evaluate(() => matchMedia('(hover: none)').matches)).toBe(true)
    for (const button of await card.locator('.folder-copy').all()) {
      await expect(button).toHaveCSS('opacity', '1')
      await expect(button).toHaveCSS('pointer-events', 'auto')
    }
  })
})
