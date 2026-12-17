import { expect, test } from '@playwright/test'

test('系统当前面板复用监控采样，真实趋势从第二点产生，不把缺失写成零', async ({ page }) => {
  let samples = 0
  await page.clock.install()
  await page.route(/\/api\/v1\/system\/(?:info|memory|database\/overview)(?:\?|$)/, async (route) => {
    const path = new URL(route.request().url()).pathname
    const data = path.endsWith('/info')
      ? { operatingSystem: { systemLoadAverage: '-1', availableProcessors: '8' } }
      : path.endsWith('/memory')
        ? { usagePercent: `${(++samples === 1 ? 25 : 42)}%` }
        : { connections: { total: 0 }, database: { max_connections: 100, size_bytes: 1073741824 } }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/monitoring')
  const panel = page.getByRole('region', { name: '系统当前状态' })
  const heap = panel.getByRole('group', { name: 'JVM 堆内存' })
  await expect(heap.getByText('25.0%', { exact: true })).toBeVisible({ timeout: 6_000 })
  await expect(panel.getByRole('group', { name: '系统负载' }).getByText('暂无数据', { exact: true })).toBeVisible()
  await expect(panel.getByRole('group', { name: '数据库连接' }).getByText('0', { exact: true })).toBeVisible()
  await expect(panel.getByRole('group', { name: '数据库容量' }).getByText('1.00 GB', { exact: true })).toBeVisible()
  await expect(heap.locator('polyline')).toHaveCount(0)
  await page.clock.runFor(15_000)
  await expect(heap.getByText('42.0%', { exact: true })).toBeVisible()
  await expect(heap.locator('polyline')).toHaveCount(1)
  await expect.poll(() => heap.locator('polyline').getAttribute('points')).toMatch(/\S+ \S+/)
  const range = panel.getByRole('radiogroup', { name: '资源趋势时间范围' })
  await expect(range.getByRole('radio', { name: '2 分钟' })).toBeChecked()
  const trend = heap.locator('polyline')
  const wide = await trend.getAttribute('points')
  await range.getByText('1 分钟').click()
  await expect(range.getByRole('radio', { name: '1 分钟' })).toBeChecked()
  await expect.poll(() => trend.getAttribute('points')).not.toBe(wide)
  await expect(heap.getByText('2 个有效点')).toBeVisible()
  await expect(heap.getByText(/峰值 42\.0% · \d{2}:\d{2}:\d{2}/)).toBeVisible()
  await range.getByText('2 分钟').click()
  await expect(trend).toHaveAttribute('points', wide!)
  expect(samples).toBe(2)
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => panel.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  }
})

test('数据库容量为零时不显示为缺失，运行不足一分钟显示秒数', async ({ page }) => {
  await page.route('**/api/v1/system/database/overview**', route => route.fulfill({
    json: { code: 200, data: { database: { size_bytes: 0, uptime_seconds: 42 } } },
  }))
  const overview = page.waitForResponse('**/api/v1/system/database/overview**')
  await page.goto('/monitoring')
  expect((await overview).ok()).toBe(true)
  await expect(page.locator('dt').filter({ hasText: /^数据库大小$/ }).locator('+ dd')).toHaveText('0 B', { timeout: 4000 })
  await expect(page.locator('dt').filter({ hasText: /^运行时长$/ }).locator('+ dd')).toHaveText('42 秒')
})
