import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1920, height: 1080 })
})

test('扫描趋势在宽屏并排展示均值和图表，收窄时全宽显示且画布同步', async ({ page }) => {
  let requests = 0
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.endsWith('/statistics/date-summary')) { requests++ }
  })
  await page.goto('/statistics')
  const trend = page.getByRole('region', { name: '扫描趋势' })
  const summary = trend.locator('.mrr-stat-strip')
  const chart = trend.locator('.mrr-chart-card__body')
  const canvas = chart.locator('canvas').first()
  await expect(canvas).toBeVisible()
  await expect(summary.locator('.mrr-stat-tile')).toHaveCount(3)
  const values = await summary.locator('strong').allTextContents()
  for (const width of [1920, 1440, 2560, 390]) {
    await page.setViewportSize({ width, height: width >= 1920 ? 1080 : 900 })
    await expect.poll(async () => {
      const a = await summary.boundingBox()
      const b = await chart.boundingBox()
      const c = await canvas.boundingBox()
      if (!a || !b || !c || Math.abs(b.width - c.width) > 2 || Math.abs(b.height - c.height) > 2) { return false }
      return width >= 1920
        ? a.x + a.width < b.x && Math.abs(a.y - b.y) < 1 && b.width >= 1200 && b.height >= 400
        : a.y + a.height < b.y && Math.abs(a.width - b.width) < 1
    }).toBe(true)
    await expect(summary.locator('strong')).toHaveText(values)
    expect(await trend.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  }
  expect(requests).toBe(1)
})

test('帮助入口桌面恢复两列，操作靠右，收窄后保留焦点与可用状态', async ({ page }) => {
  await page.goto('/help')
  const cards = page.locator('.documentation-card')
  await expect(cards).toHaveCount(4)
  const api = page.getByRole('button', { name: /打开文档.*实时 API 文档/ })
  await expect(api).toBeEnabled()
  await api.focus()
  for (const [width, rowCount] of [[1920, 2], [1440, 2], [390, 4], [2560, 2]]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => cards.evaluateAll((items) => {
      const tops = items.map(el => Math.round(el.getBoundingClientRect().top))
      return new Set(tops).size
    })).toBe(rowCount)
    if (width >= 1440) {
      expect(await cards.evaluateAll(items => items.every((card) => {
        const button = card.querySelector('button')!.getBoundingClientRect()
        const copy = card.querySelector('h2')!.getBoundingClientRect()
        return button.left > copy.right && card.getBoundingClientRect().right - button.right <= 24
      }))).toBe(true)
    }
    await expect(api).toBeFocused()
    await expect(cards.locator('button:disabled')).toHaveCount(3)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
  }
})
