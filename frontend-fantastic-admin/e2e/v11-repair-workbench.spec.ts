import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.use({ actionTimeout: 10_000 })

test('修复工单必须显式确认，审批执行复验和审计按服务器状态更新', async ({ page }) => {
  let status = 'PROPOSED'
  const changes: string[] = []
  const order = () => ({ id: 901, issueId: 2, scanId: 3, targetArchiveId: 2, status, proposedBy: 11, approvedBy: status === 'PROPOSED' ? null : 12 })
  await page.route('**/api/v1/system/data-quality/repair-orders**', async (route) => {
    const url = new URL(route.request().url())
    if (route.request().method() === 'POST') {
      const action = url.pathname.split('/').at(-1)!
      changes.push(action)
      status = ({ approve: 'APPROVED', apply: 'APPLIED', verify: 'VERIFIED' } as Record<string, string>)[action] || status
      await route.fulfill({ json: { code: 200, meta: { requestId: '0123456789abcdef' }, data: order() } })
      return
    }
    if (url.pathname.endsWith('/events')) {
      const events = ['PROPOSED', ...changes.map(action => ({ approve: 'APPROVED', apply: 'APPLIED', verify: 'VERIFIED' } as Record<string, string>)[action])]
      await route.fulfill({ json: { code: 200, data: events.map((action, i) => ({ id: i + 1, orderId: 901, actorId: i ? 12 : 11, action, beforeArchiveId: action === 'VERIFIED' ? 2 : null, afterArchiveId: ['APPLIED', 'VERIFIED'].includes(action) ? 2 : null, createdAt: '2026-07-21T00:00:00Z' })) } })
      return
    }
    await route.fulfill({ json: { code: 200, data: { enabled: true, actorId: 12, orders: [order()], compensationHints: { 901: 'RELINK' } } } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '修复工单', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await expect(pane.locator('.mrr-status-tag--warning').filter({ hasText: '待审批' })).toBeVisible()
  await expect(pane.getByRole('button', { name: '确认执行', exact: true })).toHaveCount(0)
  await pane.getByRole('button', { name: '审批通过', exact: true }).click()
  await page.getByRole('dialog', { name: '审批通过', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '审批通过', exact: true })).toBeHidden()
  expect(changes).toEqual([])
  for (const [label, target] of [['审批通过', '已审批'], ['确认执行', '已执行'], ['复验', '已复验']]) {
    await pane.getByRole('button', { name: label, exact: true }).click()
    const dialog = page.getByRole('dialog', { name: label, exact: true })
    if (label !== '复验') {
      await expect(dialog).toContainText('当前无法恢复空关联，数据库会自动重新关联')
    }
    await dialog.getByRole('button', { name: label, exact: true }).click()
    const tone = target === '已复验' ? 'success' : 'info'
    await expect(pane.locator(`.el-table .mrr-status-tag--${tone}`).filter({ hasText: target })).toBeVisible()
    await expect(pane.getByRole('region', { name: '工单事务审计' }).locator(`.mrr-status-tag--${tone}`).filter({ hasText: target })).toBeVisible()
  }
  await expect(pane.getByText(/本次写入回执.*0123456789abcdef/)).toBeVisible()
  await expect(pane.getByText(/工单状态与最后事件不一致/)).toHaveCount(0)
  expect(changes).toEqual(['approve', 'apply', 'verify'])
  await expect(pane.getByRole('heading', { name: '工单 #901 · 事务审计' })).toBeVisible()
  await expect(pane.getByRole('region', { name: '最近已加载关联证据' })).toContainText('复验时关联观察')
  await expect(pane.getByRole('region', { name: '最近已加载关联证据' })).toContainText('不代表当前数据库状态')
  await expect(pane.getByText('未关联 → 主档 #2', { exact: true })).toBeVisible()
  await expect(pane.getByText('主档 #2 → 主档 #2', { exact: true })).toBeVisible()
  await expect(pane.getByText('未关联 → 未关联', { exact: true })).toHaveCount(0)
  await expect(pane.getByText('已复验 · 操作者 #12')).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('repair-workbench.png'), fullPage: true })
})

test('审批人冲突时暂停执行，重新核对完整审计后恢复', async ({ page }) => {
  let consistent = false
  const row = { id: 901, issueId: 2, scanId: 3, targetArchiveId: 2, status: 'APPROVED', proposedBy: 11, approvedBy: 12 }
  await page.route('**/api/v1/system/data-quality/repair-orders**', async (route) => {
    const data = route.request().url().includes('/events')
      ? ['PROPOSED', 'APPROVED'].map((action, i) => ({
          id: i + 1,
          orderId: row.id,
          actorId: i === 0 ? 11 : consistent ? 12 : 99,
          action,
          beforeArchiveId: null,
          afterArchiveId: null,
          createdAt: '2026-07-21T00:00:00Z',
        }))
      : { enabled: true, actorId: 12, orders: [row] }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '修复工单', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  const audit = pane.getByRole('button', { name: '审计', exact: true })
  await audit.click()
  await expect(pane.getByText(/审计证据不完整或冲突/)).toBeVisible()
  await expect(pane.getByRole('button', { name: '确认执行' })).toHaveCount(0)
  consistent = true
  await pane.getByRole('button', { name: '刷新工单' }).click()
  await audit.click()
  await expect(pane.getByText('已审批 · 操作者 #12')).toBeVisible()
  await expect(pane.getByRole('button', { name: '确认执行' })).toBeVisible()
})

test('第二页取消后单独核实工单，保留首页分页游标并展示事件编号', async ({ page }) => {
  const row = { id: 2, issueId: 1, scanId: 3, targetArchiveId: 4, proposedBy: 12, approvedBy: null, status: 'PROPOSED' }
  const latest = Array.from({ length: 50 }, (_, index) => ({ ...row, id: 52 - index, status: 'CANCELLED' }))
  const writes: string[] = []
  const cursors: string[] = []
  await page.route('**/api/v1/system/data-quality/repair-orders**', async (route) => {
    const url = new URL(route.request().url())
    let data: unknown
    if (route.request().method() === 'POST') {
      writes.push(url.pathname.replace(/^\/proxy(?=\/api\/)/, ''))
      data = { ...row, status: 'CANCELLED' }
    }
    else if (url.pathname.endsWith('/2/events')) {
      data = [{ id: 88, orderId: 2, actorId: 12, action: 'CANCELLED', beforeArchiveId: null, afterArchiveId: null, createdAt: '2026-12-24T09:00:00Z' }]
    }
    else if (url.pathname.endsWith('/2')) {
      data = { ...row, status: 'CANCELLED' }
    }
    else {
      const before = url.searchParams.get('before')
      if (before) { cursors.push(before) }
      data = { actorId: 12, enabled: true, orders: before ? [{ ...row, status: writes.length ? 'CANCELLED' : 'PROPOSED' }] : latest }
    }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '修复工单', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  const next = pane.getByRole('button', { name: '加载更多工单' })
  await next.click()
  await pane.getByRole('button', { name: '取消工单', exact: true }).click()
  await page.getByRole('dialog', { name: '取消工单' }).getByRole('button', { name: '取消工单' }).click()
  const audit = pane.getByRole('region', { name: '工单事务审计' })
  await expect(audit).toContainText('工单 #2')
  await expect(audit).toContainText('事件 #88')
  await expect(audit).toContainText('已取消')
  await next.click()
  await expect(next).toHaveCount(0)
  expect(cursors).toEqual(['3', '3'])
  expect(writes).toEqual(['/api/v1/system/data-quality/repair-orders/2/cancel'])
})

test('演示病案完整性显示固定成员与版本，写操作关闭', async ({ page }) => {
  await page.goto('/data-relations')
  await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('病案核对').click()
  const input = page.getByRole('textbox', { name: '病案查询值', exact: true })
  await input.fill('26070000')
  await input.press('Enter')
  await expect(page.getByText('病案主档 #1', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '文件完整性', exact: true }).press('Enter')
  await expect(page.getByRole('heading', { name: '影像文件完整性' })).toBeVisible()
  await expect(page.getByText(/固定成员 2 \/ 2/)).toBeVisible()
  await expect(page.getByText('后台校验功能尚未启用')).toBeVisible()
  await expect(page.getByRole('button', { name: '开始校验', exact: true })).toHaveCount(0)
  const compare = page.getByRole('combobox', { name: '完整性比较基准版本' })
  await expect(compare).toBeEnabled()
  await compare.focus()
  await compare.press('Enter')
  await expect(compare).toHaveAttribute('aria-expanded', 'true')
  await page.getByRole('option', { name: /^#1 ·/ }).click()
  await page.getByRole('button', { name: '比较版本', exact: true }).click()
  await expect(page.getByText('新增成员', { exact: true })).toBeVisible()
  await expect(page.getByText('完整摘要不可比较', { exact: false })).toBeVisible()
  const downloadPromise = page.waitForEvent('download')
  await page.getByRole('button', { name: '下载比较摘要 JSON' }).click()
  const download = await downloadPromise
  expect(download.suggestedFilename()).toBe('manifest-comparison-1-1001.json')
  await page.getByRole('button', { name: '查看完整性报告', exact: true }).click()
  await expect(page.getByText('报告版本 #1001', { exact: false })).toBeVisible()
  await expect(page.getByText('未处理 0', { exact: false })).toBeVisible()
  await expect(page.getByText('异常全量汇总：UNVERIFIED 2', { exact: false })).toBeVisible()
  const reportPromise = page.waitForEvent('download')
  await page.getByRole('button', { name: '下载完整性报告 JSON', exact: true }).click()
  const report = await reportPromise
  expect(report.suggestedFilename()).toBe('manifest-report-1001.json')
  const stream = await report.createReadStream()
  const chunks = []
  for await (const chunk of stream) { chunks.push(chunk) }
  const data = JSON.parse(Buffer.concat(chunks).toString('utf8'))
  expect(data).toMatchObject({ reportVersion: 1, archiveId: 1, version: 1001, snapshotCount: 2, processed: 2, anomalies: 2, anomalyCounts: { UNVERIFIED: 2 }, scope: 'FIXED_MEMBERSHIP_OBSERVATION' })

  await page.screenshot({ path: test.info().outputPath('manifest-workbench.png'), fullPage: true })
})

test('独立病案工作台直接查询、影像核对及窄屏布局', async ({ page }) => {
  // Multi-step workflow: keep the original per-action/assertion bounds.
  test.setTimeout(90_000)
  const globalRequests: string[] = []
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname
    if (path.endsWith('/system/data-relations/overview') || path.endsWith('/system/data-quality/summary') || path.endsWith('/system/data-quality/issues')) {
      globalRequests.push(path)
    }
  })
  await page.goto('/archive-workbench')
  await expect(page.getByRole('heading', { name: '病案工作台', exact: true })).toBeVisible()
  await expect(page.getByRole('textbox', { name: '病案查询值', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '执行检查', exact: true })).toHaveCount(0)
  await expect(page.getByText('关联键非空率（估算）', { exact: true })).toHaveCount(0)
  const search = page.getByRole('textbox', { name: '病案查询值', exact: true })
  await search.fill('26070000')
  await search.press('Enter')
  await expect(page.getByText('病案主档 #1', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '影像文件完整性' })).toHaveCount(0)
  expect(globalRequests).toEqual([])
  const samples = page.getByRole('group', { name: '有效影像列表' })
  await expect(samples.getByRole('button')).toHaveCount(2)
  await expect(page.getByAltText('待核对影像')).toHaveCount(0)
  await samples.getByRole('button').first().click()
  const image = page.getByAltText('待核对影像')
  await expect(image).toBeVisible()
  await expect.poll(() => image.evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth > 0)).toBe(true)
  await expect(page.getByRole('button', { name: '查看病案主档 1 的关系' })).toBeVisible()
  await expect(page.locator('.archive-header-card')).toContainText('病案主档 #1')
  await page.getByRole('button', { name: '下一张', exact: true }).click()
  await expect(samples.getByRole('button').last()).toHaveAttribute('aria-pressed', 'true')
  await samples.getByRole('button').last().focus()
  await page.keyboard.press('Home')
  await expect(samples.getByRole('button').first()).toHaveAttribute('aria-pressed', 'true')
  await page.keyboard.press('End')
  await expect(samples.getByRole('button').last()).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', { name: '专注原图' }).click()
  await expect(page.getByRole('button', { name: '识别文字', exact: true })).toHaveCount(0)
  await expect(image).toBeVisible()
  await page.getByRole('button', { name: '恢复布局' }).click()
  const controls = page.getByRole('group', { name: '原图显示控制' })
  const zoom = controls.getByRole('button', { name: '放大', exact: true })
  await expect(zoom).toBeEnabled()
  await zoom.click()
  await expect(controls.getByText('125%', { exact: true })).toBeVisible()
  await controls.getByRole('button', { name: '旋转 90°' }).click()
  await expect(image).toHaveCSS('transform', /matrix/)
  await expect(image).toHaveAttribute('style', /rotate\(90deg\)/)
  await controls.getByRole('button', { name: '适应窗口' }).click()
  await expect(controls.getByText('100%', { exact: true })).toBeVisible()
  await expect(image).toHaveAttribute('style', /rotate\(0deg\)/)
  await zoom.click()
  await page.getByRole('button', { name: '上一张', exact: true }).click()
  await expect(controls.getByText('100%', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下一张', exact: true }).click()
  await expect(image).toBeVisible()

  await expect(image).toBeVisible()
  await page.getByRole('button', { name: '识别文字', exact: true }).click()
  await expect(page.getByRole('region', { name: '影像文字识别' })).toBeVisible()
  await page.getByRole('region', { name: '影像文字识别' }).getByRole('button', { name: '收起识别' }).click()
  await page.getByRole('navigation', { name: '病案详情分区' }).getByRole('button', { name: '文件完整性' }).click()
  await expect(page.getByRole('region', { name: '文件完整性分区' })).toBeFocused()
  await expect(page.getByRole('heading', { name: '影像文件完整性' })).toBeVisible()
  await page.getByRole('navigation', { name: '病案详情分区' }).getByRole('button', { name: '影像核对' }).click()
  await expect(page.getByRole('region', { name: '影像核对分区' })).toBeFocused()
  await page.screenshot({ path: test.info().outputPath('standalone-archive-workbench.png'), fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.locator('.archive-candidate')).toHaveCount(1)
  await expect(page.getByRole('button', { name: '更换病案' })).toBeVisible()
  await expect(page.getByRole('button', { name: '下一张', exact: true })).toBeDisabled()
  const narrow = await page.locator('.archive-stack--workspace').evaluate(el => ({ client: el.clientWidth, scroll: el.scrollWidth }))
  expect(narrow.scroll).toBeLessThanOrEqual(narrow.client + 2)
  await page.screenshot({ path: test.info().outputPath('standalone-archive-workbench-mobile.png'), fullPage: true })
  await page.setViewportSize({ width: 1440, height: 1000 })
  await page.getByRole('button', { name: '关闭原图' }).click()
  await expect(image).toHaveCount(0)
})

test('独立病案工作台可从菜单打开，且兼容旧数据治理入口', async ({ page }) => {
  // Multi-step workflow: keep the original per-action/assertion bounds.
  test.setTimeout(90_000)
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值', exact: true })
  await expect(search).toBeVisible()
  await search.fill('26070000')
  await search.press('Enter')
  await expect(page.getByText('病案主档 #1', { exact: true })).toBeVisible()
  const views = page.getByRole('radiogroup', { name: '病案核对与数据关系' })
  await views.getByText('关系总览').click()
  await expect(page).toHaveURL(/data-relations$/)
  await expect(page.getByRole('tab', { name: '关联覆盖', exact: true })).toBeVisible()
  await expect(search).toHaveCount(0)
  await page.goBack()
  await expect(page).toHaveURL(/archive-workbench$/)
  await expect(views.getByRole('radio', { name: '病案核对' })).toBeChecked()
  await expect(search).toHaveValue('')
  await page.reload()
  await expect(search).toBeVisible()
  await page.goto('/data-relations')
  await expect(page.getByRole('tab', { name: '关联覆盖', exact: true })).toBeVisible()
  const navigation = page.getByRole('navigation', { name: '次导航' })
  await expect(navigation).toBeVisible()
  const governance = navigation.getByRole('button', { name: '数据治理', exact: true })
  const entry = navigation.getByRole('link', { name: '病案工作台', exact: true })
  if (!await entry.isVisible()) {
    await governance.click()
  }
  await entry.click()
  await expect(page).toHaveURL(/archive-workbench$/)
  await expect(search).toBeVisible()
})

test('人工决策历史支持键盘查阅，窄屏菜单和行点击均只读取所选案件', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  // 先打开下方案件，再让上方工单返回，覆盖两块内容分别加载时的焦点定位。
  let releaseOrders!: () => void
  const ordersReady = new Promise<void>((resolve) => { releaseOrders = resolve })
  await page.route('**/api/v1/system/data-quality/repair-orders**', async (route) => {
    await ordersReady
    const orders = Array.from({ length: 8 }, (_, i) => ({
      id: 9108 - i,
      issueId: 2 + i,
      scanId: 3 + i,
      targetArchiveId: 2,
      status: 'PROPOSED',
      proposedBy: 11,
      approvedBy: null,
    }))
    await route.fulfill({ json: { code: 200, data: { enabled: false, actorId: 12, orders } } })
  })
  const base = '/api/v1/system/data-quality/case-reviews'
  const reviews = ['102', '101'].map(id => ({
    id,
    entityType: 'mr_scan',
    entityId: id,
    checkCode: 'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED',
    issueId: id,
    runId: '7',
    status: 'CONFIRMED',
    revision: 1,
    actorId: '11',
    updatedAt: '2026-12-01T00:00:00Z',
  }))
  const reads: string[] = []
  await page.route(`**${base}**`, async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    expect(request.method()).toBe('GET')
    const path = url.pathname.replace(/^\/proxy(?=\/api\/)/, '')
    if (path === base) {
      await route.fulfill({ json: { code: 200, data: { enabled: false, reviews } } })
      return
    }
    const row = reviews.find(item => path === `${base}/${item.id}/events`)
    if (!row) { throw new Error('查阅历史触发了意外请求') }
    expect(url.searchParams.get('before')).toBe('0')
    reads.push(row.id)
    const event = { revision: 1, issueId: row.issueId, runId: '7', status: 'CONFIRMED', reason: 'CONFIRMED_EVIDENCE', actorId: '11', occurredAt: row.updatedAt }
    await route.fulfill({ json: { code: 200, data: [event] } })
  })

  await page.goto('/data-relations')
  // 模拟没有浏览器自动滚动锚定的终端，核验工作台自己的键盘定位。
  await page.addStyleTag({ content: 'html { overflow-anchor: none }' })
  await page.getByRole('tab', { name: '修复工单', exact: true }).click()
  const panel = page.locator('.mrr-section-card').filter({ has: page.getByRole('heading', { name: '异常人工决策', exact: true }) })
  const rows = panel.locator('.el-table__row')
  const heading = panel.getByRole('heading', { name: /^案件 #/ })
  await expect(rows).toHaveCount(2)
  await rows.nth(1).getByRole('button', { name: '查看决策历史' }).press('Enter')
  await expect(heading).toContainText('案件 #101')
  await expect(heading).toBeFocused()
  await expect(heading).toBeInViewport()
  releaseOrders()
  await expect(page.getByRole('cell', { name: '9101', exact: true }).first()).toBeVisible()
  await expect(heading).toBeFocused()
  await expect(heading).toBeInViewport()
  await expect(panel.getByText(/样本 #101 · 操作者 #11/)).toBeVisible()
  await page.keyboard.press('Tab')
  await expect(panel.getByRole('button', { name: '逐记录只读复验' })).toBeFocused()

  await page.setViewportSize({ width: 390, height: 844 })
  const more = rows.first().getByRole('button', { name: '更多操作' })
  const historyItem = page.getByRole('menuitem', { name: '查看决策历史' })
  await more.press('Enter')
  await expect(historyItem).toBeVisible()
  await expect(historyItem).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(historyItem).toBeHidden()
  await expect(more).toBeFocused()
  await expect(heading).toContainText('案件 #101')
  expect(reads).toEqual(['101'])

  await page.keyboard.press('Enter')
  // 不能用 locator.press 强制聚焦仍在退场的旧菜单项。
  await expect(more).toHaveAttribute('aria-expanded', 'true')
  await expect(historyItem).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(historyItem).toBeHidden()
  await expect(more).toHaveAttribute('aria-expanded', 'false')
  await expect(heading).toHaveText(/案件 #102/)
  await expect(heading).toBeFocused()
  await expect(panel.getByText(/样本 #102 · 操作者 #11/)).toBeVisible()
  await expect(panel.getByText(/样本 #101 · 操作者 #11/)).toHaveCount(0)
  await page.keyboard.press('Tab')
  await expect(panel.getByRole('button', { name: '逐记录只读复验' })).toBeFocused()

  await rows.nth(1).getByText('101', { exact: true }).first().click()
  await expect(panel.getByText(/样本 #101 · 操作者 #11/)).toBeVisible()
  expect(reads).toEqual(['101', '102', '101'])
})

test('异常人工决策明确确认并保留独立历史，不改变修复工单', async ({ page }) => {
  const issue = { id: 2, check_code: 'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED', check_name: '合成缺失关联', severity: 'WARNING', entity_type: 'mr_scan', entity_id: '3', detail: '合成样本' }
  let review: Record<string, unknown> | null = null
  const changes: string[] = []
  await page.route('**/api/v1/system/data-quality/issues?*', route => route.fulfill({ json: { code: 200, data: [issue] } }))
  await page.route('**/api/v1/system/data-quality/issues/2/repair-preview', route => route.fulfill({ json: { code: 200, data: {
    issue,
    currentEntity: { entityId: '3', archiveId: null },
    candidateArchives: [],
    suggestedAction: 'LINK_ARCHIVE_ID',
    deterministic: false,
    readOnly: true,
    canApply: false,
    reason: '合成预览',
  } } }))
  await page.route('**/api/v1/system/data-quality/case-reviews/issue/2**', (route) => {
    if (route.request().method() === 'POST') {
      const params = new URL(route.request().url()).searchParams
      changes.push(params.get('action')!)
      expect(params.get('expectedRevision')).toBe('0')
      review = { id: '1', entityType: 'mr_scan', entityId: '3', checkCode: issue.check_code, issueId: '2', runId: '1', status: 'CONFIRMED', revision: 1, actorId: '12', updatedAt: '2026-11-25T00:00:00Z' }
      return route.fulfill({ json: { code: 200, data: review } })
    }
    return route.fulfill({ json: { code: 200, data: { enabled: true, latest: true, reviewedThisSample: !!review, review, events: review ? [{ revision: 1, issueId: '2', runId: '1', status: 'CONFIRMED', reason: 'CONFIRMED_EVIDENCE', actorId: '12', occurredAt: '2026-11-25T00:00:00Z' }] : [] } } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '检查与异常' }).click()
  await page.getByRole('row').filter({ hasText: '合成缺失关联' }).getByRole('button', { name: '修复预览' }).click()
  await expect(page.getByText('本次样本尚未记录决策', { exact: false })).toBeVisible()
  await page.getByRole('button', { name: '确认异常', exact: true }).click()
  const drawer = page.getByRole('dialog', { name: '只读修复预览', exact: true })
  const confirm = page.getByRole('dialog', { name: '确认异常', exact: true })
  await expect(confirm.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await confirm.evaluate(el => Number(getComputedStyle(el.closest('.el-overlay')!).zIndex))).toBeGreaterThan(await drawer.evaluate(el => Number(getComputedStyle(el.closest('.el-overlay')!).zIndex)))
  await confirm.getByRole('button', { name: '取消', exact: true }).click()
  await expect(confirm).toBeHidden()
  await expect(drawer).toBeVisible()
  await expect(page.locator('body')).toHaveClass(/el-popup-parent--hidden/)
  expect(changes).toEqual([])
  await page.getByRole('button', { name: '确认异常', exact: true }).click()
  await page.getByRole('dialog', { name: '确认异常', exact: true }).getByRole('button', { name: '确定', exact: true }).click()
  await expect(page.getByText('本次样本已有决策', { exact: false })).toBeVisible()
  await expect(page.getByText('已确认样本 · 样本 #2 · 操作者 #12 · v1', { exact: true })).toBeVisible()
  expect(changes).toEqual(['CONFIRM'])
  await page.route('**/api/v1/system/data-quality/case-reviews/1/recheck', route => route.fulfill({ json: { code: 200, data: { caseId: '1', revision: 1, status: 'LINK_PRESENT_VERIFIED', observedAt: '2026-11-25T00:00:00Z' } } }))
  await page.getByRole('button', { name: '逐记录只读复验' }).click()
  await expect(page.getByRole('status').filter({ hasText: '当前唯一关联已核对' })).toBeVisible()
  await expect(page.getByText('不关闭案件，不代表其他异常已解决', { exact: false })).toBeVisible()
  await page.route('**/api/v1/system/data-quality/case-reviews/1/recheck', route => route.fulfill({ status: 403, json: { code: 403, message: '合成访问拒绝' } }))
  await page.getByRole('button', { name: '逐记录只读复验' }).click()
  await expect(page.getByText('决策读取或保存失败，请刷新核对实际状态', { exact: true })).toBeVisible()
  await expect(page.getByText('已确认样本 · 样本 #2 · 操作者 #12 · v1', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '逐记录只读复验' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '确认异常', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '刷新决策' }).click()
  await expect(page.getByText('已确认样本 · 样本 #2 · 操作者 #12 · v1', { exact: true })).toBeVisible()
  expect(changes).toEqual(['CONFIRM'])
})

test('真实深色主题独立工作台与原图查看器在桌面和窄屏内可用', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { colorScheme: 'dark', enableMotion: false, pageTitleStyle: 'card' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.setViewportSize({ width: 1440, height: 1000 })
  await page.goto('/archive-workbench')
  await expect.poll(() => page.locator('html').evaluate(element => element.classList.contains('dark'))).toBe(true)
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  await page.getByRole('group', { name: '有效影像列表' }).getByRole('button').first().click()
  const controls = page.getByRole('group', { name: '原图显示控制' })
  await expect(controls.getByRole('button', { name: '放大', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '识别文字', exact: true }).click()
  await expect(page.getByRole('region', { name: '影像文字识别' })).toBeVisible()
  const ocr = page.getByRole('region', { name: '影像文字识别' })
  await expect(ocr.getByText('正在读取', { exact: true })).toHaveCount(0)
  await expect.poll(() => ocr.getByRole('textbox').evaluate(el => el.getBoundingClientRect().height)).toBeLessThanOrEqual(440)
  await page.screenshot({ path: test.info().outputPath('archive-workspace-dark-desktop.png'), fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(() => page.locator('.archive-stack--workspace').evaluate(element => element.scrollWidth <= element.clientWidth + 2)).toBe(true)
  await expect(controls.getByRole('button', { name: '放大', exact: true })).toBeEnabled()
  await controls.getByRole('button', { name: '放大', exact: true }).click()
  await controls.getByRole('button', { name: '旋转 90°' }).click()
  await expect(page.getByAltText('待核对影像')).toHaveAttribute('style', /rotate\(90deg\)/)
  await page.screenshot({ path: test.info().outputPath('archive-workspace-dark-mobile.png'), fullPage: true })
})

test('异常样本按规则和级别筛选，明确区分无匹配与无样本', async ({ page }, testInfo) => {
  const issues = [
    { id: 1, check_code: 'DEMO_A', check_name: '合成规则甲', severity: 'WARNING', entity_type: 'mr_scan', entity_id: '1', detail: '合成样本甲' },
    { id: 2, check_code: 'DEMO_B', check_name: '合成规则乙', severity: 'CRITICAL', entity_type: 'mr_scan', entity_id: '2', detail: '合成样本乙' },
  ]
  let writes = 0
  await page.route('**/api/v1/system/data-quality/issues?*', route => route.fulfill({ json: { code: 200, data: issues } }))
  page.on('request', (request) => {
    if (request.url().includes('/system/data-quality/') && request.method() === 'POST') {
      writes++
    }
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '检查与异常' }).click()
  const count = page.locator('.issue-sample-count')
  await expect(count).toHaveText('匹配 2 / 已加载 2 个样本')
  await page.locator('.issue-rule-select').click()
  await page.getByRole('option', { name: '合成规则甲' }).click()
  await expect(count).toHaveText('匹配 1 / 已加载 2 个样本')
  await page.locator('.el-select').filter({ has: page.getByRole('combobox', { name: '异常级别筛选' }) }).click()
  await page.getByRole('option', { name: '严重', exact: true }).click()
  await expect(count).toHaveText('匹配 0 / 已加载 2 个样本')
  await page.locator('.el-select').filter({ has: page.getByRole('combobox', { name: '异常级别筛选' }) }).click()
  await page.getByRole('option', { name: '警告', exact: true }).click()
  await expect(count).toHaveText('匹配 1 / 已加载 2 个样本')
  await page.getByRole('textbox', { name: '异常关键字筛选' }).fill('无匹配')
  await expect(count).toHaveText('匹配 0 / 已加载 2 个样本')
  await expect(page.getByText('没有符合筛选条件的样本', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '重置异常样本筛选' }).click()
  await expect(count).toHaveText('匹配 2 / 已加载 2 个样本')
  expect(writes).toBe(0)
  await count.scrollIntoViewIfNeeded()
  await page.screenshot({ path: testInfo.outputPath('quality-samples.png'), animations: 'disabled' })
})

test('规则直接定位样本，失败时明确保留旧结果并可重试', async ({ page }, testInfo) => {
  let failed = false
  await page.route('**/api/v1/system/data-quality/summary', route => route.fulfill({ json: { code: 200, data: {
    running: false,
    latestRun: { id: 1, status: 'SUCCESS' },
    checks: [{ checkCode: 'A', checkName: '规则甲', severity: 'WARNING', issueCount: 20, sampledCount: 1 }, { checkCode: 'B', checkName: '规则乙', severity: 'CRITICAL', issueCount: 7, sampledCount: 0 }],
  } } }))
  await page.route('**/api/v1/system/data-quality/issues?*', route => failed
    ? route.fulfill({ status: 503, json: { code: 503, message: '合成失败' } })
    : route.fulfill({ json: { code: 200, data: [{ id: 1, check_code: 'A', check_name: '规则甲', severity: 'WARNING', entity_type: 'mr_scan', entity_id: '1' }] } }))
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '检查与异常' }).click()
  const region = page.getByRole('region', { name: '异常样本检查区' })
  await page.getByRole('button', { name: '查看规则 规则乙 的样本' }).click()
  await expect(region).toBeFocused()
  await expect(region.getByRole('status')).toContainText('匹配 0 / 已加载 1')
  await page.getByRole('button', { name: '查看规则 规则甲 的样本' }).click()
  await expect(region.getByRole('status')).toContainText('匹配 1 / 已加载 1')
  failed = true
  await region.getByRole('button', { name: '刷新样本' }).click()
  await expect(page.getByText('异常样本刷新失败，以下为上次成功读取的结果')).toBeVisible()
  await expect(region.getByRole('status')).toContainText('匹配 1 / 已加载 1')
  failed = false
  await region.getByRole('button', { name: '刷新样本' }).click()
  await expect(page.getByText('异常样本刷新失败，以下为上次成功读取的结果')).toHaveCount(0)
  await region.screenshot({ path: testInfo.outputPath('sample-drilldown.png'), animations: 'disabled' })
})

test('异常样本首次读取失败不可显示为无异常，成功空结果可恢复', async ({ page }) => {
  let failed = true
  await page.route('**/api/v1/system/data-quality/summary', route => route.fulfill({ json: { code: 200, data: { running: false, latestRun: { id: 1, status: 'SUCCESS' }, checks: [] } } }))
  await page.route('**/api/v1/system/data-quality/issues?*', route => failed
    ? route.fulfill({ status: 400, json: { code: 400, message: '合成失败' } })
    : route.fulfill({ json: { code: 200, data: [] } }))
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '检查与异常' }).click()
  const region = page.getByRole('region', { name: '异常样本检查区' })
  await expect(page.getByText('异常样本读取失败，不能判断当前是否存在异常')).toBeVisible()
  await expect(region.getByRole('status')).toHaveText('尚未取得样本')
  await expect(region.getByText('当前批次未取得异常样本', { exact: true })).toHaveCount(0)
  await expect(page.getByText('规则结果尚未取得', { exact: true })).toBeVisible()
  failed = false
  await region.getByRole('button', { name: '刷新样本' }).click()
  await expect(region.getByRole('status')).toHaveText('匹配 0 / 已加载 0 个样本')
  await expect(region.getByText('当前批次未取得异常样本', { exact: true })).toBeVisible()
})

test('异常样本并发刷新普通失败后访问拒绝必须清除已加载证据', async ({ page }) => {
  let denied = false
  const sample = { id: 51, check_code: 'SYNTHETIC', check_name: '合成独立规则', severity: 'WARNING', entity_type: 'mr_scan', entity_id: '51' }
  await page.route('**/api/v1/system/data-quality/summary', route => denied
    ? route.fulfill({ status: 400, json: { code: 400, message: '合成普通失败' } })
    : route.fulfill({ json: { code: 200, data: { running: false, latestRun: { id: 1, status: 'SUCCESS' }, checks: [{ checkCode: 'SYNTHETIC', checkName: '合成独立规则', severity: 'WARNING', issueCount: 1 }] } } }))
  await page.route('**/api/v1/system/data-quality/issues?*', async (route) => {
    if (denied) {
      // 故意延后拒绝，复现普通错误先到达的并发顺序。
      await new Promise(resolve => setTimeout(resolve, 600))
      await route.fulfill({ status: 403, json: { code: 403, message: '合成访问拒绝' } })
    }
    else {
      await route.fulfill({ json: { code: 200, data: [sample] } })
    }
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '检查与异常' }).click()
  const region = page.getByRole('region', { name: '异常样本检查区' })
  await expect(region.getByRole('status')).toHaveText('匹配 1 / 已加载 1 个样本')
  await page.getByRole('button', { name: '查看规则 合成独立规则 的样本' }).click()
  denied = true
  await region.getByRole('button', { name: '刷新样本' }).click()
  await expect(region.getByRole('status')).toHaveText('尚未取得样本')
  await expect(region.getByText('合成独立规则', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '查看规则 合成独立规则 的样本' })).toHaveCount(0)
  await expect(page.getByText('异常样本刷新失败，以下为上次成功读取的结果')).toHaveCount(0)
  denied = false
  await region.getByRole('button', { name: '刷新样本' }).click()
  await expect(region.getByRole('status')).toHaveText('匹配 1 / 已加载 1 个样本')
})

test('普查工单只读追溯绑定来源，不将最新复核作为原审批证据', async ({ page }) => {
  let writes = 0
  const order = { id: 901, issueId: null, scanId: 4, entityType: 'mr_scan', entityId: '4', censusJobId: '9007199254740993', censusReviewEventId: '9007199254740995', targetArchiveId: 2, status: 'VERIFIED', proposedBy: 11, approvedBy: 12 }
  await page.route('**/api/v1/system/data-quality/repair-orders**', async (route) => {
    if (route.request().method() === 'POST') { writes++ }
    const data = new URL(route.request().url()).pathname.endsWith('/events') ? [] : { enabled: false, actorId: 12, orders: [order] }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.route('**/api/v1/system/data-relations/census/reviews/SCAN/9007199254740993/4*', async (route) => {
    if (route.request().method() === 'POST') { writes++ }
    await route.fulfill({ json: { code: 200, data: { writable: true, reviewable: true, status: 'OPEN', revision: 3, events: [], nextBefore: null } } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '修复工单', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await pane.getByRole('button', { name: '审计', exact: true }).click()
  const origin = pane.getByRole('region', { name: '普查工单来源' })
  await expect(origin).toContainText('9007199254740995')
  await origin.getByRole('button', { name: '查看历史观测' }).click()
  const dialog = page.getByRole('dialog', { name: '工单历史来源' })
  await expect(dialog).toContainText('不证明已定位到绑定事件')
  await expect(dialog).toContainText('版本 3')
  await expect(dialog.getByRole('button', { name: '确认历史异常' })).toHaveCount(0)
  await expect(dialog.getByRole('button', { name: '暂缓处理' })).toHaveCount(0)
  await dialog.getByRole('button', { name: '关闭', exact: true }).last().click()
  await expect(dialog).toBeHidden()
  expect(writes).toBe(0)
})

test('换到第二张工单后第一张审计迟到的 403 仍撤下列表和写入操作', async ({ page }) => {
  const orders = [902, 901].map(id => ({ id, issueId: id, scanId: id, targetArchiveId: 2, status: 'PROPOSED', proposedBy: 11, approvedBy: null }))
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  const root = '**/api/v1/system/data-quality/repair-orders'
  await page.route(`${root}**`, async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/902/events')) {
      await gate
      return route.fulfill({ status: 403, json: { code: 403, message: 'synthetic denial' } })
    }
    const data = path.endsWith('/901/events')
      ? [{ id: 17, orderId: 901, actorId: 11, action: 'PROPOSED', beforeArchiveId: null, afterArchiveId: null, createdAt: '2026-12-25T09:00:00Z' }]
      : { enabled: true, actorId: 12, orders }
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '修复工单', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  const audit = pane.getByRole('button', { name: '审计', exact: true })
  try {
    await expect(audit).toHaveCount(2)
    await Promise.all([page.waitForRequest(req => new URL(req.url()).pathname.endsWith('/902/events')), audit.first().click()])
    await audit.last().click()
    await expect(pane.getByRole('region', { name: '工单事务审计' })).toContainText('事件 #17')
    await expect(pane.getByRole('button', { name: '审批通过', exact: true }).last()).toBeEnabled()
  }
  finally { release() }
  await expect(pane).toContainText('工单读取或操作失败')
  await expect(audit).toHaveCount(0)
  await expect(pane.getByRole('button', { name: '审批通过', exact: true })).toHaveCount(0)
  await expect(pane.getByRole('region', { name: '工单事务审计' })).toHaveCount(0)
})
