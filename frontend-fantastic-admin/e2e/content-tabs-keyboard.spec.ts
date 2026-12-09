import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const { path, selector } of [
  { path: '/auth-test', selector: '.test-tabs' },
  { path: '/operations-center', selector: '.diagnostics-tabs' },
  { path: '/oss-migration', selector: '.workspace-tabs' },
  { path: '/patients', selector: '.detail-tabs' },
  { path: '/data-relations', selector: '.workbench-tabs' },
]) {
  test(`${path} 内容页签首尾导航保留焦点及唯一选中状态`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.goto(path)
    const tablist = page.locator(selector).locator(':scope > .el-tabs__header').getByRole('tablist')
    const tabs = tablist.getByRole('tab')
    await expect.poll(() => tabs.count()).toBeGreaterThanOrEqual(2)
    const first = tabs.first()
    const last = tabs.last()
    await first.focus()
    await page.keyboard.press('End')
    await expect(last).toBeFocused()
    await expect(last).toHaveAttribute('aria-selected', 'true')
    await expect(tablist.locator('[aria-selected="true"]')).toHaveCount(1)
    await page.keyboard.press('Home')
    await expect(first).toBeFocused()
    await expect(first).toHaveAttribute('aria-selected', 'true')
    await expect(tablist.locator('[aria-selected="true"]')).toHaveCount(1)
    await expect(first).toBeInViewport()
  })
}
