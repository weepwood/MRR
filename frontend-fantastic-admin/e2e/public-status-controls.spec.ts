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
  await expect(page.locator('.hour-tick')).toHaveCount(25)
  await expect(page.locator('.minute-cell, .minute-toggle, .availability-chart-card')).toHaveCount(0)
  await days.first().hover()
  await expect(page.locator('.day-tooltip')).toHaveText((await days.first().getAttribute('aria-label'))!)
  await days.last().press('Home')
  await expect(days.first()).toBeFocused()
  await days.first().press('ArrowRight')
  await expect(days.nth(1)).toBeFocused()
  await expect(page.locator('.day-tooltip')).toHaveText((await days.nth(1).getAttribute('aria-label'))!)
  await days.nth(1).press('Escape')
  await expect(page.locator('.day-tooltip')).toHaveCount(0)
  expect(requests).toBe(1)
  fail = true
  const outage = page.locator('.day-cell.is-down').first()
  await outage.press('Enter')
  await expect(page.getByText('当天分钟记录读取失败')).toBeVisible()
  await expect(page.locator('.minute-cell')).toHaveCount(0)
  fail = false
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.locator('.track-DOWN')).toHaveAttribute('width', '15')
  await expect(page.locator('.incident-row')).toHaveCount(1)
  for (const width of [1440, 1100, 760, 390, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => page.locator('.status-page').evaluate((el) => {
      const ticks = [...el.querySelectorAll('.hour-tick')].map(node => node.getBoundingClientRect())
      const labels = [...el.querySelectorAll('.hour-tick > span')].map(node => node.getBoundingClientRect()).filter(box => box.width > 0)
      const track = el.querySelector('.availability-track svg')!.getBoundingClientRect()
      const day = el.querySelector('.day-cell')!.getBoundingClientRect()
      const blocks = [el, ...el.querySelectorAll('.daily-track, .track-axis, .state-panel, .incidents-card')]
      return Math.abs(day.width - day.height) <= 1 && ticks.length === 25 && ticks.every((box, index) => Math.abs(box.left - track.left - index * track.width / 24) < 1)
        && labels.length === (window.innerWidth <= 560 ? 5 : 9)
        && labels.every((box, index) => index === 0 || box.left >= labels[index - 1]!.right)
        && blocks.every(node => node.scrollWidth <= node.clientWidth + 1)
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

test('公开时间轴精确保留一分钟异常、未采样缺口，合并进行中事件与独立采样', async ({ page }) => {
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
  await expect(page.locator('.incident-row')).toHaveCount(1)
  const event = page.locator('.incident-row[data-source="record"]')
  await expect(event).toContainText('仍在持续')
  await expect(event).toContainText('22 秒')
  await expect(page.locator('.outage-link, .incident-jump, .minute-cell')).toHaveCount(0)
  expect(reads).toBe(2)
})

test('仅采样命中时保留异常分钟，不补造事件或按整分钟推断时长', async ({ page }) => {
  await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.goto('/status')
  await page.locator('.day-cell.is-down').first().click()
  const row = page.locator('.incident-row[data-source="sample"]')
  await expect(row).toHaveCount(1)
  await expect(row).toContainText('15 个异常分钟')
  await expect(row).toContainText('实际中断时长未知')
  await expect(page.locator('.incident-row[data-source="record"]')).toHaveCount(0)
})

test('异常事件和轨道双向定位，刻度标签保持单行', async ({ page }) => {
  let reads = 0
  await page.route('**/api/v1/public/status/minutes**', async (route) => { reads++; await route.fallback() })
  await page.goto('/status')
  await page.locator('.day-cell.is-down').first().click()
  const section = page.getByRole('region', { name: '全天运行时间轴', exact: true })
  const row = page.locator('.incident-row[data-source="record"]').first()
  const button = row.getByRole('button', { name: '在时间轴定位' })
  const outage = section.locator('.track-DOWN').first()
  await expect(outage).toHaveAttribute('width', '15')
  await button.press('Enter', { timeout: 5_000 })
  await expect(button).toHaveAttribute('aria-pressed', 'true')
  await expect(section.locator('.track-selected')).toHaveAttribute('x', (await outage.getAttribute('x'))!)
  await expect(section.locator('.track-selected')).toHaveAttribute('width', '15')
  await button.press('Enter')
  await expect(section.locator('.track-selected')).toHaveCount(0)
  await outage.click()
  await expect(button).toBeFocused()
  await expect(button).toHaveAttribute('aria-pressed', 'true')
  expect(reads).toBe(2)
  for (const width of [1440, 760, 390, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => section.locator('.hour-tick > span').evaluateAll(nodes =>
      nodes.filter(node => node.getClientRects().length > 0).every((node) => {
        const style = getComputedStyle(node)
        const rect = node.getBoundingClientRect()
        return style.whiteSpace === 'nowrap' && rect.width > 10 && rect.height < 24
      }),
    )).toBe(true)
  }
  await page.getByRole('button', { name: '查看全部' }).click()
  await expect(section.locator('.track-selected')).toHaveCount(0)
})
