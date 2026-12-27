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
  await expect(refresh).toBeFocused()
  const today = page.getByRole('button', { name: '今天', exact: true })
  await expect(today).toBeDisabled()
  const day = page.locator('.day-cell.is-down').first()
  await day.click()
  await expect(day).toHaveAttribute('aria-pressed', 'true')
  await expect(today).toBeEnabled()
  await expect(page.getByRole('button', { name: '查看当天事件' })).toBeVisible()
  await today.press('Enter')
  await expect(day).toHaveAttribute('aria-pressed', 'false')
  await expect(page.getByRole('region', { name: '分时明细' })).toBeFocused()
  await expect(today).toBeDisabled()
  await expect(page.getByRole('button', { name: '查看历史事件' })).toBeVisible()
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
  await expect(page.locator('.day-samples')).toBeVisible()
  await expect(page.locator('.minute-cell, .minute-toggle, .availability-chart-card')).toHaveCount(0)
  await days.first().hover()
  await expect(page.locator('.day-tooltip')).toHaveText((await days.first().getAttribute('aria-label'))!)
  await days.last().press('Home')
  await expect(days.first()).toBeFocused()
  await days.first().press('ArrowRight')
  await expect(days.nth(1)).toBeFocused()
  await expect(days.nth(1)).toHaveAttribute('tabindex', '0')
  await expect(days.last()).toHaveAttribute('tabindex', '-1')
  await expect(page.locator('.day-tooltip')).toHaveText((await days.nth(1).getAttribute('aria-label'))!)
  await days.nth(1).press('Escape')
  await expect(page.locator('.day-tooltip')).toHaveCount(0)
  await page.keyboard.press('Tab')
  await expect(page.getByRole('button', { name: '前一天' })).toBeFocused()
  expect(requests).toBe(1)
  fail = true
  const outage = page.locator('.day-cell.is-down').first()
  await outage.press('Enter')
  await expect(page.getByText('当天分钟记录读取失败')).toBeVisible()
  await expect(page.locator('.minute-cell')).toHaveCount(0)
  fail = false
  await page.getByRole('button', { name: '重试' }).press('Enter')
  await expect(page.locator('.sample-ranges')).toContainText('共 15 分钟')
  await expect(page.getByRole('region', { name: '分时明细' })).toBeFocused()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  for (const width of [1440, 1100, 760, 601, 600, 401, 390, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => page.locator('.status-page').evaluate((el) => {
      const day = el.querySelector('.day-cell')!.getBoundingClientRect()
      const box = (selector: string) => el.querySelector(selector)!.getBoundingClientRect()
      const legend = box('.legend')
      const action = box('.history-action')
      const title = box('.day-detail h2')
      const controls = box('.date-controls')
      const aligned = (a: DOMRect, b: DOMRect) => a.right <= b.left && Math.abs(a.top + a.height / 2 - b.top - b.height / 2) < 1
      const blocks = [el, ...el.querySelectorAll('.daily-track, .sample-counts, .sample-ranges, .state-panel, .day-detail')]
      return day.height >= 24 && day.width > 0 && day.height > day.width
        && aligned(legend, action) && aligned(title, controls)
        && blocks.every(node => node.scrollWidth <= node.clientWidth + 1)
    })).toBe(true)
  }
  expect(requests).toBe(3)
})

test('逐日导航到边界时保留键盘入口，只在用户仍等待重试时恢复焦点', async ({ page }) => {
  let release!: () => void
  const pending = new Promise<void>((resolve) => { release = resolve })
  let attempts = 0
  await page.goto('/status')
  const detail = page.getByRole('region', { name: '分时明细' })
  await expect(detail.getByRole('region', { name: '当日采样' })).toBeVisible()
  const previous = detail.getByRole('button', { name: '前一天' })
  const next = detail.getByRole('button', { name: '后一天' })
  const days = page.locator('.day-cell')
  await days.nth(1).press('Enter')
  await previous.press('Enter')
  await expect(previous).toBeDisabled()
  await expect(detail).toBeFocused()
  await expect(days.first()).toHaveAttribute('aria-pressed', 'true')
  await days.nth(88).press('Enter')
  await next.press('Enter')
  await expect(next).toBeDisabled()
  await expect(detail).toBeFocused()
  await expect(days.last()).toHaveAttribute('aria-pressed', 'true')
  await expect(detail).toHaveAttribute('aria-busy', 'false')

  await page.route('**/api/v1/public/status/minutes**', async (route) => {
    if (++attempts <= 2) { return route.fulfill({ status: 503 }) }
    await pending
    return route.fallback()
  })
  const retry = detail.getByRole('button', { name: '重试', exact: true })
  try {
    await previous.press('Enter')
    await retry.press('Enter')
    await expect.poll(() => attempts).toBe(2)
    await expect(retry).toBeFocused()
    await retry.press('Enter')
    await expect.poll(() => attempts).toBe(3)
    await previous.focus()
  }
  finally { release() }
  await expect(detail.getByRole('region', { name: '当日采样' })).toBeVisible()
  await expect(previous).toBeFocused()
  expect(attempts).toBe(3)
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
  await page.getByRole('button', { name: '刷新状态' }).press('Enter')
  await expect(page.getByRole('heading', { name: '正在收集运行数据' })).toBeVisible()
  await expect(page.getByRole('button', { name: '刷新状态' })).toBeFocused()
  await expect(page.locator('.summary-card strong')).toHaveText(['暂无数据', '暂无数据', '暂无数据'])
  await expect(page.locator('.state-meta strong')).toHaveText('暂无数据')
})

test('当日明细精确保留一分钟异常、未采样缺口，合并进行中事件与独立采样', async ({ page }) => {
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
  const detail = page.locator('.day-samples')
  await expect(detail).toContainText('当天暂无有效采样')
  await page.locator('.day-cell').click()
  await expect(detail.locator('.sample-ranges')).toContainText('00:01 – 00:02')
  await expect(detail.locator('dd')).toHaveText(['1 分钟', '1 分钟', '1438 分钟'])
  await page.getByRole('button', { name: '查看当天事件' }).click()
  await expect(page.locator('.incident-row')).toHaveCount(1)
  const event = page.locator('.incident-row[data-source="record"]')
  await expect(event).toContainText('00:01:38 至今')
  await expect(event).toContainText('22 秒')
  await expect(page.locator('.outage-link, .incident-jump, .minute-cell')).toHaveCount(0)
  expect(reads).toBe(2)
})

test('仅采样命中时保留异常分钟，不补造事件或按整分钟推断时长', async ({ page }) => {
  await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.goto('/status')
  await page.locator('.day-cell.is-down').first().click()
  await page.getByRole('button', { name: '查看当天事件' }).click()
  const row = page.locator('.incident-row[data-source="sample"]')
  await expect(row).toHaveCount(1)
  await expect(row).toContainText('采样时段 15 分钟')
  await expect(row).toContainText('实际中断时长未知')
  await expect(page.locator('.incident-row[data-source="record"]')).toHaveCount(0)
})

test('从历史事件切换到相应日期，自动关闭弹窗并显示当天采样', async ({ page }) => {
  let reads = 0
  await page.route('**/api/v1/public/status/minutes**', async (route) => { reads++; await route.fallback() })
  await page.goto('/status')
  await expect(page.locator('.day-samples')).toBeVisible()
  await page.getByRole('button', { name: '查看历史事件' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await dialog.getByRole('button', { name: '查看当天' }).first().press('Enter')
  await expect(dialog).toBeHidden()
  await expect(page.getByRole('region', { name: '分时明细' })).toBeFocused()
  await expect(page.locator('.day-cell.is-down[aria-pressed="true"]')).toHaveCount(1)
  await expect(page.locator('.sample-ranges')).toContainText('共 15 分钟')
  expect(reads).toBe(2)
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
    await expect(detail.locator('.sample-caption')).toContainText('最后采样 00:04')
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
      await expect(page.getByRole('dialog')).toHaveCount(0)
    }
    finally {
      release.resolve()
    }
    await expect(refresh).toBeEnabled()
    await expect(detail.getByRole('alert')).toContainText(/分钟.*刷新失败.*上次/)
    await expect(detail.locator('.sample-caption')).toContainText('最后采样 00:04')
    await expect(page.locator('.state-meta strong')).toHaveText('2026-02-12 12:00:00')
    await page.route(minutesUrl, route => route.fulfill({ json: { code: 200, data: [
      { startedAt: '2026-02-12T12:00:00', status: 'DOWN' },
    ] } }), { times: 1 })
    await page.route(summaryUrl, route => route.fulfill(summaryResponse('DOWN', '2026-02-12T12:01:00')), { times: 1 })
    await refresh.click()
    await expect(refresh).toBeEnabled()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expect(page.locator('.state-meta strong')).toHaveText('2026-02-12 12:01:00')
    await expect(detail.locator('.sample-ranges')).toContainText('12:00')
  })

  test('收到无效分时记录时保留同日样本并明确提示，切日失败不复用样本', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    await page.route(minutesUrl, route => route.fulfill({ json: { code: 200, data: [null] } }), { times: 2 })
    await refresh.press('Enter')
    await expect(detail.getByRole('alert')).toContainText(/分钟.*刷新失败.*上次/)
    await expect(detail.locator('.sample-caption')).toContainText('最后采样 00:04')
    await page.locator('.day-cell').press('Enter')
    await expect(detail.getByRole('alert')).toContainText('当天分钟记录读取失败')
    await expect(detail.locator('.sample-caption')).toHaveCount(0)
    await detail.getByRole('button', { name: '重试' }).press('Enter')
    await expect(detail.locator('.sample-ranges')).toContainText('02:03')
    await expect(detail).toBeFocused()
    await expect(detail.getByRole('alert')).toHaveCount(0)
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
      await expect(detail.locator('.sample-ranges')).toContainText('02:03')
    }
    finally {
      release.resolve()
    }
    await expect(refresh).toBeEnabled()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expect(detail.getByRole('heading', { name: '2026-02-11 · 所选日期' })).toBeVisible()
    await expect(detail.locator('.sample-ranges')).toContainText('02:03')
  })

  test('摘要失败保留上次检查时间，分钟仍更新且独立恢复', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    await page.route(summaryUrl, route => route.fulfill({ status: 503 }), { times: 1 })
    await page.route(minutesUrl, route => route.fulfill({ json: { code: 200, data: [
      { startedAt: '2026-02-12T00:05:00', status: 'DOWN' },
    ] } }), { times: 1 })
    await refresh.click()
    await expect(refresh).toBeEnabled()
    await expect(detail.locator('.sample-ranges')).toContainText('00:05')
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

  test('跨日刷新失败不把昨日采样当成今日记录', async ({ page }) => {
    const { detail, refresh } = await openStatus(page)
    await page.clock.setFixedTime(new Date('2026-02-13T00:01:00+08:00'))
    await page.route(minutesUrl, route => route.fulfill({ status: 503 }), { times: 1 })
    await refresh.click()
    await expect(refresh).toBeEnabled()
    await expect(detail.getByRole('heading', { name: '2026-02-13 · 今日' })).toBeVisible()
    await expect(detail.getByRole('alert')).toContainText('当天分钟记录读取失败')
    await expect(detail.locator('.day-samples')).toHaveCount(0)
    await detail.getByRole('button', { name: '重试' }).click()
    await expect(detail.locator('.sample-caption')).toContainText('最后采样 00:04')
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
  await page.getByRole('button', { name: '查看历史事件' }).click()
  await expect(page.getByRole('dialog').getByRole('alert')).toContainText('异常事件读取失败')
  await expect(page.getByText('暂无异常事件记录')).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toBeHidden()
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

test('选日不展开事件，显式打开后可按 Escape 关闭', async ({ page }) => {
  await page.goto('/status')
  await expect(page.locator('.day-cell')).toHaveCount(90)
  await expect(page.locator('footer, .availability-track, .hour-tick')).toHaveCount(0)
  const events = page.getByRole('dialog')
  await expect(events).toBeHidden()
  await page.locator('.day-cell.is-down').first().click()
  await expect(page.locator('.sample-ranges')).toBeVisible()
  await expect(events).toBeHidden()
  await page.getByRole('button', { name: '查看当天事件' }).click()
  await expect(events.locator('.incident-row')).toBeVisible()
  await expect(page.getByText('收起事件记录')).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(events).toBeHidden()
  await expect(page.locator('.day-cell.is-down').first()).toHaveAttribute('aria-pressed', 'true')
})

test('历史事件按日期倒序分组，同一天只显示一个入口，窄屏可查跨日事件', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 })
  const data = ['2026-04-10', '2026-04-11'].map(date => ({ date, status: 'DOWN', monitoredSeconds: 3600, downtimeSeconds: 30 }))
  await page.route('**/api/v1/public/status/daily**', route => route.fulfill({ json: { code: 200, data } }))
  await page.route('**/api/v1/public/status/minutes**', route => route.fulfill({ json: { code: 200, data: [] } }))
  const record = { startedAt: '2026-04-10T23:59:50', endedAt: '2026-04-11T00:00:20', durationSeconds: 30, reason: '跨日异常', ongoing: false }
  await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [
    record,
    { ...record, startedAt: '2026-04-11T01:00:00', endedAt: '2026-04-11T01:00:30', reason: '长文本'.repeat(20) },
    { ...record, startedAt: '2026-04-11T02:00:00', endedAt: '2026-04-11T02:00:30', reason: '最新事件' },
  ] } }))
  await page.goto('/status')
  await page.getByRole('button', { name: '查看历史事件' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.locator('h3')).toHaveText(['2026-04-11', '2026-04-10'])
  await expect(dialog.locator('.incident-row').first()).toContainText('最新事件')
  await expect(dialog.getByRole('button', { name: '查看当天' })).toHaveCount(2)
  await expect(dialog.locator('.incident-row').last()).toContainText('2026-04-10 23:59:50 至 2026-04-11 00:00:20')
  await expect.poll(() => dialog.locator('.incident-list').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await dialog.getByRole('button', { name: '查看当天' }).first().click()
  await expect(dialog).toBeHidden()
  await page.getByRole('button', { name: '查看当天事件' }).click()
  await expect(dialog.locator('.events-heading')).toContainText('2026-04-11')
  await expect(dialog.locator('.incident-row')).toHaveCount(3)
  await expect(dialog.locator('.incident-date')).toHaveCount(0)
})

test('无事件时显示空状态，30 分钟采样不推算为实际中断时长', async ({ page }) => {
  await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/public/status/minutes**', (route) => {
    const date = new URL(route.request().url()).searchParams.get('date')
    const data = Array.from({ length: 30 }, (_, i) => ({ startedAt: `${date}T09:${String(i).padStart(2, '0')}:00`, status: 'DOWN' }))
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.route('**/api/v1/public/status/minutes**', route => route.fulfill({ json: { code: 200, data: [] } }), { times: 1 })
  await page.goto('/status')
  await page.getByRole('button', { name: '查看历史事件' }).click()
  await expect(page.getByText('暂无异常事件记录')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toBeHidden()
  await page.locator('.day-cell').first().click()
  await expect(page.locator('.sample-ranges')).toContainText('共 30 分钟')
  await page.getByRole('button', { name: '查看当天事件' }).click()
  const row = page.locator('.incident-row')
  await expect(row).toContainText('采样时段 30 分钟')
  await expect(row).toContainText('实际中断时长未知')
  await expect(row).not.toContainText('持续 30 分钟')
})

test('自动刷新同步更新每日记录和已打开的事件，不把过期心跳显示成正常', async ({ page }) => {
  await page.clock.install({ time: new Date('2026-04-12T02:00:00Z') })
  let recovered = false
  await page.route('**/api/v1/public/status/summary**', route => route.fulfill({ json: { code: 200, data: {
    currentStatus: recovered ? 'UP' : 'NO_DATA',
    heartbeatExpired: !recovered,
    zoneId: 'Asia/Shanghai',
    frontendChecked: false,
    lastCheckedAt: '2026-04-12T01:50:00Z',
    rangeEndedAt: '2026-04-12T02:00:00Z',
  } } }))
  await page.route('**/api/v1/public/status/daily**', route => route.fulfill({ json: { code: 200, data: [
    { date: '2026-04-12', status: recovered ? 'DOWN' : 'UP', monitoredSeconds: 120, downtimeSeconds: recovered ? 60 : 0 },
  ] } }))
  await page.route('**/api/v1/public/status/minutes**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/public/status/incidents**', route => route.fulfill({ json: { code: 200, data: [
    { startedAt: '2026-04-12T01:59:00Z', endedAt: recovered ? '2026-04-12T02:00:00Z' : null, durationSeconds: 60, ongoing: !recovered, reason: '合成事件' },
  ] } }))
  await page.goto('/status')
  await expect(page.getByRole('heading', { name: '服务心跳已超时' })).toBeVisible()
  await page.getByRole('button', { name: '查看历史事件' }).click()
  await expect(page.locator('.incident-row')).toContainText('09:59:00 至今')
  recovered = true
  await page.clock.fastForward(61000)
  await expect(page.locator('.incident-row')).toContainText('09:59:00 至 10:00:00')
  await expect(page.locator('.day-cell')).toHaveAttribute('aria-label', /异常 50/)
  await expect(page.getByText('已监测的服务正常运行')).toBeVisible()
})
