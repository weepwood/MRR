import { expect, test } from '@playwright/test'
import { prepareVisualPage } from './helpers/ui-page-review'

const ok = (data: unknown) => ({ json: { code: 200, data } })

test('全库有数据但无有效统计日时隐藏均值和峰值，实际零值仍可见', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route('**/api/v1/statistics/summary', route => route.fulfill(ok({
    total: { totalRecords: 120, totalPages: 0 },
    byType: [],
  })))
  let hasDate = false
  await page.route('**/api/v1/statistics/date-summary', route => route.fulfill(ok([
    { date: 'NULL', recordCount: 99, totalPages: 66 },
    { date: '  ', recordCount: 21, totalPages: 34 },
    ...(hasDate ? [{ date: '2026-01-01', recordCount: 0, totalPages: 0 }] : []),
  ])))
  await page.goto('/statistics')
  const grid = page.getByRole('region', { name: '核心统计指标' })
  const range = grid.locator('.statistics-range-metric .mrr-metric-card__value')
  const summary = page.locator('.mrr-stat-strip')
  await expect(page.getByText('暂无扫描趋势数据')).toBeVisible()
  await expect(range).toHaveText('暂无有效日期')
  await expect(grid.locator('.mrr-metric-card__value')).toHaveText(['120', '0', '未知', '暂无有效日期'])
  await expect(page.getByText(/共 .* 个统计日/)).toHaveCount(0)
  await expect(summary).toHaveCount(0)

  hasDate = true
  await page.reload()
  await expect(page.getByText('共 1 个统计日')).toBeVisible()
  await expect(range).toHaveText('2026-01-01 至 2026-01-01')
  await expect(summary.locator('.mrr-stat-tile__value')).toHaveText(['0', '0', '2026-01-01'])
  expect(errors).toEqual([])
})

test('统计趋势出错后可用键盘重试，缺失的每日页数不显示为零或参与峰值', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'dark')
  let attempts = 0
  await page.route('**/api/v1/statistics/date-summary', route => route.fulfill(++attempts === 1
    ? { status: 503, json: { code: 503, message: '合成统计日读取失败' } }
    : ok([{ date: '2026-09-02', recordCount: 3, totalPages: null }, { date: '2026-09-01', recordCount: 1, totalPages: 0 }])))
  await page.goto('/statistics')
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await expect(retry).toBeVisible()
  await expect(page.locator('.mrr-stat-strip')).toHaveCount(0)
  await retry.press('Enter')
  const chart = page.getByRole('region', { name: '扫描趋势' })
  await expect(chart).toBeFocused()
  await expect(chart.getByText('共 2 个统计日')).toBeVisible()
  await expect(chart.locator('.mrr-stat-tile__value')).toHaveText(['未知', '2', '未知'])
  expect(attempts).toBe(2)
  expect(errors).toEqual([])
})
