import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

test.use({ timezoneId: 'Asia/Shanghai' })

const ok = (data: unknown) => ({ json: { code: 200, data } })
async function monitoringRepro(page: Page) {
  await page.clock.setFixedTime(new Date('2026-11-21T12:00:00+08:00'))
  let failed = false
  let failureCount = 0
  await page.route(/\/api\/v1\/system\/(health|runtime|memory|info|database\/overview|data-quality\/(?:summary|issues))(?:\?|$)/, (route) => {
    if (failed) {
      failureCount++
      return route.fulfill({ status: 503, json: { code: 503, message: '合成监控故障' } })
    }
    const pathname = new URL(route.request().url()).pathname
    if (pathname.endsWith('/health')) {
      return route.fulfill(ok({ status: 'UP', components: { database: { status: 'UP' } } }))
    }
    if (pathname.endsWith('/database/overview')) {
      return route.fulfill(ok({ database: { name: 'audit_db', max_connections: 100 }, connections: { total: 17 }, hikari: {}, transactions: {}, contention: {}, tables: [] }))
    }
    if (pathname.endsWith('/data-quality/summary')) {
      return route.fulfill(ok({ enabled: true, running: false, latestRun: null, checks: [] }))
    }
    return route.fulfill(ok(pathname.endsWith('/issues') ? [] : {}))
  })
  await page.goto('/monitoring')
  const subtitle = page.locator('.mrr-page-header__description').filter({ hasText: /上次(?:完整)?刷新/ })
  await expect(subtitle).toContainText('12:00:00', { timeout: 30_000 })
  await expect(page.getByText('17/100', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '暂停刷新', exact: true }).click()
  await expect(page.getByText('尚未执行数据质量检查', { exact: true })).toBeVisible()
  await expect(page.locator('#monitor-issues')).toContainText('完成首次检查后可查看异常样本')
  failed = true
  await page.clock.setFixedTime(new Date('2026-11-21T12:03:00+08:00'))
  await page.getByRole('button', { name: '立即刷新', exact: true }).click()
  await expect.poll(() => failureCount).toBe(6)
  await expect(page.getByRole('alert').filter({ hasText: '本次监控刷新未完整完成' })).toBeVisible()
  await expect(page.getByRole('alert').filter({ hasText: '本次监控刷新未完整完成' })).toContainText('健康状态上次取得数据 12:00:00')
  await expect(subtitle).toContainText('12:00:00')
  await expect(page.getByText('17/100', { exact: true })).toBeVisible()
  await expect(page.locator('.monitor-card .mrr-status-tag--success').filter({ hasText: /^UP$/ }).first()).toBeVisible()
  failed = false
  await page.getByRole('button', { name: '立即刷新', exact: true }).click()
  await expect(subtitle).toContainText('12:03:00')
  await expect(page.getByRole('alert').filter({ hasText: '本次监控刷新未完整完成' })).toHaveCount(0)
}

test('监控接口失败时保留上次完整刷新时间并标记旧值，恢复后清除提示', async ({ page }) => {
  test.setTimeout(60_000)
  await monitoringRepro(page)
})

test('部分区域持续失败时可分辨各分区最后一次取得数据的时间，从未完整刷新不再恒显 --', async ({ page }) => {
  test.setTimeout(60_000)
  await page.clock.setFixedTime(new Date('2026-11-21T12:00:00+08:00'))
  let qualityFailure = true
  await page.route(/\/api\/v1\/system\/(health|runtime|memory|info|database\/overview|data-quality\/(?:summary|issues))(?:\?|$)/, (route) => {
    const pathname = new URL(route.request().url()).pathname
    if (!qualityFailure && pathname.endsWith('/summary')) { return route.fulfill(ok({ enabled: true, running: false, latestRun: { id: 41, status: 'SUCCESS' }, checks: [] })) }
    if (qualityFailure && (pathname.endsWith('/data-quality/summary') || pathname.endsWith('/data-quality/issues'))) {
      return route.fulfill({ status: 503, json: { code: 503, message: '合成监控故障' } })
    }
    if (pathname.endsWith('/health')) {
      return route.fulfill(ok({ status: 'UP', components: { database: { status: 'UP' } } }))
    }
    if (pathname.endsWith('/database/overview')) {
      return route.fulfill(ok({ database: { name: 'audit_db', max_connections: 100 }, connections: { total: 17 }, hikari: {}, transactions: {}, contention: {}, tables: [] }))
    }
    return route.fulfill(ok(pathname.endsWith('/issues') ? [] : {}))
  })
  await page.goto('/monitoring')
  const description = page.locator('.mrr-page-header__description')
  const alert = page.getByRole('alert').filter({ hasText: '本次监控刷新未完整完成' })

  // 从未完整刷新过：页头不再是「--」
  await expect(description).toContainText('尚未完成过一次完整刷新', { timeout: 30_000 })
  await expect(alert).toBeVisible()
  // 分区级「本次会话尚未取得过数据」可读
  await expect(alert).toContainText('数据质量摘要本次会话尚未取得过数据')

  await page.getByRole('button', { name: '暂停刷新', exact: true }).click()
  qualityFailure = false
  await page.clock.setFixedTime(new Date('2026-11-21T12:03:00+08:00'))
  await page.getByRole('button', { name: '立即刷新', exact: true }).click()
  // 恢复后既有语义完整保留
  await expect(description).toContainText('上次完整刷新 12:03:00')
  await expect(alert).toHaveCount(0)
})

test('严重数据异常指标按 Enter 聚焦首条严重样本，不改变监控路由或样本顺序', async ({ page }) => {
  await page.goto('/monitoring')
  const url = page.url()
  const link = page.getByRole('link', { name: '查看严重数据异常明细' })
  const target = page.locator('#monitor-issues')
  const tags = target.locator('tbody .mrr-status-tag')
  await expect(tags).toHaveText(['WARNING', 'CRITICAL'])
  await expect(link).toBeVisible()
  await link.focus()
  await page.keyboard.press('Enter')
  await expect(tags.nth(1)).toBeFocused({ timeout: 3000 })
  await expect(tags.nth(1)).toBeInViewport()
  await expect(target.getByRole('heading', { name: '异常样本' })).toBeInViewport()
  expect(page.url()).toBe(url)
})

async function qualitySamples(page: Page) {
  const state = { run: 31, total: 3 as number | undefined, status: 200, reads: [] as string[] }
  const summary = () => ok({
    enabled: true,
    running: false,
    latestRun: { id: state.run, status: 'SUCCESS', critical_count: state.total },
    checks: [],
  })
  await page.route('**/api/v1/system/data-quality/summary', route => route.fulfill(summary()))
  await page.route('**/api/v1/system/data-quality/run', route => route.fulfill(summary()))
  await page.route('**/api/v1/system/data-quality/issues?*', (route) => {
    const params = new URL(route.request().url()).searchParams
    state.reads.push(`${params.get('runId')}:${params.get('limit')}`)
    if (state.status !== 200) {
      return route.fulfill({ status: state.status, json: { code: state.status, message: '合成明细读取失败' } })
    }
    return route.fulfill(ok(Array.from({ length: 100 }, (_, index) => ({
      id: state.run * 1000 + index,
      severity: (state.run === 31 || state.run === 35) && (index === 82 || index === 87) ? 'CRITICAL' : 'WARNING',
      check_name: `合成检查 ${state.run}-${index}`,
      check_code: `SYN_${index}`,
    }))))
  })
  await page.goto('/monitoring')
  const panel = page.locator('#monitor-issues')
  const link = page.getByRole('link', { name: '查看严重数据异常明细' })
  const refresh = page.getByRole('button', { name: '立即刷新', exact: true })
  await expect(panel.locator('tbody tr')).toHaveCount(100)
  await page.getByRole('button', { name: '暂停刷新' }).click()
  return { state, panel, link, refresh }
}

test('严重数据异常点击定位深处首个严重行，刷新后区分样本未覆盖、零和未知', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.setViewportSize({ width: 390, height: 844 })
  const { state, panel, link, refresh } = await qualitySamples(page)
  const rows = panel.locator('tbody tr')
  const critical = rows.nth(82).locator('.mrr-status-tag')
  await expect(critical).not.toBeInViewport()
  await link.click()
  await expect(critical).toBeFocused({ timeout: 3000 })
  await expect(critical).toBeInViewport({ ratio: 0.95 })
  await expect(critical).toHaveText('CRITICAL')
  await expect(rows.first()).toContainText('WARNING')
  await expect(rows.nth(87)).toContainText('CRITICAL')
  await expect(rows).toHaveCount(100)
  expect(state.reads).toEqual(['31:100'])
  for (const [run, total, message] of [
    [32, 3, '当前样本未包含严重异常'],
    [33, 0, '本次检查严重异常为 0'],
    [34, undefined, '严重异常总数未知'],
  ] as const) {
    state.run = run
    state.total = total
    await refresh.click()
    await expect(rows.first()).toContainText(`合成检查 ${run}-0`)
    await expect(panel).toContainText('最多显示最近 100 条')
    await expect(panel).toContainText(message)
    await expect(link).toHaveAttribute('href', '#monitor-issues')
    await link.press('Enter')
    await expect(panel).toBeFocused()
    await expect(panel.getByRole('heading', { name: '异常样本' })).toBeInViewport()
    await expect(rows).toHaveCount(100)
  }
  expect(state.reads).toEqual(['31:100', '32:100', '33:100', '34:100'])
  await expect(page).toHaveURL(/\/monitoring$/)
})

test('严重数据异常不指向刷新失败或上次检查的旧样本，恢复后重新定位，拒绝时清除', async ({ page }) => {
  const { state, panel, link, refresh } = await qualitySamples(page)
  const critical = panel.locator('tbody tr').nth(82).locator('.mrr-status-tag')
  await link.click()
  await expect(critical).toBeFocused({ timeout: 3000 })
  state.run = 32
  state.status = 503
  await page.getByRole('button', { name: '立即检查', exact: true }).click()
  await expect.poll(() => state.reads.length).toBe(2)
  await expect(page.getByRole('button', { name: '立即检查', exact: true })).toBeEnabled()
  await expect(panel).toContainText('上次读取的样本')
  await expect(link).toHaveAttribute('href', '#monitor-issues')
  const alert = page.getByRole('alert').filter({ hasText: '本次监控刷新未完整完成' })
  await page.route(/\/api\/v1\/system\/(?:health|data-quality\/summary)$/, route => route.fulfill({ status: 503, json: { code: 503, message: '合成分区故障' } }))
  await refresh.click()
  await expect(alert).toContainText('健康状态、数据质量摘要、数据质量明细')
  await expect(panel).toContainText('合成检查 31-82')
  await link.click()
  await expect(panel).toBeFocused()
  // 已暂停轮询，立即检查只能解除实际恢复的分区，不能清除无关的健康故障。
  const check = page.getByRole('button', { name: '立即检查', exact: true })
  await check.click()
  await expect.poll(() => state.reads).toEqual(['31:100', '32:100', '32:100'])
  await expect(check).toBeEnabled()
  await expect(alert).toContainText('健康状态、数据质量明细', { timeout: 3000 })
  await expect(panel).toContainText('上次读取的样本')
  state.run = 35
  state.status = 200
  await check.click()
  await expect(panel).toContainText('合成检查 35-82')
  await expect(alert).toContainText('健康状态未取得新数据')
  await expect(alert).not.toContainText('数据质量')
  await expect(panel).not.toContainText('上次读取的样本')
  await link.click()
  await expect(critical).toBeFocused()
  state.status = 403
  await page.unroute(/\/api\/v1\/system\/(?:health|data-quality\/summary)$/)
  await refresh.click()
  await expect(panel).toContainText('尚未取得异常样本')
  await expect(panel).not.toContainText('合成检查')
  await link.click()
  await expect(panel).toBeFocused()
  expect(state.reads).toEqual(['31:100', '32:100', '32:100', '35:100', '35:100'])
})

test('严重数据异常仅有系统读取权限时跳到权限提示，不请求病案样本', async ({ page }) => {
  let reads = 0
  await page.route('**/api/v1/auth/me', route => route.fulfill(ok({ id: 95, roleCode: 'READER', username: 'synthetic', status: 'active', permissions: ['system:read'] })))
  await page.route('**/api/v1/system/data-quality/issues?*', (route) => {
    reads++
    return route.fulfill(ok([]))
  })
  await page.goto('/monitoring')
  const panel = page.locator('#monitor-issues')
  await expect(page.locator('.mrr-page-header__description')).toContainText('上次完整刷新')
  await expect(panel).toContainText('查看异常样本需要病案读取权限')
  await expect(page.getByRole('button', { name: '立即检查', exact: true })).toHaveCount(0)
  await page.getByRole('link', { name: '查看严重数据异常明细' }).press('Enter')
  await expect(panel).toBeFocused()
  await expect(panel.locator('tbody tr')).toHaveCount(0)
  expect(reads).toBe(0)
})

test('数据质量检查运行中不沿用上次成功颜色', async ({ page }) => {
  let running = true
  await page.route('**/api/v1/system/data-quality/summary', route => route.fulfill(ok({
    enabled: true,
    running,
    latestRun: { status: 'SUCCESS', check_count: 1 },
    checks: [],
  })))
  await page.goto('/monitoring')
  const tag = page.locator('.quality-actions .mrr-status-tag')
  await expect(tag).toHaveText('RUNNING')
  await expect(tag).toHaveClass(/mrr-status-tag--info/)
  await expect(page.getByRole('button', { name: '暂停刷新', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '暂停刷新', exact: true }).click()
  running = false
  await page.getByRole('button', { name: '立即刷新', exact: true }).click()
  await expect(tag).toHaveText('SUCCESS')
  await expect(tag).toHaveClass(/mrr-status-tag--success/)
})

test('监控区分未采集与零负载，样本和容量明细各占一行', async ({ page }) => {
  await page.route('**/api/v1/system/database/overview*', route => route.fulfill(ok({
    database: { max_connections: 100, version: 'PostgreSQL'.repeat(25) },
    connections: {},
    hikari: { active: 0, maximum_pool_size: 20 },
    transactions: {},
    contention: { lock_waiters: 0 },
    tables: [],
  })))
  await page.goto('/monitoring')
  const dashboard = page.locator('.monitoring-page')
  const gauges = dashboard.locator('.progress-grid')
  await expect(gauges.locator('.progress-label strong')).toHaveText(['-', '0%'])
  await expect(gauges.getByRole('progressbar')).toHaveCount(1)
  await expect(dashboard.locator('.monitor-readings').first().locator('dd')).toHaveText(['0', '—', '—'])
  await expect(dashboard.locator('.mrr-page-shell')).toHaveCount(0)
  for (const width of [1680, 1280, 390, 320]) {
    await page.emulateMedia({ reducedMotion: 'reduce', colorScheme: width === 390 ? 'dark' : 'light' })
    await page.evaluate(dark => document.documentElement.classList.toggle('dark', dark), width === 390)
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => dashboard.evaluate((node) => {
      const samples = node.querySelector('#monitor-issues')!
      return samples.clientWidth >= node.clientWidth - 4 && node.scrollWidth <= node.clientWidth + 1
    })).toBe(true)
  }
})

test('手动检查未成功或批次缺失时不会提示成功或读取无范围样本', async ({ page }) => {
  const { state } = await qualitySamples(page)
  const check = page.getByRole('button', { name: '立即检查', exact: true })
  for (const [status, message] of [['FAILED', '数据质量检查未成功完成'], ['SUCCESS', '缺少检查批次']] as const) {
    await page.route('**/api/v1/system/data-quality/run', route => route.fulfill(ok({ enabled: true, running: false, latestRun: { status }, checks: [] })))
    await check.click()
    await expect(page.getByText(message, { exact: true })).toBeVisible()
    await expect(page.getByText('数据质量检查已完成')).toHaveCount(0)
    await expect(page.locator('#monitor-issues')).toContainText('上次读取的样本')
    expect(state.reads).toEqual(['31:100'])
  }
})

test('系统读取被拒时立即清空快照，迟到的成功响应不能恢复旧数据，重新授权后可刷新', async ({ page }) => {
  let denied = false
  const release = Promise.withResolvers<void>()
  await page.route('**/api/v1/system/health', route => denied
    ? route.fulfill({ status: 403, json: { code: 403, message: '合成拒绝' } })
    : route.fulfill(ok({ status: 'UP', components: { database: { status: 'UP' } } })))
  await page.route('**/api/v1/system/database/overview*', async (route) => {
    const pending = denied
    if (pending) { await release.promise }
    await route.fulfill(ok({ database: { max_connections: 100 }, connections: { total: pending ? 39 : 17 }, hikari: {}, transactions: {}, contention: {}, tables: [] }))
  })
  await page.goto('/monitoring#response-analysis')
  const refresh = page.getByRole('button', { name: '立即刷新', exact: true })
  const count = page.getByText('17/100', { exact: true })
  const analysis = page.locator('#response-analysis .response-summary')
  await expect(count).toBeVisible()
  await expect(analysis).toBeVisible()
  await page.getByRole('button', { name: '暂停刷新', exact: true }).click()
  denied = true
  try {
    await refresh.click()
    await expect(count).toHaveCount(0, { timeout: 5000 })
    await expect(analysis).toHaveCount(0)
  }
  finally { release.resolve() }
  await expect(refresh).toBeEnabled()
  await expect(page.getByText('39/100', { exact: true })).toHaveCount(0)
  await expect(page.getByText('监控读取权限已失效', { exact: true })).toBeVisible()
  denied = false
  await refresh.click()
  await expect(count).toBeVisible()
  await expect(analysis).toBeVisible()
})
