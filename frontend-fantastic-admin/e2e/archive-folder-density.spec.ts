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
      await expect(cards.first().locator('.folder-tab')).toHaveCount(1)
      await expect(grid.locator('.folder-layer')).toHaveCount(0)
      await expect(cards.first().locator('.folder-name')).toHaveText('演示患者甲')
      await expect(cards.first().locator('.folder-meta')).toContainText('心内科')
      await expect(cards.first().locator('.folder-date')).toHaveText(/^\d{4}-\d{2}-\d{2}$/)
      await expect.poll(() => cards.first().evaluate(el => el.getBoundingClientRect().height)).toBeLessThanOrEqual(220)
      const second = cards.nth(1)
      await expect(grid.locator('.archive-folder-card.is-selected, .folder-selected-label, .folder-select')).toHaveCount(0)
      const name = second.locator('.folder-name')
      await name.click()
      await expect(grid.locator('.archive-folder-card.is-selected, .folder-selected-label')).toHaveCount(0)
      const action = second.getByRole('button', { name: /查看影像/ })
      await action.focus()
      await expect(action).toBeFocused()
      await expect.poll(() => second.evaluate((el) => {
        const name = el.querySelector('.folder-name')!
        const bah = el.querySelector('.folder-code--primary .folder-code-value')!
        const sjh = el.querySelector('.folder-code:not(.folder-code--primary) .folder-code-value')!
        return Number.parseFloat(getComputedStyle(name).fontSize) > Number.parseFloat(getComputedStyle(el.querySelector('.folder-index')!).fontSize)
          && Number.parseFloat(getComputedStyle(bah).fontSize) > Number.parseFloat(getComputedStyle(sjh).fontSize)
      })).toBe(true)
      await expect(second.getByRole('button', { name: /复制病案号/ })).toBeVisible()
      await expect(second.getByRole('button', { name: /复制上架号/ })).toBeVisible()
      await expect(second.getByRole('button', { name: /查看影像/ })).toBeVisible()
      for (const width of [1920, 1440, 1100, 760, 390, 320]) {
        await page.setViewportSize({ width, height: 900 })
        await expect(cards.first()).toBeVisible()
        await expect.poll(() => grid.evaluate((el) => {
          const count = getComputedStyle(el).gridTemplateColumns.split(/\s+/).length
          const expected = Math.max(1, Math.floor((el.clientWidth + 12) / 312))
          const bounds = el.getBoundingClientRect()
          return count === expected && [...el.children].every((card) => {
            const rect = card.getBoundingClientRect()
            return rect.left >= bounds.left - 1 && rect.right <= bounds.right + 1 && card.scrollWidth <= card.clientWidth + 1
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
