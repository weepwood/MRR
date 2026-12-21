import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors } from './helpers/resize-errors'

test('监控摘要按容器分栏，运行环境与资源采样互补，连接指标可键盘直达', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.route('**/api/v1/system/memory*', route => route.fulfill({
    json: { code: 200, data: { heap: { used: '213 MB', max: '1 GB' }, nonHeap: { used: '57 MB' }, usagePercent: '20.8%' } },
  }))
  await page.goto('/monitoring')
  const dashboard = page.locator('.monitoring-page')
  await expect(dashboard.locator('h1')).toHaveCount(1)
  await expect(dashboard.getByText('213 MB', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('57 MB', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('20.8%', { exact: true })).toBeVisible()
  for (const width of [1440, 1100, 390]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => dashboard.evaluate((node) => {
      const grid = node.querySelector('.monitor-grid')!
      const summary = node.querySelector('.monitor-summary')!
      const pairs = [...grid.children].map(el => el.getBoundingClientRect())
      const wide = node.clientWidth >= 800
      return {
        summaryColumns: getComputedStyle(summary).gridTemplateColumns.split(' ').length === (wide ? 4 : 2),
        aligned: wide ? Math.abs(pairs[0].top - pairs[1].top) < 1 && Math.abs(pairs[0].bottom - pairs[1].bottom) < 1 : pairs[0].bottom < pairs[1].top,
        contained: [node, grid, summary].every(el => el.scrollWidth <= el.clientWidth + 1),
      }
    })).toEqual({ summaryColumns: true, aligned: true, contained: true })
  }
  const link = dashboard.getByRole('link', { name: '查看数据库连接明细' })
  await link.press('Enter')
  await expect(dashboard.locator('#monitor-connections')).toBeFocused()
  await expect(dashboard.getByText('数据库连接使用率', { exact: true })).toBeInViewport()
  await expect(page).toHaveURL(/\/monitoring$/)
})

test('监控首次快照迟到时不把已滚动的读者拉回年度标题', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 390, height: 844 })
  const pending = Promise.withResolvers<void>()
  await page.route('**/api/v1/system/database/overview*', async (route) => {
    await pending.promise
    await route.fallback()
  })
  await page.goto('/monitoring#response-analysis')
  const region = page.locator('#response-analysis')
  await expect(region).toBeFocused()
  await expect(region.locator('canvas').first()).toBeVisible()
  await page.evaluate(() => window.scrollBy(0, 600))
  const title = region.getByRole('heading', { name: '接口响应分析' })
  await expect(title).not.toBeInViewport()
  pending.resolve()
  await expect(page.getByRole('button', { name: '立即刷新' })).toBeEnabled()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(title).not.toBeInViewport()
})

test('禁用容器查询后监控布局仍跟随可用宽度跨越两个断点', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const errors = await trackResizeErrors(page)
  await page.setViewportSize({ width: 1500, height: 900 })
  await page.goto('/monitoring')
  const shell = page.locator('.monitoring-page')
  await expect(shell.locator('.monitor-facts').first()).toBeVisible()
  await page.addStyleTag({ content: '.monitoring-page { container-type: normal !important; }' })
  for (const width of [800, 799, 510, 511, 960]) {
    await shell.evaluate((el, size) => { el.style.width = `${size}px` }, width)
    await expect.poll(() => shell.evaluate((el) => {
      const columns = (selector: string) => getComputedStyle(el.querySelector(selector)!).gridTemplateColumns.split(' ').length
      return [columns('.monitor-summary'), columns('.monitor-grid'), columns('.monitor-facts')]
    })).toEqual([width >= 800 ? 4 : 2, width >= 800 ? 2 : 1, width <= 510 ? 1 : 2])
  }
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  expect(errors).toEqual([])
})
