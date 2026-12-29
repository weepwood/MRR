import { expect, test } from '@playwright/test'

test('检索与详情独立加载，修改条件取消旧结果且清空恢复焦点', async ({ page }) => {
  let releaseDetail!: () => void
  const gate = new Promise<void>((resolve) => { releaseDetail = resolve })
  let detailRequests = 0
  await page.route('**/api/v1/system/data-relations/archives/1', async (route) => {
    detailRequests++
    if (detailRequests === 1) { await gate }
    await route.fallback().catch(() => {})
  })
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  const candidate = page.getByRole('button', { name: '查看病案主档 1 的关系' })
  try {
    await expect(candidate).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByText('正在加载病案主档 #1 的关系…')).toBeVisible()
    await expect(page.getByRole('button', { name: '查询', exact: true })).toBeEnabled()
    await candidate.click()
    expect(detailRequests).toBe(1)
    await search.fill('26070001')
    await expect(candidate).toHaveCount(0)
    await expect(page.getByText('正在加载病案主档 #1 的关系…')).toHaveCount(0)
    await search.press('Enter')
    await expect(page.getByText('病案主档 #2', { exact: true })).toBeVisible()
  }
  finally {
    releaseDetail()
  }
  await expect(page.getByText('病案主档 #1', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '清空检索' })).toHaveCount(0)
  await expect(search).toBeVisible()
  await expect(search).toHaveValue('26070001')
  await page.getByRole('button', { name: '更换病案' }).press('Enter')
  await expect(page.getByRole('button', { name: '查看病案主档 2 的关系' })).toBeFocused()
  await search.hover()
  await page.getByRole('region', { name: '病案检索及候选' }).locator('.el-input__clear').click()
  await expect(search).toHaveValue('')
  await expect(search).toBeFocused()
  await expect(page.getByText('病案主档 #2', { exact: true })).toHaveCount(0)
  await expect(page.getByText('开始病案核对')).toBeVisible()
})

test('检索请求反馈与真实请求一致，重复 Enter 不重发且新条件可立即查询', async ({ page }) => {
  let release!: () => void
  let requests = 0
  await page.route('**/api/v1/system/data-relations/archives/search?*', async (route) => {
    const first = ++requests === 1
    if (first) { await new Promise<void>((resolve) => { release = resolve }) }
    await route.fulfill({ json: { code: 200, data: [] } }).catch(() => {})
  })
  await page.goto('/archive-workbench')
  const input = page.getByRole('textbox', { name: '病案查询值' })
  const button = page.getByRole('button', { name: '查询', exact: true })
  await input.fill('26070000')
  await button.click()
  await expect(button).toHaveAttribute('aria-busy', 'true')
  await expect.poll(() => requests).toBe(1)
  try {
    await input.press('Enter')
    await button.press('Enter')
    expect(requests).toBe(1)
    await input.fill('26070001')
    await expect(button).toHaveAttribute('aria-busy', 'false')
    await button.click()
    await expect.poll(() => requests).toBe(2)
    await expect(button).toHaveAttribute('aria-busy', 'false')
    await expect(page.getByText('当前条件未找到病案主档', { exact: true })).toBeVisible()
  }
  finally { release() }
  await expect(input).toHaveValue('26070001')
})
test('旧工作台进入统一检索栏，字段与查询按钮对齐，窄屏无横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/data-relations')
  await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('病案核对').click()
  const filter = page.locator('.archive-search-filter')
  await expect(filter).toBeVisible()
  await expect.poll(() => filter.evaluate((el) => {
    const boxes = [...el.querySelectorAll('.el-select__wrapper, .el-input__wrapper, .mrr-filter-bar__actions > .el-button')].map(node => node.getBoundingClientRect())
    return boxes.length === 3 && boxes.every(b => Math.abs(b.top - boxes[0]!.top) <= 1 && Math.abs(b.height - boxes[0]!.height) <= 1)
      && boxes[0]!.right <= boxes[1]!.left && boxes[1]!.right <= boxes[2]!.left
  })).toBe(true)
  await page.setViewportSize({ width: 375, height: 900 })
  await expect.poll(() => filter.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await expect.poll(() => filter.evaluate((el) => {
    const fields = [...el.querySelectorAll('.el-select__wrapper, .el-input__wrapper, .mrr-filter-bar__actions > .el-button')]
    return fields.length === 3 && fields.every(field => Math.abs(field.getBoundingClientRect().width - el.clientWidth) <= 1)
  })).toBe(true)
  await expect(page.getByRole('textbox', { name: '病案查询值' })).toBeVisible()
  await expect(page.getByRole('button', { name: '查询', exact: true })).toBeVisible()
})

test('仅有系统读取权打开旧病案核对链接不请求单案，转到关系总览不能发起检查', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: { code: 200, data: { id: 95, roleCode: 'READER', username: 'synthetic', status: 'active', permissions: ['system:read'] } },
  }))
  const requests: string[] = []
  page.on('request', req => requests.push(new URL(req.url()).pathname))
  await page.goto('/archive-workbench')
  await expect(page.getByText('病案核对需要病案读取权限')).toBeVisible()
  await expect(page.getByRole('textbox', { name: '病案查询值' })).toHaveCount(0)
  expect(requests.some(path => path.includes('/system/data-relations/') || path.includes('/system/data-quality/'))).toBe(false)
  await page.getByRole('link', { name: '查看关系总览' }).click()
  await expect(page.getByRole('tab', { name: '关联覆盖' })).toBeVisible()
  await expect(page.getByRole('button', { name: '执行检查' })).toHaveCount(0)
  await expect(page.getByRole('tab', { name: '修复工单' })).toHaveCount(0)
  expect(requests.some(path => path.includes('/data-relations/archives') || path.includes('/data-quality/issues'))).toBe(false)
})

test('已核实的装箱记录可以显示实际与预期箱号', async ({ page }) => {
  const codes = { bah: '26070000', sjh: '90000001' }
  await page.route('**/api/v1/system/data-relations/archives/1', route => route.fulfill({
    json: { code: 200, data: {
      archive: { id: 1, ...codes, resolutionState: 'UNIQUE_MATCH' },
      boxes: [{ id: 21, archiveId: 1, ...codes, identityState: 'MATCH', relationMode: 'ARCHIVE_ID', boxNo: 'DEMO-BOX-001', expectedBoxNo: 'DEMO-BOX-002' }],
      statistics: [],
      scanSamples: [],
      scanSummary: {},
      comparisons: [],
      patients: [],
    } },
  }))
  await page.goto('/archive-workbench')
  await page.getByRole('button', { name: /常规核对 · 26070000/ }).click()
  await expect(page.getByText('病案主档 #1', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '病案资料', exact: true }).press('Enter')
  await page.getByRole('tab', { name: '装箱记录 (1)' }).click()
  const row = page.getByRole('row').filter({ hasText: '编号一致' }).filter({ hasText: 'ARCHIVE_ID' })
  await expect(row.getByRole('cell', { name: 'DEMO-BOX-001' })).toBeVisible()
  await expect(row.getByRole('cell', { name: 'DEMO-BOX-002' })).toBeVisible()
})

test('只读双权限的合成病案示例使用真实 Mock 链路，统计和装箱均核对 BAH + SJH', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: { code: 200, data: { id: 96, roleCode: 'READER', username: 'synthetic', status: 'active', permissions: ['system:read', 'record:read'] } },
  }))
  await page.goto('/archive-workbench')
  await expect(page.getByRole('group', { name: '合成演示病案' }).getByRole('button')).toHaveCount(3)
  await page.getByRole('button', { name: /常规核对 · 26070000/ }).click()
  await expect(page.getByText('病案主档 #1', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '病案资料', exact: true }).press('Enter')
  await expect(page.getByRole('tab', { name: '统计记录 (1)' })).toBeVisible()
  await expect(page.getByText('BAH + SJH', { exact: true }).first()).toBeVisible()
  await page.getByRole('tab', { name: '装箱记录 (1)' }).click()
  // This legacy sample has matching codes but no verified archive link.
  const unverified = page.getByRole('row').filter({ hasText: '未核实' }).filter({ hasText: 'BAH + SJH' })
  await expect(unverified).toBeVisible()
  await expect(unverified).toContainText('26070000')
  await expect(unverified).toContainText('90000001')
  await expect(unverified).not.toContainText('DEMO-BOX-')
  await expect(page.getByRole('button', { name: '修复工单' })).toHaveCount(0)
  await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('关系总览').click()
  await expect(page.getByRole('tab', { name: '关联覆盖' })).toBeVisible()
  await expect(page.getByRole('button', { name: '执行检查' })).toHaveCount(0)
  await page.goBack()
  await expect(page.getByRole('textbox', { name: '病案查询值' })).toHaveValue('')
  await expect(page.getByText('病案主档 #1', { exact: true })).toHaveCount(0)
})

test('多次住院共用检索面板，窄屏保留编号、匹配方式与键盘定位', async ({ page }) => {
  const data = Array.from({ length: 20 }, (_, index) => ({
    id: index + 1,
    bah: '26070000',
    sjh: String(90000001 + index),
    patientName: '合成登记',
    department: '合成科室',
    scanCount: index,
    matchType: 'EXACT',
  }))
  await page.route('**/api/v1/system/data-relations/archives/search?*', route => route.fulfill({ json: { code: 200, data } }))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/archive-workbench')
  const panel = page.locator('.archive-search-card')
  const search = panel.getByRole('textbox', { name: '病案查询值' })
  await expect(panel.getByText('输入编号查找病案')).toBeVisible()
  await search.fill('26070000')
  await search.press('Enter')
  await expect(panel.getByRole('status')).toContainText('20 条')
  const rows = panel.locator('.archive-candidate')
  await expect(rows).toHaveCount(20)
  await expect(panel.locator('.candidate-columns')).toBeVisible()
  await rows.last().focus()
  await expect(rows.last()).toBeInViewport()
  await expect(panel.locator('.candidate-columns')).toBeInViewport()
  for (const width of [768, 390, 320]) {
    await page.setViewportSize({ width, height: 850 })
    await expect(panel.locator('.candidate-columns')).toBeHidden()
    await expect(rows.last()).toHaveAccessibleDescription(/上架号\s*90000020.*精确匹配/)
    await expect.poll(() => rows.last().evaluate(row => row.scrollWidth <= row.clientWidth + 1)).toBe(true)
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
  }
  await search.clear()
  await expect(rows).toHaveCount(0)
  await expect(panel.getByText('输入编号查找病案')).toBeVisible()
})
