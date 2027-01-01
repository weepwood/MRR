import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { settleGeometry } from './helpers/settled-geometry'

const overviewUrl = '**/api/v1/operations/overview'
const snapshotTime = '2026-11-02T01:00:00Z'

function snapshot(mode: 'READ_WRITE' | 'READ_ONLY_MAINTENANCE' | 'READ_ONLY_DEGRADED') {
  const degraded = mode === 'READ_ONLY_DEGRADED'
  return {
    generatedAt: snapshotTime,
    readiness: {
      mode,
      readOnly: mode !== 'READ_WRITE',
      automaticReadOnly: degraded,
      maintenanceReadOnly: mode !== 'READ_WRITE',
      checkedAt: snapshotTime,
      checks: [
        { code: 'backup', name: '最近备份', passed: !degraded, severity: 'WARNING', message: '未通过就绪检查' },
        { code: 'database', name: '数据库连接', passed: !degraded, severity: 'CRITICAL', message: '未通过就绪检查' },
      ],
    },
    runtime: { applicationVersion: 'test-version', startedAt: snapshotTime, uptimeMs: 60000, heapUsedBytes: 128, heapMaxBytes: 512 },
    taskSummary: { available: !degraded, active: 0, counts: { PENDING: 0, PROCESSING: 0, SUCCESS: 0, FAILED: 0 } },
    recentServerErrors: 0,
    recentServerErrorsAvailable: !degraded,
  }
}

test('shows the first load failure and distinguishes current, maintenance and stale data', async ({ page }) => {
  let requests = 0
  await page.route(overviewUrl, async (route) => {
    requests++
    if (requests === 1 || requests === 4) {
      await route.fulfill({ status: 503, json: { code: 503, message: '测试服务不可用' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: snapshot(requests === 2 ? 'READ_WRITE' : 'READ_ONLY_MAINTENANCE') } })
  })
  await page.goto('/operations-center')
  const dashboard = page.locator('.overview-dashboard')
  const refresh = page.getByRole('button', { name: '刷新看板' })
  await expect(dashboard.getByText('无法获取状态')).toBeVisible()
  await expect(dashboard.getByText('总览快照')).toHaveCount(0)
  await refresh.click()
  await expect(dashboard.getByText('当前允许业务写入。')).toBeVisible()
  const taskInfo = dashboard.getByRole('button', { name: '查看活跃导出任务说明' })
  await expect(taskInfo).toBeVisible()
  await taskInfo.hover()
  await expect(page.getByText('等待 0 · 处理中 0', { exact: true })).toBeVisible()
  await page.keyboard.press('Escape')
  await refresh.click()
  await expect(dashboard.getByText('主动维护已开启，业务写入暂停。')).toBeVisible()
  await refresh.click()
  await expect(dashboard.getByText('刷新失败，当前为上次成功数据')).toBeVisible()
  await expect(dashboard.getByText('上次记录：主动维护只读')).toBeVisible()
  await expect(dashboard.getByText('主动维护已开启，业务写入暂停。')).toHaveCount(0)
  await expect(dashboard.getByText('总览快照', { exact: false })).toBeVisible()
  expect(requests).toBe(4)
})

test('prioritizes serious issues, shows both read-only reasons and fits narrow screens', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data: snapshot('READ_ONLY_DEGRADED') } }))
  await page.goto('/operations-center')
  const dashboard = page.locator('.overview-dashboard')
  await expect(dashboard.getByText('自动只读降级：数据库连接检查未通过。')).toBeVisible()
  await expect(dashboard.getByText('主动维护已开启，业务写入暂停。')).toBeVisible()
  await expect(dashboard.getByText('不可用', { exact: true })).toHaveCount(2)
  const issues = dashboard.locator('.issue-list .issue-row')
  await expect(issues.first()).toContainText('数据库连接')
  await expect(issues.nth(1)).toContainText('最近备份')
  await expect.poll(() => dashboard.evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
  await issues.first().getByRole('button', { name: '查看体检' }).click()
  await expect(page).toHaveURL(/tab=diagnostics/)
  await expect(page.getByRole('button', { name: '开始全面体检' })).toBeVisible()
})

test('待处理检查常显分级，键盘直达优先问题且不启动诊断', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  let requests = 0
  const diagnostics: string[] = []
  page.on('request', (request) => {
    if (/\/operations\/(?:diagnostics|readiness)/.test(request.url())) {
      diagnostics.push(request.method())
    }
  })
  await page.route(overviewUrl, (route) => {
    requests++
    return route.fulfill({ json: { code: 200, data: snapshot('READ_ONLY_DEGRADED') } })
  })
  await page.goto('/operations-center?tab=overview&source=mock#summary')
  const first = page.locator('.issue-row').first()
  await expect(first).toContainText('数据库连接')
  const tools = page.getByRole('heading', { name: '故障排查入口' })
  expect((await first.boundingBox())!.y).toBeLessThan((await tools.boundingBox())!.y)
  await expect(first).toBeInViewport({ ratio: 1 })
  const metric = page.locator('.overview-metrics .mrr-metric-card').filter({ hasText: '待处理检查' })
  await expect(metric.getByText('严重 1 · 警告 1', { exact: true })).toBeVisible()
  await expect(metric.locator('.mrr-metric-card__value--danger')).toHaveText('2')
  const link = metric.getByRole('link', { name: '查看待处理检查明细' })
  await link.press('Enter')
  const issueRegion = page.getByRole('region', { name: '待处理问题' })
  await expect(issueRegion).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(issueRegion.getByRole('button', { name: '查看待处理问题说明' })).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(first.getByRole('button', { name: '查看体检' })).toBeFocused()
  await expect(page).toHaveURL(/\/operations-center\?tab=overview&source=mock#summary$/)
  expect(requests).toBe(1)
  expect(diagnostics).toEqual([])
})

test('待处理检查区分未检查、正常与仅警告，窄屏可点击定位', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { colorScheme: 'dark', enableMotion: false },
    layout: { enableMobileAdaptation: true },
  })))
  await page.setViewportSize({ width: 390, height: 844 })
  const data = snapshot('READ_WRITE')
  const checks = data.readiness.checks
  data.readiness.checks = []
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/operations-center')
  const metric = page.locator('.overview-metrics .mrr-metric-card').filter({ hasText: '待处理检查' })
  const refresh = page.getByRole('button', { name: '刷新看板' })
  await expect(metric.locator('.mrr-metric-card__value')).toHaveText('待检查')
  await expect(metric.getByRole('link')).toHaveCount(0)
  data.readiness.checks = checks
  await refresh.click()
  await expect(metric.locator('.mrr-metric-card__value')).toHaveText('0')
  await expect(metric.getByRole('link')).toHaveCount(0)
  checks[0].passed = false
  await refresh.click()
  await expect(metric.locator('.mrr-metric-card__value')).toHaveText('1')
  await expect(metric.getByText('警告 1', { exact: true })).toBeVisible()
  await expect(metric.locator('.mrr-metric-card__value--warning')).toBeVisible()
  await metric.getByRole('link').click()
  await expect(page.getByRole('region', { name: '待处理问题' })).toBeFocused()
  await expect(page.locator('.issue-row')).toContainText('最近备份')
  await expect(page.locator('html')).toHaveClass(/\bdark\b/)
  await expect.poll(() => page.locator('.overview-dashboard').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
})

test('待处理检查刷新失败标明上次检查时间，恢复后移除旧标记与链接', async ({ page }) => {
  let requests = 0
  const data = snapshot('READ_ONLY_DEGRADED')
  data.readiness.checkedAt = '2026-11-02T00:58:43Z'
  await page.route(overviewUrl, (route) => {
    requests++
    if (requests === 2) {
      return route.fulfill({ status: 503, json: { code: 503, message: '合成检查失败' } })
    }
    return route.fulfill({ json: { code: 200, data: requests === 1 ? data : snapshot('READ_WRITE') } })
  })
  await page.goto('/operations-center')
  await expect(page.locator('.issue-row')).toHaveCount(2)
  const refresh = page.getByRole('button', { name: '刷新看板' })
  await refresh.click()
  await expect(page.getByText('刷新失败，当前为上次成功数据')).toBeVisible()
  const metric = page.locator('.overview-metrics .mrr-metric-card').filter({ hasText: '待处理检查' })
  await expect(metric.getByText('上次待处理检查', { exact: true })).toBeVisible()
  await expect(metric.locator('.mrr-metric-card__value--danger')).toHaveCount(0)
  await metric.getByRole('link', { name: '查看上次待处理检查明细' }).click()
  const previous = page.getByRole('region', { name: '上次待处理问题' })
  await expect(previous).toBeFocused()
  const time = await page.evaluate(value => new Date(value).toLocaleString('zh-CN', { hour12: false }), data.readiness.checkedAt)
  expect(await previous.getByRole('button', { name: '查看上次待处理问题说明' }).getAttribute('aria-description')).toContain(time)
  await refresh.click()
  await expect(metric.getByText('待处理检查', { exact: true })).toBeVisible()
  await expect(metric.locator('.mrr-metric-card__value')).toHaveText('0')
  await expect(metric.getByRole('link')).toHaveCount(0)
  await expect(previous).toHaveCount(0)
  expect(requests).toBe(3)
})

test('维护模式确认保留非空校验，按 Esc 退出确认不发送写请求', async ({ page }) => {
  let enabled = false
  let enables = 0
  let disables = 0
  await page.route(overviewUrl, route => route.fulfill({
    json: { code: 200, data: snapshot(enabled ? 'READ_ONLY_MAINTENANCE' : 'READ_WRITE') },
  }))
  await page.route('**/api/v1/operations/readiness', route => route.fulfill({
    json: { code: 200, data: snapshot(enabled ? 'READ_ONLY_MAINTENANCE' : 'READ_WRITE').readiness },
  }))
  await page.route('**/api/v1/operations/maintenance', route => route.fulfill({ json: { code: 200, data: { enabled } } }))
  await page.route('**/api/v1/operations/maintenance/enable', async (route) => {
    enables++
    expect(route.request().postDataJSON()).toEqual({ reason: '演练维护' })
    enabled = true
    await route.fulfill({ json: { code: 200, data: { enabled, reason: '演练维护', databaseCheck: 'CANCELLING' } } })
  })
  await page.route('**/api/v1/operations/maintenance/disable', async (route) => {
    disables++
    enabled = false
    await route.fulfill({ json: { code: 200, data: { enabled } } })
  })

  await page.goto('/operations-center?tab=maintenance')
  await expect(page.getByText('主动维护模式未启用')).toBeVisible()
  await expect(page.getByText('自动降级未触发', { exact: true })).toBeVisible()
  await expect(page.getByText('有效模式', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '进入维护模式', exact: true }).click()
  const enableDialog = page.getByRole('dialog', { name: '进入主动维护模式' })
  const reason = enableDialog.getByRole('textbox', { name: '请输入本次维护原因' })
  await expect(enableDialog).toHaveClass(/\bel-overlay-dialog\b/)
  await expect(reason).toBeFocused()
  await reason.press('Enter')
  await expect(enableDialog.getByText('维护原因不能为空')).toBeVisible()
  expect(enables).toBe(0)
  await reason.fill(' 演练维护 ')
  await reason.press('Enter')
  await expect(page.getByText('主动维护模式已启用')).toBeVisible()
  await expect(page.getByText('一键检查正在取消，查询尚未退出，请勿停机。')).toBeVisible()
  expect(enables).toBe(1)

  const exit = page.getByRole('button', { name: '退出主动维护', exact: true })
  const disableDialog = page.getByRole('dialog', { name: '退出主动维护模式' })
  await exit.click()
  await expect(disableDialog).toHaveClass(/\bel-overlay-dialog\b/)
  await page.keyboard.press('Escape')
  await expect(disableDialog).toBeHidden()
  await expect(exit).toBeFocused()
  expect(disables).toBe(0)

  await exit.click()
  await disableDialog.getByRole('button', { name: '确认退出' }).click()
  await expect(page.getByText('主动维护模式未启用')).toBeVisible()
  await expect(page.getByText('一键检查状态未知，尚未确认排空，请勿停机。')).toBeVisible()
  expect(disables).toBe(1)
})

test('维护状态读取失败时禁止变更，重新检查后恢复', async ({ page }) => {
  let reads = 0
  let writes = 0
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data: snapshot('READ_WRITE') } }))
  await page.route('**/api/v1/operations/readiness**', route => route.fulfill({ json: { code: 200, data: snapshot('READ_WRITE').readiness } }))
  await page.route('**/api/v1/operations/maintenance', async (route) => {
    reads++
    if (reads === 1) {
      await route.fulfill({ status: 503, json: { code: 503, message: '合成测试：维护状态读取失败' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: { enabled: false } } })
  })
  await page.route('**/api/v1/operations/maintenance/enable', async (route) => {
    writes++
    await route.fulfill({ json: { code: 200, data: { enabled: true } } })
  })
  await page.goto('/operations-center?tab=maintenance')
  await expect(page.getByText('维护状态读取失败，请重新检查')).toBeVisible()
  await expect(page.getByText('主动维护模式未启用', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '进入维护模式', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '重新检查', exact: true }).click()
  await expect(page.getByText('主动维护模式未启用', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '进入维护模式', exact: true })).toBeEnabled()
  expect(writes).toBe(0)
})

test('shows configured delivery mode and read-only partition status, labels stale on failure', async ({ page }) => {
  await page.route(overviewUrl, route => route.fulfill({
    json: { code: 200, data: { ...snapshot('READ_WRITE'), imageDeliveryMode: 'gateway' } },
  }))
  let calls = 0
  await page.route('**/api/v1/operations/access-log-partition/status', async (route) => {
    expect(route.request().method()).toBe('GET')
    calls++
    if (calls === 3) {
      await route.fulfill({ status: 403, json: { code: 403 } })
      return
    }
    if (calls > 1) {
      await route.fulfill({ status: 503, json: { code: 503, message: '模拟状态失败' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: {
      phase: 'COPYING',
      partitionCount: 4,
      retentionDays: 90,
      retentionEnabled: false,
      totalBytes: 3221225472,
      ordinaryBytes: 2147483648,
      partitionBytes: 1073741824,
      indexBytes: 536870912,
      rowsCopied: 1200,
      copyCursorId: 1200,
      copyTargetId: 1240,
      sourceMaxId: 1242,
      copyLag: 42,
      copyEnabled: false,
      defaultPartitionHasRows: true,
      legacyTablePresent: false,
      updatedAt: snapshotTime,
    } } })
  })
  await page.goto('/operations-center')
  const card = page.locator('.delivery-status-card')
  await expect(card.getByText('受控网关', { exact: true })).toBeVisible()
  await expect(card.getByText('复制中', { exact: true })).toBeVisible()
  await expect(card.getByText('1,200', { exact: true })).toBeVisible()
  await expect(card.getByText('90 天', { exact: true })).toBeVisible()
  await expect(card.getByText(/手动清理.*工单请求号/)).toBeVisible()
  await expect(card.getByText('42', { exact: true })).toBeVisible()
  await expect(card.getByText(/导出仅覆盖当次过期快照/)).toBeVisible()
  await expect(card.getByText('状态获取时间', { exact: true })).toBeVisible()
  await expect(card.getByText('迁移状态更新时间', { exact: true })).toBeVisible()
  for (const value of ['3 GiB', '2 GiB', '1 GiB', '512 MiB']) {
    await expect(card.getByText(value, { exact: true })).toBeVisible()
  }
  await expect(card.getByText('有数据', { exact: true })).toBeVisible()
  await card.getByRole('button', { name: '刷新分区状态' }).click()
  await expect(card.getByText('刷新失败，以下为上次分区状态')).toBeVisible()
  await expect(card.getByText('1,200', { exact: true })).toBeVisible()
  await expect(card.getByText('3 GiB', { exact: true })).toBeVisible()
  await card.getByRole('button', { name: '刷新分区状态' }).click()
  await expect(card.getByText('未取得分区状态')).toBeVisible()
  await expect(card.locator('.partition-facts')).toHaveCount(0)
  await expect(card.getByRole('button', { name: /切换|回退|启动复制|放弃/ })).toHaveCount(0)
})

test('索引容量展示区分估算、真实容量与服务器剩余空间', async ({ page }) => {
  const data = snapshot('READ_WRITE')
  data.readiness.checks.push({ code: 'scan-code-key-indexes', name: '病案影像查询索引', passed: true, severity: 'WARNING', message: '符合就绪条件', ...{ details: { state: 'READY', estimatedRows: 30000000, totalBytes: 20015456256 } } })
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/operations-center')
  const dashboard = page.locator('.overview-dashboard')
  await expect(dashboard.getByText('编号索引与容量', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('30,000,000', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('未取得', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('容量参考按三千万合成实测换算', { exact: false })).toBeVisible()
})

test('NAS 节点熔断和实际许可状态可见但不显示源地址', async ({ page }) => {
  const data = { ...snapshot('READ_WRITE'), nasRuntime: { inUse: 1, limit: 2, nodes: [{ ordinal: 1, state: 'OPEN', inUse: 1, limit: 1 }, { ordinal: 2, state: 'HALF_OPEN_ACTIVE', inUse: 0, limit: 1 }] } }
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/operations-center')
  const dashboard = page.locator('.overview-dashboard')
  await expect(dashboard.getByText('NAS 节点运行状态', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('全局许可 1 / 2')).toBeVisible()
  await expect(dashboard.getByText('熔断冷却', { exact: true })).toBeVisible()
  await expect(dashboard.getByText('探针进行中')).toBeVisible()
})

test('网络影像来源异常优先并区分应用许可和SDK采样', async ({ page }) => {
  const data = { ...snapshot('READ_WRITE'), networkRuntime: {
    HTTP: { inUse: 0, limit: 8, waiting: 0, nodes: [{ ordinal: 1, state: 'CLOSED' }] },
    NGINX: { inUse: 1, limit: 8, waiting: 2, nodes: [{ ordinal: 1, state: 'OPEN' }] },
    OSS: { inUse: 0, limit: 8, waiting: 0, nodes: [], poolSample: {} },
  } }
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/operations-center')
  const rows = page.locator('.network-runtime-row')
  await expect(rows.first()).toContainText('NGINX')
  await expect(rows.first()).toContainText('熔断冷却')
  await expect(rows.first()).toContainText('等待约 2')
  await expect(page.getByText('SDK 池尚无有效采样')).toBeVisible()
  await expect(page.getByText('以上许可并非 TCP 连接数', { exact: false })).toBeVisible()
  data.networkRuntime.NGINX.nodes[0].state = 'CLOSED'
  await page.getByRole('button', { name: '刷新看板' }).click()
  await expect(page.getByText('较上次成功快照，熔断或半开数量变化：NGINX')).toBeVisible()
})

test('存储异常事件展示有界累计及恢复建议', async ({ page }) => {
  const data = { ...snapshot('READ_WRITE'), nasRuntime: { inUse: 1, limit: 2, waiting: 1, nodes: [{ ordinal: 1, state: 'OPEN', inUse: 1, limit: 1, history: { opened: 20, recovered: 19, probes: 19, events: [{ sequence: 59, type: 'OPENED', at: '2026-11-02T00:59:00Z' }] } }] } }
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/operations-center')
  const dashboard = page.locator('.overview-dashboard')
  await expect(dashboard.getByText('存储异常事件', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '查看存储事件概览' }).click()
  const dialog = page.getByRole('dialog', { name: '存储事件概览' })
  await expect(dialog.locator('.mrr-metric-card__value')).toHaveText(['20', '19', '19', '1'])
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(dashboard.getByText('最近 30 分钟已保留事件', { exact: false })).toBeVisible()
  await expect(dashboard.locator('.storage-trend-row').last()).toContainText('熔断 1')
  await expect(dashboard.getByText('NAS 节点 1 · 进入熔断')).toBeVisible()
  await expect(dashboard.getByText('不要强制释放未关闭资源', { exact: false })).toBeVisible()
  await expect(dashboard.getByRole('button', { name: '查看存储异常事件说明' })).toHaveAttribute('aria-description', /重启清空/)
})

test('单张正文校验使用明确ID并区分无基线与完整校验', async ({ page }) => {
  let requests = 0
  await page.route('**/api/v1/operations/image-content/verify', async (route) => {
    requests++
    expect(route.request().method()).toBe('POST')
    expect(route.request().postDataJSON()).toEqual({ imageId: 1 })
    await route.fulfill({ json: { code: 200, data: { imageId: 1, status: 'READABLE_NO_BASELINE', bytesRead: 1024, checkedAt: snapshotTime, scope: 'SINGLE_IMAGE_BOUNDED' } } })
  })
  await page.goto('/operations-center?tab=image')
  const button = page.getByRole('button', { name: '校验单张正文' })
  await expect(button).toBeDisabled()
  const id = page.getByRole('spinbutton')
  await id.fill('1')
  await button.click()
  await expect(page.getByText('可读，缺少有效校验基线')).toBeVisible()
  await expect(page.getByRole('button', { name: '查看单张正文校验说明' })).toHaveAttribute('aria-description', /不代表整案完整性/)
  await id.fill('2')
  await expect(page.getByText('可读，缺少有效校验基线')).toHaveCount(0)
  expect(requests).toBe(1)
})

test('持久运行历史展示相邻采样变化、缺口及七天范围', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    layout: { enableMobileAdaptation: true },
  })))
  await page.goto('/operations-center')
  await expect(page.getByRole('heading', { name: '运行历史与容量趋势' })).toBeVisible()
  await expect(page.getByRole('img', { name: 'JVM 堆内存历史' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '相邻采样状态变化' })).toBeVisible()
  await expect(page.getByText('正常读写 → 自动降级', { exact: false }).first()).toBeVisible()
  const response = page.waitForResponse(r => r.url().includes('/operations/history') && r.url().includes('hours=168'))
  const choice = page.getByRole('radiogroup', { name: '历史时间范围', exact: true })
  await expect(choice).toHaveClass(/el-segmented/)
  const initial = choice.getByRole('radio', { name: '24 小时', exact: true })
  await initial.focus()
  await expect(initial).toBeChecked()
  await page.keyboard.press('ArrowRight')
  await expect(choice.getByRole('radio', { name: '7 天', exact: true })).toBeChecked()
  await expect.poll(() => choice.evaluate((el) => {
    const selected = el.querySelector('.el-segmented__item-selected')!.getBoundingClientRect()
    const item = el.querySelector('.el-segmented__item.is-selected')!.getBoundingClientRect()
    return Math.max(Math.abs(selected.x - item.x), Math.abs(selected.width - item.width))
  })).toBeLessThanOrEqual(1)
  const result = (await (await response).json()).data
  expect(result.hours).toBe(168)
  expect(result.samples.length).toBeLessThan(2017)
  await expect(page.getByRole('img', { name: '扫描表容量历史' })).toBeVisible()
  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(() => page.locator('.overview-dashboard').evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('operations-history.png'), fullPage: true })
})

test('孤立历史采样保留实际值，容量缺测给出明确说明，刷新不丢焦点', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  let reads = 0
  await page.route('**/api/v1/operations/history?*', (route) => {
    reads++
    expect(route.request().method()).toBe('GET')
    return route.fulfill({ json: { code: 200, data: {
      enabled: true,
      hours: 24,
      bucketSeconds: 300,
      from: '2026-11-01T00:00:00Z',
      to: '2026-11-02T00:00:00Z',
      samples: [{
        sampledAt: '2026-11-01T12:10:00Z',
        readinessCheckedAt: '2026-11-01T12:09:55Z',
        mode: 'READ_WRITE',
        criticalFailures: 0,
        heapUsedBytes: 134217728,
        heapMaxBytes: 536870912,
        scanTotalBytes: null,
        storageOpenNodes: null,
        storageWaiting: 0,
      }],
    } } })
  })
  await page.goto('/operations-center')
  const panel = page.getByRole('region', { name: '运行历史排查区' })
  const open = page.locator('.investigation-grid').getByRole('button', { name: /运行历史/ })
  const checkTitle = async () => {
    await open.press('Enter')
    await expect(panel).toBeFocused()
    await settleGeometry(panel)
    const title = panel.getByRole('heading', { name: '运行历史与容量趋势' })
    await expect(title).toBeInViewport()
    await expect.poll(() => title.evaluate((el) => {
      const tabs = document.querySelector('.diagnostics-tabs > .el-tabs__header')!
      return el.getBoundingClientRect().top - tabs.getBoundingClientRect().bottom
    })).toBeGreaterThanOrEqual(0)
  }
  await checkTitle()
  await expect(panel.getByText(/已取得 1 \/ 289/)).toBeVisible()
  await expect(panel.getByText('当前范围未采集到容量数据')).toBeVisible()
  const refresh = panel.getByRole('button', { name: '刷新历史' })
  await refresh.press('Enter')
  await expect.poll(() => reads).toBe(2)
  await expect(panel.getByText('当前范围未采集到容量数据')).toBeVisible()
  await expect(refresh).toBeFocused()
  await page.setViewportSize({ width: 350, height: 844 })
  await checkTitle()
  await expect(panel.getByText('当前范围未采集到容量数据')).toBeVisible()
  expect(await panel.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  expect(reads).toBe(2)
})

test('历史未启用时不展示伪造的零值图表', async ({ page }) => {
  await page.route('**/api/v1/operations/history?*', route => route.fulfill({ json: { code: 200, data: {
    enabled: false,
    hours: 24,
    bucketSeconds: 300,
    from: '2026-11-01T00:00:00Z',
    to: '2026-11-02T00:00:00Z',
    samples: [],
  } } }))
  await page.goto('/operations-center')
  await expect(page.getByText('持久历史采集尚未启用')).toBeVisible()
  await expect(page.getByRole('img', { name: 'JVM 堆内存历史' })).toHaveCount(0)
})

test('Nginx 默认关闭时禁止校验，显式检查仅发送固定请求', async ({ page }) => {
  let calls = 0
  await page.route('**/api/v1/operations/nginx', route => route.fulfill({ json: { code: 200, data: {
    enabled: false,
    state: 'DISABLED',
    configBytes: null,
    configModifiedAt: null,
  } } }))
  await page.route('**/api/v1/operations/nginx/check', (route) => {
    calls++
    expect(route.request().method()).toBe('POST')
    expect(route.request().postData()).toBeNull()
    return route.fulfill({ json: { code: 200, data: { status: 'FAILED', checkedAt: snapshotTime, exitCode: 1 } } })
  })
  await page.goto('/operations-center')
  await expect(page.getByText('配置检查未启用', { exact: true })).toBeVisible()
  const check = page.getByRole('button', { name: '校验配置语法' })
  await expect(check).toBeDisabled()
  expect(calls).toBe(0)
  await page.unroute('**/api/v1/operations/nginx')
  await page.route('**/api/v1/operations/nginx', route => route.fulfill({ json: { code: 200, data: {
    enabled: true,
    state: 'AVAILABLE',
    configBytes: 1234,
    configModifiedAt: snapshotTime,
  } } }))
  await page.getByRole('button', { name: '刷新配置状态' }).click()
  await expect(check).toBeEnabled()
  await check.click()
  await expect(page.getByText('配置语法校验失败', { exact: true })).toBeVisible()
  await expect(page.getByText('退出码 1', { exact: false })).toBeVisible()
  expect(calls).toBe(1)
  await page.route('**/api/v1/operations/nginx/version', (route) => {
    expect(route.request().method()).toBe('POST')
    expect(route.request().postData()).toBeNull()
    return route.fulfill({ json: { code: 200, data: { state: 'AVAILABLE', version: '1.28.0', observedAt: snapshotTime } } })
  })
  await page.route('**/api/v1/operations/nginx/listener-hints', route => route.fulfill({ json: { code: 200, data: { state: 'TEXT_HINTS', ports: [80], observedAt: snapshotTime } } }))
  await page.getByRole('button', { name: '读取安装版本' }).click()
  await expect(page.getByText('安装程序版本 Nginx 1.28.0', { exact: false })).toBeVisible()
  await page.getByRole('button', { name: '核对监听配置文本' }).click()
  await expect(page.getByText('独立数值 listen 文本提示：80', { exact: false })).toBeVisible()
  await expect(page.getByText('不是生效监听配置或端口状态', { exact: false })).toBeVisible()
})

test('持久存储熔断事件区分真实状态机事件与采样变化', async ({ page }) => {
  await page.goto('/operations-center')
  await expect(page.getByRole('heading', { name: '持久存储熔断事件' })).toBeVisible()
  await expect(page.getByText('已采集 5 条事件。', { exact: false })).toBeVisible()
  await expect(page.getByRole('cell', { name: '仅元数据成功', exact: true })).toBeVisible()
  const response = page.waitForResponse(r => r.url().includes('/storage-circuit-history') && r.url().includes('hours=168'))
  const choice = page.getByRole('radiogroup', { name: '熔断事件时间范围', exact: true })
  await expect(choice).toHaveClass(/el-segmented/)
  const initial = choice.getByRole('radio', { name: '近 24 小时', exact: true })
  await initial.focus()
  await expect(initial).toBeChecked()
  await page.keyboard.press('ArrowRight')
  await expect(choice.getByRole('radio', { name: '近 7 天', exact: true })).toBeChecked()
  await expect.poll(() => choice.evaluate((el) => {
    const selected = el.querySelector('.el-segmented__item-selected')!.getBoundingClientRect()
    const item = el.querySelector('.el-segmented__item.is-selected')!.getBoundingClientRect()
    return Math.max(Math.abs(selected.x - item.x), Math.abs(selected.width - item.width))
  })).toBeLessThanOrEqual(1)
  expect((await (await response).json()).data.hours).toBe(168)
  await expect(page.getByRole('cell', { name: '节点恢复', exact: true })).toBeVisible()
})

test('Nginx 按需观察进程并仅展示投影日志，切换类别清除旧结果', async ({ page }) => {
  let reads = 0
  await page.route('**/api/v1/operations/nginx/runtime', route => route.fulfill({ json: { code: 200, data: { state: 'PROCESS_MATCHED', observedAt: snapshotTime } } }))
  await page.route('**/api/v1/operations/nginx/logs?*', (route) => {
    reads++
    const kind = new URL(route.request().url()).searchParams.get('kind')
    return route.fulfill({ json: { code: 200, data: { state: 'AVAILABLE', kind, observedAt: snapshotTime, truncated: true, omitted: 1, entries: [kind === 'access' ? { time: snapshotTime, method: 'GET', status: 502, requestSeconds: 0.25, severity: null } : { time: '2026-11-02T01:00:00', method: null, status: null, requestSeconds: null, severity: 'error' }] } } })
  })
  await page.goto('/operations-center')
  await expect(page.getByRole('heading', { name: 'Nginx 运行观察与脱敏日志' })).toBeVisible()
  expect(reads).toBe(0)
  await page.getByRole('button', { name: '核对本地进程' }).click()
  await expect(page.getByText('PID 对应本地安装程序正在运行', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '读取脱敏日志' }).click()
  await expect(page.getByRole('cell', { name: '502', exact: true })).toBeVisible()
  const choice = page.getByRole('radiogroup', { name: 'Nginx 日志类型', exact: true })
  await expect(choice).toHaveClass(/el-segmented/)
  const initial = choice.getByRole('radio', { name: '访问摘要', exact: true })
  await initial.focus()
  await expect(initial).toBeChecked()
  await page.keyboard.press('ArrowRight')
  await expect(choice.getByRole('radio', { name: '错误级别', exact: true })).toBeChecked()
  await expect.poll(() => choice.evaluate((el) => {
    const selected = el.querySelector('.el-segmented__item-selected')!.getBoundingClientRect()
    const item = el.querySelector('.el-segmented__item.is-selected')!.getBoundingClientRect()
    return Math.max(Math.abs(selected.x - item.x), Math.abs(selected.width - item.width))
  })).toBeLessThanOrEqual(1)
  await expect(page.getByRole('cell', { name: '502', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '读取脱敏日志' }).click()
  await expect(page.getByRole('cell', { name: 'error', exact: true })).toBeVisible()
  expect(reads).toBe(2)
  await page.route('**/api/v1/operations/nginx/windows-observation', (route) => {
    expect(route.request().method()).toBe('POST')
    expect(route.request().postData()).toBeNull()
    return route.fulfill({ json: { code: 200, data: { state: 'OBSERVED', serviceState: 'RUNNING', listenerState: 'OBSERVED', ports: [80], observedAt: snapshotTime } } })
  })
  await page.getByRole('button', { name: '核对 Windows 服务与 TCP 监听' }).click()
  await expect(page.getByText('MRR-Gateway 服务：运行中', { exact: true })).toBeVisible()
  await expect(page.getByText('已核对 Nginx 进程的本地 TCP 监听：80', { exact: true })).toBeVisible()
  await expect(page.getByText('不证明两者属于同一启动链', { exact: false })).toBeVisible()
})

test('运维排查入口连接存储历史、运行历史与专用分析页面', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  const data = { ...snapshot('READ_WRITE'), nasRuntime: { inUse: 1, limit: 2, nodes: [{ ordinal: 1, state: 'OPEN', inUse: 1, limit: 1 }] } }
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/operations-center')
  const grid = page.locator('.investigation-grid')
  await expect(grid).toBeVisible()
  await grid.screenshot({ path: testInfo.outputPath('investigation.png'), animations: 'disabled' })
  await grid.getByRole('button', { name: /运行历史/ }).click()
  await expect(page.getByRole('region', { name: '运行历史排查区' })).toBeFocused()
  await page.getByRole('button', { name: '查看 NAS 历史事件' }).click()
  const region = page.getByRole('region', { name: '存储事件排查区' })
  await expect(region).toBeFocused()
  await expect(region).toHaveCSS('outline-style', 'none')
  await expect(region.getByRole('status')).toContainText('匹配 5 / 已加载 5')
  await region.getByRole('combobox', { name: '存储历史事件类型' }).focus()
  await page.keyboard.press('Enter')
  await page.getByRole('option', { name: '节点恢复' }).click()
  await expect(region.getByRole('status')).toContainText('匹配 1 / 已加载 5')
  await region.getByRole('button', { name: '重置存储事件筛选' }).click()
  await expect(region.getByRole('status')).toContainText('匹配 5 / 已加载 5')
  await grid.getByRole('button', { name: /接口性能/ }).click()
  await expect(page).toHaveURL(/\/monitoring#response-analysis$/)
  await expect(page.getByRole('heading', { name: '接口响应分析', exact: true })).toBeVisible()
})

test('运维文本骨架保留占位，失败重试与真实空态分离', async ({ page }) => {
  let release!: () => void
  let reads = 0
  await page.route('**/api/v1/operations/history?*', async (route) => {
    reads++
    if (reads === 1) {
      await new Promise<void>((resolve) => { release = resolve })
      await route.fulfill({ status: 503, json: { code: 503, message: '合成历史请求失败' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: { enabled: false, hours: 24, bucketSeconds: 300, from: '2026-11-01T00:00:00Z', to: '2026-11-02T00:00:00Z', samples: [] } } })
  })
  await page.goto('/operations-center')
  const panel = page.locator('.mrr-section-card').filter({ has: page.getByRole('heading', { name: '运行历史与容量趋势', exact: true }) })
  const loading = panel.getByRole('status', { name: '内容加载中' })
  await expect(loading).toHaveAttribute('aria-busy', 'true')
  await expect(loading.locator('.skeleton-text-line')).toHaveCount(4)
  expect(await loading.evaluate(el => el.getBoundingClientRect().height)).toBeCloseTo(128, 0)
  release()
  const error = panel.getByRole('alert').filter({ hasText: '历史采样读取失败' })
  await expect(error).toBeVisible()
  await error.getByRole('button', { name: '重试' }).press('Enter')
  await expect(panel.getByRole('button', { name: '刷新历史' })).toBeFocused()
  await expect(panel.getByRole('status').filter({ hasText: '持久历史采集尚未启用' })).toBeVisible()
  await expect(error).toHaveCount(0)
  expect(reads).toBe(2)
})

test('体检分区卡保留三类状态强调条和详情展开', async ({ page }) => {
  const checks = [
    { code: 'synthetic-pass', name: '合成通过检查', passed: true, severity: 'WARNING', message: '合成通过', details: { observed: 'ok' } },
    { code: 'synthetic-warning', name: '合成警告检查', passed: false, severity: 'WARNING', message: '合成警告', suggestion: '合成建议', details: { observed: 'warning' } },
    { code: 'synthetic-critical', name: '合成严重检查', passed: false, severity: 'CRITICAL', message: '合成故障', suggestion: '合成建议', details: { observed: 'critical' } },
  ]
  await page.route('**/api/v1/operations/diagnostics/run', route => route.fulfill({ json: { code: 200, data: { startedAt: snapshotTime, completedAt: snapshotTime, mode: 'READ_WRITE', readOnly: false, summary: { total: 3, passed: 1, failed: 2, warnings: 1, critical: 1 }, checks } } }))
  await page.goto('/operations-center?tab=diagnostics')
  await page.getByRole('button', { name: '开始全面体检' }).click()
  const cards = page.locator('.check-card')
  await expect(cards).toHaveCount(3)
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 900 })
    for (const [index, tone] of ['success', 'warning', 'danger'].entries()) {
      const card = cards.nth(index)
      await expect(card).toHaveClass(/mrr-section-card/)
      await expect(card).toHaveCSS('border-left-width', '3px')
      await expect(card.locator(`.mrr-status-tag--${tone}`)).toBeVisible()
      await expect.poll(() => card.evaluate((el, tone) => {
        const probe = document.createElement('span')
        probe.style.color = `var(--mrr-tone-${tone})`
        el.appendChild(probe)
        const expected = getComputedStyle(probe).color
        probe.remove()
        return getComputedStyle(el).borderLeftColor === expected && el.scrollWidth <= el.clientWidth + 1
      }, tone)).toBe(true)
    }
  }
  await cards.last().getByText('查看检测详情', { exact: true }).click()
  await expect(cards.last().locator('.detail-json')).toContainText('"observed": "critical"')
})

test('空扫描窗口及空表在新旧接口下均不展示满覆盖', async ({ page }) => {
  await page.route('**/api/v1/operations/integrity', route => route.fulfill({ json: { code: 200, data: {
    status: 'READY',
    generatedAt: '2026-12-24T00:00:00Z',
    totalActiveScans: 0,
    archiveCoverage: 1,
    ossCoverage: null,
    missingSjh: 0,
    brokenLinks: 0,
    duplicateArchiveGroups: 0,
    tables: [{ table: 'mr_scan', total: 0, linked: 0, unlinked: 0, coverage: 1 }],
  } } }))
  await page.goto('/operations-center?tab=integrity')
  const panel = page.getByRole('tabpanel', { name: '病案数据完整性' })
  await expect(panel.getByText('无样本', { exact: true })).toHaveCount(3)
  await expect(panel.getByText('100.00%', { exact: true })).toHaveCount(0)
})

test('完整性覆盖率按比例显示，刷新失败后隐藏旧快照并支持重试', async ({ page }) => {
  await page.goto('/operations-center?tab=integrity')
  const panel = page.getByRole('tabpanel', { name: '病案数据完整性' })
  await expect(panel.getByText('96.88%', { exact: true }).first()).toBeVisible()
  await expect(panel.getByText('75.00%', { exact: true })).toBeVisible()
  await page.route('**/api/v1/operations/integrity', route => route.fulfill({ status: 500, json: { code: 500, message: 'synthetic error' } }))
  await panel.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(panel.getByText('完整性快照读取失败')).toBeVisible()
  await expect(panel.getByText('75.00%', { exact: true })).toHaveCount(0)
  await page.unroute('**/api/v1/operations/integrity')
  await panel.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(panel.getByText('75.00%', { exact: true })).toBeVisible()
})

test('运维筛选和 Nginx 命令在四档宽度内不遮挡', async ({ page }) => {
  await page.goto('/operations-center')
  const ranges = page.getByRole('radiogroup', { name: '熔断事件时间范围' })
  await expect(ranges).toBeVisible()
  await expect(page.locator('.nginx-config-status .mrr-status-tag')).toBeVisible()

  for (const width of [1440, 1100, 760, 390]) {
    await page.setViewportSize({ width, height: 900 })
    if (width === 390) {
      await page.getByRole('button', { name: '展开历史与网关详情' }).click()
    }
    await expect(ranges).toBeVisible()
    await expect(page.locator('.nginx-config-status .mrr-status-tag')).toBeVisible()
    await expect.poll(() => page.evaluate(() => {
      function clean(root: string, selector: string, count: number) {
        const host = document.querySelector(root)!
        const box = host.getBoundingClientRect()
        const controls = Array.from(host.querySelectorAll(selector), el => el.getBoundingClientRect())
        return controls.length === count && controls.every((a, index) =>
          a.width > 0 && a.left >= box.left - 1 && a.right <= box.right + 1
          && controls.slice(index + 1).every(b => Math.min(a.right, b.right) - Math.max(a.left, b.left) <= 1
            || Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) <= 1))
      }

      return clean('.circuit-history-filters', '.el-segmented, .el-select, .mrr-filter-bar__actions > button', 5)
        && clean('.nginx-actions', 'button', 4)
    }), { message: `${width}px：同组控件不得重叠或越出容器` }).toBe(true)
  }
})

test('诊断与维护独立挂载，切换保留查询与历史，不自动执行操作', async ({ page }) => {
  const requests: string[] = []
  page.on('request', (request) => {
    if (/\/api\/v1\/operations\/(?:maintenance|permission-matrix|diagnostics)/.test(request.url())) {
      requests.push(`${request.method()} ${new URL(request.url()).pathname.replace(/^\/proxy\//, '/')}`)
    }
  })
  await page.goto('/operations-center?search=sample&tab=overview')
  const workspace = page.locator('[data-workspace-switch="operations"]')
  await expect(page.getByRole('button', { name: '刷新看板' })).toBeEnabled()
  await expect(page.locator('#tab-maintenance, #tab-permissions')).toHaveCount(0)
  expect(requests).toEqual([])
  await workspace.getByText('维护操作').click()
  await expect(page.getByRole('tab', { name: '维护模式' })).toHaveAttribute('aria-selected', 'true')
  await expect(page.locator('#tab-overview, #tab-diagnostics')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '一键全面体检' })).toHaveCount(0)
  await expect.poll(() => requests).toContain('GET /api/v1/operations/maintenance')
  await page.getByRole('tab', { name: '权限矩阵' }).click()
  await expect(page).toHaveURL(/search=sample&tab=permissions/)
  await expect.poll(() => requests).toContain('GET /api/v1/operations/permission-matrix')
  await page.goBack()
  await expect(page.getByRole('tab', { name: '运维总览' })).toHaveAttribute('aria-selected', 'true')
  await page.goForward()
  await expect(page.getByRole('tab', { name: '权限矩阵' })).toHaveAttribute('aria-selected', 'true')
  expect(requests.every(request => request.startsWith('GET '))).toBe(true)
})

test('后台任务刷新会重新取全局统计，列表状态和范围显示中文', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  let updated = false
  let summaries = 0
  await page.route(overviewUrl, async (route) => {
    const data = snapshot('READ_WRITE')
    summaries++
    data.taskSummary.active = updated ? 0 : 1
    data.taskSummary.counts.SUCCESS = updated ? 201 : 200
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.route('**/api/v1/operations/exports*', route => route.fulfill({
    json: { code: 200, data: [{ id: 'synthetic', scope: 'WHOLE_ARCHIVE', format: 'ZIP', status: updated ? 'SUCCESS' : 'PROCESSING', download_count: 7, planned_count: 1, processed_count: updated ? 1 : 0 }] },
  }))
  await page.goto('/operations-center?tab=tasks')
  await expect(page.getByText('下载尝试', { exact: true }).first()).toBeVisible()
  await expect(page.getByText(/续传.*断流.*完整接收/)).toBeVisible()
  await expect(page.locator('.job-table').getByText('7', { exact: true })).toBeVisible()
  const trigger = page.getByRole('button', { name: '查看后台任务概览' })
  const summary = page.getByRole('dialog', { name: '后台任务概览' })
  await trigger.click()
  await expect(summary.getByText('200', { exact: true })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(summary).toBeHidden()
  const row = page.locator('.job-table .el-table__row').first()
  await expect(row).toContainText('整份病案')
  await expect(row).toContainText('处理中')
  updated = true
  await page.locator('.toolbar-row:visible').getByRole('button', { name: '刷新', exact: true }).click()
  await expect(row).toContainText('已完成')
  await trigger.click()
  await expect(summary.getByText('201', { exact: true })).toBeVisible()
  expect(summaries).toBe(2)
})

test('修改诊断目标后丢弃原请求，允许重新诊断', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  const endpoint = '**/api/v1/operations/image-source*'
  await page.route(endpoint, async (route) => {
    const response = await route.fetch()
    await gate
    await route.fulfill({ response })
  }, { times: 1 })
  await page.goto('/operations-center?tab=image')
  const id = page.locator('.diagnosis-form .el-input-number input')
  const start = page.getByRole('button', { name: '开始诊断' })
  await id.fill('1')
  const first = page.waitForRequest(endpoint)
  await start.click()
  await first
  await id.fill('2')
  await id.blur()
  const complete = page.waitForResponse(endpoint)
  release()
  await complete
  await expect(start).toBeEnabled()
  await expect(page.getByText('找到图片', { exact: true })).toHaveCount(0)
  await start.click()
  await expect(page.getByText('未找到图片', { exact: true })).toBeVisible()
  await expect(page.getByText(/本次诊断目标.*图片 ID 2/)).toBeVisible()
})

test('只读账号不能通过深链接打开编辑或影像诊断', async ({ page }) => {
  const permissions = ['system:read', 'role:read']
  const profile = { id: 72, username: 'synthetic-review', roleCode: 'DOCTOR', status: 'active', permissions, mustChangePassword: false }
  await isolateLocalVisualSettings(page)
  await page.addInitScript((user) => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { enablePermission: true, enableMotion: false },
      menu: { mode: 'single' },
    }))
    localStorage.setItem('mrr:auth:schema-version', '1')
    localStorage.setItem('mrr:auth:token', 'synthetic-review-token')
    localStorage.setItem('mrr:auth:account', user.username)
    localStorage.setItem('mrr:auth:profile', JSON.stringify(user))
    localStorage.setItem('mrr:auth:permissions', JSON.stringify(user.permissions))
  }, profile)
  await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: profile } }))
  const writes: string[] = []
  page.on('request', (request) => {
    if (request.url().includes('/readiness/refresh') || request.url().includes('/image-source') || (request.url().includes('/roles') && request.method() !== 'GET')) {
      writes.push(request.method())
    }
  })
  await page.goto('/permissions')
  await expect(page.getByText(/仅可查看权限/)).toBeVisible()
  await expect(page.locator('[data-edit-role]')).toHaveCount(0)
  const expand = page.getByRole('button', { name: '查看全部权限' })
  await expand.press('Enter')
  await expect(page.locator('.role-card.admin .permission-groups')).toBeVisible()
  await page.goto('/operations-center?tab=image')
  await expect(page.getByRole('button', { name: '刷新看板' })).toBeVisible()
  await expect(page.getByRole('button', { name: '开始诊断' })).toHaveCount(0)
  await expect(page.getByRole('tab', { name: '操作审计' })).toHaveCount(0)
  await page.goto('/operations-center?tab=maintenance')
  const refresh = page.getByRole('button', { name: '刷新状态', exact: true })
  await expect(refresh).toBeEnabled()
  await Promise.all([
    page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/api/v1/operations/readiness') && response.request().method() === 'GET'),
    refresh.click(),
  ])
  expect(writes).toEqual([])
})

test('窄屏按需打开运行历史，键盘可收起，异常提示始终可用', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 375, height: 900 })
  await page.goto('/operations-center')
  const metrics = page.locator('.overview-metrics .mrr-metric-card')
  await expect(metrics).toHaveCount(4)
  await expect.poll(() => metrics.evaluateAll(cards => new Set(cards.map(card => card.getBoundingClientRect().y)).size)).toBe(2)
  const history = page.getByRole('region', { name: '运行历史排查区' })
  await expect(page.locator('[aria-label=运行历史排查区]')).toHaveCount(0)
  await page.locator('.investigation-grid').getByRole('button', { name: /运行历史/ }).click()
  await expect(history).toBeFocused()
  const collapse = page.getByRole('button', { name: '收起历史与网关详情' })
  await collapse.press('Enter')
  await expect(page.locator('[aria-label=运行历史排查区]')).toBeHidden()
  await expect(page.locator('[aria-label=运行历史排查区]')).toHaveCount(1)
  await expect(page.getByRole('button', { name: '展开历史与网关详情' })).toHaveAttribute('aria-expanded', 'false')
  await expect(page.getByText('待处理问题', { exact: true })).toBeVisible()
})

test('堆内存未采集时不展示零负载进度', async ({ page }) => {
  const data = snapshot('READ_WRITE')
  await page.route(overviewUrl, route => route.fulfill({ json: { code: 200, data: { ...data, runtime: { ...data.runtime, heapUsedBytes: null } } } }))
  await page.goto('/operations-center')
  await expect(page.locator('.runtime-facts')).toContainText('未知 /')
  await expect(page.getByLabel('JVM 堆内存使用率')).toHaveCount(0)
})

test('权限矩阵筛选后表格随内容收起，清空筛选后可滚到末行', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1366, height: 768 })
  const endpoints = Array.from({ length: 36 }, (_, i) => ({
    key: `GET /sample/${i}`,
    method: 'GET',
    path: `/sample/${i}`,
    operation: `查询样例 ${i}`,
    policy: 'PERMISSION',
    requiredPermissions: ['audit:read'],
    roleAccess: { AUDITOR: true, VIEWER: false },
  }))
  await page.route('**/api/v1/operations/permission-matrix?*', route => route.fulfill({
    json: {
      code: 200,
      data: {
        generatedAt: snapshotTime,
        endpoints,
        roles: [
          { code: 'AUDITOR', name: '审计员', permissions: ['audit:read'] },
          { code: 'VIEWER', name: '浏览者', permissions: [] },
        ],
        diff: { available: false, changeCount: 0, changes: [] },
      },
    },
  }))
  await page.goto('/operations-center?tab=permissions')
  const pane = page.locator('#pane-permissions')
  const table = pane.locator('.el-table').first()
  const rows = table.locator('tbody tr.el-table__row')
  const keyword = pane.getByRole('textbox', { name: '搜索接口、操作或权限' })
  await expect(rows).toHaveCount(endpoints.length)
  await settleGeometry(pane)
  const save = (await pane.getByRole('button', { name: '保存版本快照' }).boundingBox())!
  const refresh = (await pane.getByRole('button', { name: '刷新' }).boundingBox())!
  const search = (await keyword.boundingBox())!
  expect(Math.abs(search.y + search.height / 2 - refresh.y - refresh.height / 2)).toBeLessThanOrEqual(1)
  expect(Math.abs(save.y - refresh.y)).toBeLessThanOrEqual(1)
  expect(refresh.x - save.x - save.width).toBeCloseTo(8, 0)

  await keyword.fill('/sample/35')
  await expect(rows).toHaveCount(1)
  const bottomGap = () => table.evaluate((el) => {
    const last = el.querySelector('tbody tr:last-child')!
    return Math.abs(el.getBoundingClientRect().bottom - last.getBoundingClientRect().bottom)
  })
  await expect.poll(bottomGap).toBeLessThanOrEqual(18)
  const scroll = table.locator('.el-table__body-wrapper .el-scrollbar__wrap')
  await expect(rows.first()).toContainText('拒绝')
  await expect.poll(() => scroll.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  await page.setViewportSize({ width: 1024, height: 768 })
  await settleGeometry(pane)
  await expect.poll(() => scroll.evaluate(el => el.scrollWidth - el.clientWidth)).toBeGreaterThan(0)
  await scroll.evaluate((el) => { el.scrollLeft = el.scrollWidth })
  await expect(rows.first().getByText('拒绝')).toBeInViewport({ ratio: 1 })
  await expect(rows.first().getByText('/sample/35')).toBeInViewport({ ratio: 1 })
  await keyword.fill('无匹配项')
  await expect(table.locator('.el-table__empty-block')).toBeVisible()
  await expect.poll(() => table.evaluate(el => el.clientHeight)).toBeLessThan(300)
  await keyword.clear()
  await expect(rows).toHaveCount(endpoints.length)
  await settleGeometry(table)
  expect((await table.boundingBox())!.height).toBeLessThanOrEqual(600)
  await scroll.evaluate((el) => { el.scrollTop = el.scrollHeight })
  await expect.poll(() => scroll.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
  await expect.poll(bottomGap).toBeLessThanOrEqual(18)
})

for (const [tab, endpoint] of [['tasks', 'exports'], ['audit', 'operation-audit']] as const) {
  test(`运维 ${tab} 短表底边贴合末行，长表可滚到最后一行`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.setViewportSize({ width: 1366, height: 768 })
    let count = 1
    await page.route(`**/api/v1/operations/${endpoint}*`, route => route.fulfill({
      json: {
        code: 200,
        data: Array.from({ length: count }, (_, i) => tab === 'tasks'
          ? { id: String(i), format: 'ZIP', status: 'SUCCESS', scope: 'WHOLE_ARCHIVE', planned_count: 1, processed_count: 1 }
          : { id: i, username: '示例用户', method: 'POST', response_status: '200' }),
      },
    }))
    await page.goto(`/operations-center?tab=${tab}`)
    const pane = page.locator(`#pane-${tab}`)
    const table = pane.locator('.el-table')
    const rows = table.locator('tbody tr.el-table__row')
    await expect(rows).toHaveCount(1)
    const bottomGap = () => table.evaluate((el) => {
      const last = el.querySelector('tbody tr:last-child')!
      return Math.abs(el.getBoundingClientRect().bottom - last.getBoundingClientRect().bottom)
    })
    await expect.poll(bottomGap).toBeLessThanOrEqual(18)
    if (tab === 'tasks') {
      await table.locator('.el-table__expand-icon').click()
      await expect(table.locator('.job-details')).toBeVisible()
      await expect.poll(bottomGap).toBeLessThanOrEqual(18)
    }
    count = 36
    await pane.getByRole('button', { name: '刷新', exact: true }).click()
    await expect(rows).toHaveCount(count)
    await settleGeometry(table)
    expect((await table.boundingBox())!.height).toBeLessThanOrEqual(tab === 'tasks' ? 600 : 640)
    const scroll = table.locator('.el-table__body-wrapper .el-scrollbar__wrap')
    await scroll.evaluate((el) => { el.scrollTop = el.scrollHeight })
    await expect.poll(() => scroll.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
    await expect.poll(bottomGap).toBeLessThanOrEqual(18)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
  })

  test(`运维 ${tab} 刷新收到拒绝时移除旧内容，恢复权限后仅显示新记录`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    let denied = false
    let value = 'SYNTHETIC-OLD'
    await page.route(`**/api/v1/operations/${endpoint}*`, async (route) => {
      if (denied) {
        await route.fulfill({ status: 403, json: { code: 403, message: '无权查看' } })
        return
      }
      const row = tab === 'tasks'
        ? { id: 'sample', status: 'SUCCESS', scope: 'WHOLE_ARCHIVE', format: 'ZIP', bah: value, planned_count: 1, processed_count: 1 }
        : { id: 1, username: value, method: 'POST', response_status: '200' }
      await route.fulfill({ json: { code: 200, data: [row] } })
    })
    await page.goto(`/operations-center?tab=${tab}`)
    const refresh = page.locator('.toolbar-row:visible').getByRole('button', { name: '刷新', exact: true })
    await expect(page.locator('.operations-center')).toContainText(value)
    denied = true
    await refresh.click()
    await expect(page.getByText(/读取失败，请重新核对权限并刷新/)).toBeVisible()
    await expect(page.getByText('SYNTHETIC-OLD', { exact: false })).toHaveCount(0)
    value = 'SYNTHETIC-NEW'
    denied = false
    await refresh.click()
    await expect(page.locator('.operations-center')).toContainText(value)
    await expect(page.getByText(/读取失败，请重新核对权限并刷新/)).toHaveCount(0)
  })
}

test('窄屏网络节点的历史入口不被诊断卡片裁切', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/operations-center')
  const history = page.locator('.network-node-tags').getByRole('button', { name: /历史事件/ })
  await expect(history.first()).toBeVisible()
  for (const width of [320, 350, 390, 760, 1100]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => history.evaluateAll(nodes => nodes.length > 0 && nodes.every((button) => {
      const card = button.closest('.el-card__body')!
      const row = button.closest('.issue-row')!.getBoundingClientRect()
      const rect = button.getBoundingClientRect()
      return card.scrollWidth <= card.clientWidth + 1 && rect.left >= row.left - 1 && rect.right <= row.right + 1
    }))).toBe(true)
  }
})

test('任务状态筛选保留可见名称与选中值', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/operations-center?tab=tasks')
  const status = page.getByRole('combobox', { name: '任务状态', exact: true })
  await expect(status).toHaveAccessibleName('任务状态')
  const selector = page.locator('.export-status-filter')
  await selector.click()
  await page.getByRole('option', { name: '已完成', exact: true }).click()
  await expect(selector.getByText('任务状态', { exact: true })).toBeVisible()
  await expect(selector).toContainText('已完成')
  await expect(status).toHaveAccessibleName('任务状态')
})
