import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

test('公开状态页刷新、日期过滤与清除保持匿名可用', async ({ page }) => {
  let summaries = 0
  await page.route('**/api/v1/public/status/summary**', async (route) => {
    summaries++
    await route.fallback()
  })
  await page.goto('/status')
  await expect(page.getByText('所有服务正常运行', { exact: true })).toBeVisible()
  const initial = summaries
  const refresh = page.getByRole('button', { name: '刷新状态', exact: true })
  await expect(refresh).toHaveClass(/el-button/)
  await refresh.focus()
  await refresh.press('Enter')
  await expect.poll(() => summaries).toBeGreaterThan(initial)
  await expect(refresh).toBeEnabled()
  const day = page.locator('.day-cell.is-down').first()
  await day.click()
  await expect(day).toHaveAttribute('aria-pressed', 'true')
  const clear = page.getByRole('button', { name: '查看全部', exact: true })
  await expect(clear).toHaveClass(/el-button/)
  await clear.click()
  await expect(day).toHaveAttribute('aria-pressed', 'false')
  await expect(clear).toHaveCount(0)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(() => page.locator('html').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
})

test('公开状态页按日期查看明细，键盘预览不请求，切换失败不沿用另一天的数据', async ({ page }) => {
  let requests = 0
  let fail = false
  await page.route('**/api/v1/public/status/minutes**', async (route) => {
    requests++
    if (fail) {
      await route.fulfill({ status: 503 })
    }
    else {
      await route.fallback()
    }
  })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/status')
  const days = page.locator('.day-cell')
  await expect(days).toHaveCount(90)
  await expect(page.locator('.day-cell[tabindex="0"]')).toHaveCount(1)
  const toggle = page.locator('.minute-toggle')
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
  await expect(page.locator('.minute-cell')).toHaveCount(0)
  await toggle.click()
  await expect(page.locator('.minute-cell')).toHaveCount(1440)
  await days.last().press('Home')
  await expect(days.first()).toBeFocused()
  await days.first().press('ArrowRight')
  await expect(days.nth(1)).toBeFocused()
  expect(requests).toBe(1)
  fail = true
  const outage = page.locator('.day-cell.is-down').first()
  await outage.press('Enter')
  await expect(page.getByText('当天分钟记录读取失败')).toBeVisible()
  await expect(page.locator('.minute-cell')).toHaveCount(0)
  fail = false
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.locator('.minute-cell.is-down')).toHaveCount(15)
  await expect(page.locator('.incident-row')).toHaveCount(1)
  for (const width of [1440, 1100, 760, 390, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => page.locator('.status-page').evaluate((el) => {
      const chart = el.querySelector('.availability-chart-card')!.getBoundingClientRect()
      const minutes = el.querySelector('.minute-history-card')!.getBoundingClientRect()
      const blocks = [el, ...el.querySelectorAll('.daily-track, .minute-track, .state-panel, .detail-grid')]
      return blocks.every(node => node.scrollWidth <= node.clientWidth + 1)
        && (window.innerWidth > 920 ? Math.abs(chart.top - minutes.top) < 1 : chart.bottom < minutes.top)
    })).toBe(true)
  }
  expect(requests).toBe(3)
})

test('公开状态页首次失败可以重试，无采样不会宣称正常或把中断显示为零', async ({ page }) => {
  let first = true
  await page.route('**/api/v1/public/status/summary**', async (route) => {
    if (first) {
      first = false
      await route.fulfill({ status: 503 })
    }
    else {
      await route.fulfill({ json: { code: 200, data: { currentStatus: 'NO_DATA', monitoredSeconds: 0, uptimePercentage: 100, downtimeSeconds: 0 } } })
    }
  })
  await page.goto('/status')
  await expect(page.getByRole('heading', { name: '暂时无法读取服务状态' })).toBeVisible()
  await expect(page.locator('.summary-card')).toHaveCount(0)
  await page.getByRole('button', { name: '刷新状态' }).click()
  await expect(page.getByRole('heading', { name: '正在收集运行数据' })).toBeVisible()
  await expect(page.locator('.summary-card strong')).toHaveText(['暂无数据', '暂无数据', '暂无数据'])
  await expect(page.locator('.state-meta strong')).toHaveText('暂无数据')
})

test('公开时间轴精确保留一分钟异常、未采样缺口，键盘与触屏入口双向定位进行中事件', async ({ page }) => {
  const date = '2026-02-12'
  let reads = 0
  await page.route('**/api/v1/public/status/daily**', route => route.fulfill({ json: { code: 200, data: [
    { date, status: 'DOWN', monitoredSeconds: 120, downtimeSeconds: 22 },
  ] } }))
  await page.route('**/api/v1/public/status/minutes**', (route) => {
    reads++
    const selected = new URL(route.request().url()).searchParams.get('date') === date
    return route.fulfill({ json: { code: 200, data: selected
      ? [{ startedAt: '2026-02-12T00:01:00', status: 'DOWN' }, { startedAt: '2026-02-12T00:00:00', status: 'UP' }]
      : [] } })
  })
  await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [
    { startedAt: '2026-02-12T00:01:38', endedAt: null, ongoing: true, reason: '合成中断', durationSeconds: 22 },
  ] } }))
  await page.goto('/status')
  const track = page.locator('.availability-track')
  await expect(track.locator('.track-NO_DATA')).toHaveAttribute('width', '1440')
  await expect(track.locator('.outage-link')).toHaveCount(0)
  await page.locator('.day-cell').click()
  await expect(track.locator('.track-DOWN')).toHaveAttribute('x', '1')
  await expect(track.locator('.track-DOWN')).toHaveAttribute('width', '1')
  await expect(track.locator('.track-NO_DATA')).toHaveAttribute('width', '1438')
  const outage = track.getByRole('button', { name: /00:01–00:02.*查看事件/ })
  for (const width of [1440, 390, 320]) {
    await page.setViewportSize({ width, height: 880 })
    await expect.poll(() => track.evaluate(el => el.scrollWidth <= el.clientWidth + 1 && document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true)
    await expect(outage).toBeVisible()
    await outage.press('Enter')
    const event = page.locator('.incident-row')
    await expect(event).toBeFocused()
    await expect(event).toContainText('仍在持续')
    await expect(event).toContainText('22 秒')
    await event.getByRole('button', { name: /定位时段/ }).click()
    await expect(outage).toBeFocused()
  }
  await expect(page.locator('.minute-cell')).toHaveCount(0)
  await page.locator('.minute-toggle').click()
  await expect(page.locator('.minute-cell.is-down')).toHaveCount(1)
  await expect(page.locator('.minute-cell.is-no-data')).toHaveCount(1438)
  expect(reads).toBe(2)
})
