import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors } from './helpers/resize-errors'
import { settleGeometry } from './helpers/settled-geometry'

for (const { path, selector } of [
  { path: '/auth-test', selector: '.test-tabs' },
  { path: '/operations-center', selector: '.diagnostics-tabs' },
  { path: '/oss-migration', selector: '.workspace-tabs' },
  { path: '/data-relations', selector: '.workbench-tabs' },
  { path: '/data-exchange', selector: '.dataset-tabs' },
]) {
  test(`${path} 内容页签首尾导航保留焦点及唯一选中状态`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    const errors = await trackResizeErrors(page)
    await page.goto(path)
    await expect(page.locator(selector)).toHaveClass(/mrr-segmented-tabs/)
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
    if (path === '/oss-migration') {
      await expect(page.locator(`${selector}.mrr-segmented-tabs--sticky`)).toHaveCount(1)
      await expect(page.locator('.workspace-tabs')).toHaveCSS('position', 'sticky')
      await expect(page.locator('.workspace-tabs > .el-tabs__header')).toHaveCSS('position', 'static')
    }
    else {
      await expect(page.locator(`${selector}.mrr-segmented-tabs--sticky`)).toHaveCount(1)
      await expect(page.locator(`${selector} > .el-tabs__header`)).toHaveCSS('position', 'sticky')
      // 页签切换由 v-show 完成，显示时重放淡入动画，避免内容硬切。
      await expect.poll(() => page.locator(`${selector} .el-tab-pane:visible`).first().evaluate(el => getComputedStyle(el).animationName)).toBe('mrr-segmented-pane-enter')
    }
    if (path === '/oss-migration') {
      const card = page.locator('.workspace-card')
      await expect(card).toHaveClass(/mrr-section-card/)
      await expect(card.locator('.el-card__header')).toHaveCount(0)
      for (const width of [1440, 390]) {
        await page.setViewportSize({ width, height: 900 })
        await expect(card.locator('.el-card__body')).toHaveCSS('padding-top', '8px')
        await expect.poll(() => card.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
        await expect(card.locator('.mrr-filter-bar')).toBeVisible()
      }
    }
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    expect(errors).toEqual([])
  })
}

test('迁移记录长目录保持单行并可查看完整内容', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const errors = await trackResizeErrors(page)
  await page.goto('/oss-migration')
  const card = page.locator('.workspace-card')
  const folder = card.locator('tbody tr').first().locator('td').nth(5).locator('.cell')
  await expect(folder).toBeVisible()
  await expect.poll(() => folder.evaluate(el => el.scrollWidth > el.clientWidth && getComputedStyle(el).whiteSpace === 'nowrap')).toBe(true)
  const directory = (await folder.textContent())?.trim() ?? ''
  expect(directory.length).toBeGreaterThan(0)
  await folder.hover()
  await expect(page.getByRole('tooltip').filter({ hasText: directory })).toBeVisible()
  expect(errors).toEqual([])
})

for (const path of ['/operations-center', '/data-relations']) {
  test(`${path} 窄屏导航始终露出键盘选中项，窗口变化后仍能定位`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    const errors = await trackResizeErrors(page)
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(path)
    const strip = page.locator('.mrr-segmented-tabs').first()
    const header = strip.locator(':scope > .el-tabs__header')
    const viewport = header.locator('.el-tabs__nav-wrap')
    const tabs = header.getByRole('tab')
    const first = tabs.first()
    const last = tabs.last()
    await expect(first).toBeVisible()
    await expect.poll(() => viewport.evaluate(el => el.scrollWidth - el.clientWidth)).toBeGreaterThan(50)
    const visible = () => viewport.evaluate((el) => {
      const bounds = el.getBoundingClientRect()
      const current = el.querySelector('[role="tab"][aria-selected="true"]')?.getBoundingClientRect()
      return !!current && current.left >= bounds.left - 1 && current.right <= bounds.right + 1
    })
    await expect(strip).toHaveAttribute('data-mask-start', 'false')
    await expect(strip).toHaveAttribute('data-mask-end', 'true')
    await first.press('End')
    await expect(last).toBeFocused()
    await expect(last).toHaveAttribute('aria-selected', 'true')
    await expect.poll(visible).toBe(true)
    await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBeGreaterThan(50)
    await expect(strip).toHaveAttribute('data-mask-start', 'true')
    await expect(strip).toHaveAttribute('data-mask-end', 'false')
    await page.setViewportSize({ width: 1440, height: 900 })
    await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBe(0)
    await expect(strip).toHaveAttribute('data-mask-start', 'false')
    await expect(strip).toHaveAttribute('data-mask-end', 'false')
    await page.setViewportSize({ width: 350, height: 780 })
    await expect(strip).toHaveAttribute('data-mask-start', 'true')
    await expect.poll(visible).toBe(true)
    await last.press('Home')
    await expect(first).toBeFocused()
    await expect(first).toHaveAttribute('aria-selected', 'true')
    await expect.poll(visible).toBe(true)
    await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBe(0)
    await expect(strip).toHaveAttribute('data-mask-start', 'false')
    await expect(strip).toHaveAttribute('data-mask-end', 'true')
    // 手动横滑不触发选择，也不能被定位逻辑拉回。
    await viewport.evaluate((el) => { el.scrollLeft = (el.scrollWidth - el.clientWidth) / 2 })
    await expect(strip).toHaveAttribute('data-mask-start', 'true')
    await expect(strip).toHaveAttribute('data-mask-end', 'true')
    await expect(first).toHaveAttribute('aria-selected', 'true')

    // 稳定触发手势之后的宽度变化，模拟侧栏过渡的最后一帧。
    await settleGeometry(page.locator('body'))
    const before = await viewport.evaluate((el) => {
      el.scrollLeft = Math.round((el.scrollWidth - el.clientWidth) / 3)
      return { width: el.clientWidth, left: el.scrollLeft }
    })
    expect(before.left).toBeGreaterThan(0)
    await page.setViewportSize({ width: 330, height: 780 })
    await expect.poll(() => viewport.evaluate(el => el.clientWidth)).toBeLessThan(before.width)
    await settleGeometry(page.locator('body'))
    expect(await viewport.evaluate(el => el.scrollLeft)).toBe(before.left)
    await expect(strip).toHaveAttribute('data-mask-start', 'true')
    await expect(strip).toHaveAttribute('data-mask-end', 'true')
    await first.press('End')
    await expect(last).toBeFocused()
    await expect(last).toHaveAttribute('aria-selected', 'true')
    await expect.poll(visible).toBe(true)
    await expect(strip).toHaveAttribute('data-mask-end', 'false')
    expect(errors).toEqual([])
  })
}
