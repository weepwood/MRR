import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const [palette, theme] of [['mrr', 'light'], ['mrr', 'dark'], ['gr8r', 'light'], ['gr8r', 'dark']] as const) {
  test(`${palette}/${theme} 空表格保留统一的空态留白且窄屏不溢出`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme: theme, themePalette: palette, enableMotion: false, pageTitleStyle: 'card' },
      menu: { mode: 'single' },
      layout: { enableMobileAdaptation: true },
    })), { palette, theme })
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto('/ui-components')
    await expect(page.getByText('组件验收示例', { exact: true })).toBeVisible()
    const panel = page.locator('.mrr-section-card').filter({ hasText: '组件验收示例' }).first()
    const query = page.getByRole('textbox', { name: '筛选示例' })
    await query.fill('no-matching-example')
    await page.getByRole('button', { name: '查询示例' }).click()

    const empty = panel.locator('.el-table__empty-block:visible')
    const emptyText = empty.locator('.el-table__empty-text')
    await expect(emptyText).toHaveText('没有匹配的演示项目')
    await expect.poll(() => empty.evaluate(el => ({
      minHeight: getComputedStyle(el).minHeight,
      height: el.getBoundingClientRect().height,
      centered: Math.abs((el.getBoundingClientRect().top + el.getBoundingClientRect().height / 2)
        - (el.querySelector('.el-table__empty-text')!.getBoundingClientRect().top
          + el.querySelector('.el-table__empty-text')!.getBoundingClientRect().height / 2)) < 1,
    }))).toEqual({ minHeight: '220px', height: 220, centered: true })

    for (const width of [1440, 390, 320]) {
      await page.setViewportSize({ width, height: 900 })
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
      await expect.poll(() => panel.locator('.el-pagination').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
      await expect(empty).toBeVisible()
    }
  })
}
