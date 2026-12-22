import type { Page } from '@playwright/test'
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
      return day.height >= 24 && day.width > 0 && day.height > day.width && ticks.length === 25 && ticks.every((box, index) => Math.abs(box.left - track.left - index * track.width / 24) < 1)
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
  await page.getByRole('button', { name: '收起事件记录' }).click()
  await expect(row).toBeHidden()
  await outage.click()
  await expect(row).toBeVisible()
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

test.describe('公开状态页分区刷新', () => {
  test.use({ timezoneId: 'Asia/Shanghai' })
  const summaryUrl = '**/api/v1/public/status/summary**'
  const minutesUrl = '**/api/v1/public/status/minutes**'

  function summaryResponse(currentStatus: 'UP' | 'DOWN', lastCheckedAt: string) {
    return { json: { code: 200, data: { currentStatus, lastCheckedAt } } }
  }

  async function openStatus(page: Page) {
    await page.clock.setFixedTime(new Date('2026-02-12T12:00:00+08:00'))
    await page.route(summaryUrl, route => route.fulfill(summaryResponse('UP', '2026-02-12T11:59:00')))
    await page.route('**/api/v1/public/status/daily**', route => route.fulfill({ json: { code: 200, data: [
      { date: '2026-02-11', status: 'DOWN', monitoredSeconds: 60, downtimeSeconds: 12 },
    ] } }))
    await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route(minutesUrl, (route) => {
      const date = new URL(route.request().url()).searchParams.get('date')
      const sample = date === '2026-02-11'
        ? { startedAt: '2026-02-11T02:03:00', status: 'DOWN' }
        : { startedAt: `${date}T00:04:00`, status: 'UP' }
      return route.fulfill({ json: { code: 200, data: [sample] } })
    })
    await page.goto('/status')
    const detail = page.getByRole('region', { name: '分时明细' })
    await expect(page.locator('.state-panel h1')).toHaveText('所有服务正常运行')
    await expect(detail.locator('.track-UP')).toHaveAttribute('x', '4')
    return { detail, refresh: page.getByRole('button', { name: '刷新状态', exact: true }) }
  }

  test('分钟请求延迟不阻塞异常摘要，同日失败标明旧数据并可恢复', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    const release = Promise.withResolvers<void>()
    await page.route(summaryUrl, route => route.fulfill(summaryResponse('DOWN', '2026-02-12T12:00:00')), { times: 1 })
    await page.route(minutesUrl, async (route) => {
      await release.promise
      await route.fulfill({ status: 503 })
    }, { times: 1 })
    try {
      await refresh.click()
      await expect(page.locator('.state-panel h1')).toHaveText('服务当前存在异常')
      await expect(refresh).toBeDisabled()
    }
    finally {
      release.resolve()
    }
    await expect(refresh).toBeEnabled()
    await expect(detail.getByRole('alert')).toContainText(/分钟.*刷新失败.*上次/)
    await expect(detail.locator('.track-UP')).toHaveAttribute('x', '4')
    await expect(page.locator('.state-meta strong')).toHaveText('2026-02-12 12:00:00')
    await page.route(minutesUrl, route => route.fulfill({ json: { code: 200, data: [
      { startedAt: '2026-02-12T12:00:00', status: 'DOWN' },
    ] } }), { times: 1 })
    await page.route(summaryUrl, route => route.fulfill(summaryResponse('DOWN', '2026-02-12T12:01:00')), { times: 1 })
    await refresh.click()
    await expect(refresh).toBeEnabled()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expect(page.locator('.state-meta strong')).toHaveText('2026-02-12 12:01:00')
    await expect(detail.locator('.track-DOWN')).toHaveAttribute('x', '720')
  })

  test('历史日已选中时忽略迟到的今日分钟失败', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    const release = Promise.withResolvers<void>()
    await page.route(minutesUrl, async (route) => {
      await release.promise
      await route.fulfill({ status: 503 })
    }, { times: 1 })
    try {
      const sent = page.waitForRequest(minutesUrl)
      await refresh.click()
      await sent
      await page.locator('.day-cell').click()
      await expect(detail.locator('.track-DOWN')).toHaveAttribute('x', '123')
    }
    finally {
      release.resolve()
    }
    await expect(refresh).toBeEnabled()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expect(detail.getByRole('heading', { name: '2026-02-11 · 所选日期' })).toBeVisible()
    await expect(detail.locator('.track-DOWN')).toHaveAttribute('x', '123')
  })

  test('摘要失败保留上次检查时间，分钟仍更新且独立恢复', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    await page.route(summaryUrl, route => route.fulfill({ status: 503 }), { times: 1 })
    await page.route(minutesUrl, route => route.fulfill({ json: { code: 200, data: [
      { startedAt: '2026-02-12T00:05:00', status: 'DOWN' },
    ] } }), { times: 1 })
    await refresh.click()
    await expect(refresh).toBeEnabled()
    await expect(detail.locator('.track-DOWN')).toHaveAttribute('x', '5')
    await expect(detail.getByRole('alert')).toHaveCount(0)
    await expect(page.locator('.state-meta strong')).toHaveText('2026-02-12 11:59:00')
    await expect(page.getByRole('alert')).toContainText(/摘要.*刷新失败.*上次/)
    await expect(page.locator('.state-panel h1')).toHaveText('暂时无法确认当前状态')
    await page.route(summaryUrl, route => route.fulfill(summaryResponse('DOWN', '2026-02-12T12:01:00')), { times: 1 })
    await refresh.click()
    await expect(page.locator('.state-meta strong')).toHaveText('2026-02-12 12:01:00')
    await expect(refresh).toBeEnabled()
    await expect(page.getByRole('alert')).toHaveCount(0)
  })

  test('跨日刷新失败不把昨日轨道当成今日记录', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    await page.clock.setFixedTime(new Date('2026-02-13T00:01:00+08:00'))
    await page.route(minutesUrl, route => route.fulfill({ status: 503 }), { times: 1 })
    await refresh.click()
    await expect(refresh).toBeEnabled()
    await expect(detail.getByRole('heading', { name: '2026-02-13 · 今日' })).toBeVisible()
    await expect(detail.getByRole('alert')).toContainText('当天分钟记录读取失败')
    await expect(detail.locator('.availability-track')).toHaveCount(0)
    await detail.getByRole('button', { name: '重试' }).click()
    await expect(detail.locator('.track-UP')).toHaveAttribute('x', '4')
    await expect(detail.getByRole('alert')).toHaveCount(0)
  })
})

test('每日记录与事件局部失败不遮挡摘要，刷新恢复后可逐日查看', async ({ page }) => {
  let failed = true
  await page.route(/\/api\/v1\/public\/status\/(daily|incidents)\?/, async (route) => {
    if (failed) { return route.fulfill({ status: 503 }) }
    await route.fallback()
  })
  await page.goto('/status')
  await expect(page.getByText('所有服务正常运行', { exact: true })).toBeVisible()
  await expect(page.getByText(/每日记录暂时无法读取/)).toBeVisible()
  await expect(page.getByText(/异常事件读取失败/)).toBeVisible()
  await expect(page.getByText('没有异常事件记录')).toHaveCount(0)
  const refresh = page.getByRole('button', { name: '刷新状态' })
  failed = false
  await refresh.click()
  const days = page.locator('.day-cell')
  await expect(days).toHaveCount(90)
  await expect(page.getByText(/异常事件读取失败/)).toHaveCount(0)
  await days.first().click()
  const prev = page.getByRole('button', { name: '前一天' })
  await expect(prev).toBeDisabled()
  await page.getByRole('button', { name: '后一天' }).click()
  await expect(days.nth(1)).toHaveAttribute('aria-pressed', 'true')
  await page.setViewportSize({ width: 320, height: 800 })
  await prev.click()
  await expect(days.first()).toHaveAttribute('aria-pressed', 'true')
  failed = true
  await refresh.click()
  await expect(page.getByText(/每日记录刷新失败/)).toBeVisible()
  await expect(days.first()).toHaveAttribute('aria-pressed', 'true')
})

test('90 天色条在桌面连续排列，窄屏按 30 天换行并支持跨行导航', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/status')
  const days = page.locator('.day-cell')
  await expect(days).toHaveCount(90)
  const rows = () => days.evaluateAll(nodes => new Set(nodes.map(node => node.getBoundingClientRect().top)).size)
  await expect.poll(rows).toBe(1)
  await page.setViewportSize({ width: 320, height: 844 })
  await expect.poll(rows).toBe(3)
  await days.first().press('ArrowDown')
  await expect(days.nth(30)).toBeFocused()
  await days.nth(30).press('ArrowUp')
  await expect(days.first()).toBeFocused()
})

test('正常时历史事件可按需展开，选择异常日后自动显示对应记录', async ({ page }) => {
  await page.goto('/status')
  await expect(page.locator('.day-cell')).toHaveCount(90)
  const events = page.locator('#status-incidents')
  await expect(events).toBeHidden()
  await page.getByRole('button', { name: '查看历史事件' }).click()
  await expect(events).toBeVisible()
  await page.getByRole('button', { name: '收起事件记录' }).click()
  await expect(events).toBeHidden()
  await page.locator('.day-cell.is-down').first().click()
  await expect(events.locator('.incident-row')).toBeVisible()
})
