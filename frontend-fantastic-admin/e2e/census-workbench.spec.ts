import { expect, test } from '@playwright/test'

test.use({ actionTimeout: 10000 })

test('历史普查：筛选独立观测、创建任务、暂停恢复与批次推进', async ({ page }) => {
  test.setTimeout(90000)
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await expect(pane.getByRole('heading', { name: '历史数据普查' })).toBeVisible()
  await expect(pane.getByRole('heading', { name: '任务 #1', exact: true })).toBeVisible()
  await expect(pane.getByText('登记空号', { exact: true }).first()).toBeVisible()
  await pane.getByRole('combobox', { name: '矩阵状态筛选' }).focus()
  await pane.getByRole('combobox', { name: '矩阵状态筛选' }).press('Enter')
  await page.getByRole('option', { name: '待核实断号', exact: true }).click()
  await expect(pane.getByText('本页 1 条观测', { exact: true })).toBeVisible()
  await expect(pane.getByText('100001', { exact: true })).toBeVisible()
  await pane.getByRole('button', { name: '创建普查', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '创建普查任务' })
  await dialog.getByRole('textbox', { name: '起始上架号' }).fill('100010')
  await dialog.getByRole('textbox', { name: '结束上架号' }).fill('100009')
  await dialog.getByRole('button', { name: '创建', exact: true }).click()
  await expect(dialog.getByText('请输入有效的正整数区间', { exact: false })).toBeVisible()
  await dialog.getByRole('textbox', { name: '结束上架号' }).fill('100069')
  await dialog.getByRole('button', { name: '创建', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(pane.getByRole('heading', { name: '任务 #3', exact: true })).toBeVisible()
  await pane.getByRole('button', { name: '暂停', exact: true }).click()
  await expect(pane.getByRole('button', { name: '恢复', exact: true })).toBeEnabled()
  await pane.getByRole('button', { name: '恢复', exact: true }).click()
  await pane.getByRole('button', { name: '执行下一批', exact: true }).click()
  await expect(pane.getByText('50 / 60', { exact: true })).toBeVisible()
  await pane.getByRole('button', { name: '执行下一批', exact: true }).click()
  await expect(pane.getByText('60 / 60', { exact: true })).toBeVisible()
  await expect(pane.getByRole('button', { name: '执行下一批', exact: true })).toBeDisabled()
  await expect(pane.getByRole('combobox', { name: '矩阵状态筛选' })).toBeEnabled()
  await pane.getByRole('combobox', { name: '矩阵状态筛选' }).focus()
  await pane.getByRole('combobox', { name: '矩阵状态筛选' }).press('Enter')
  await page.getByRole('option', { name: '全部状态', exact: true }).click()
  await expect(pane.getByText('本页 50 条观测', { exact: true })).toBeVisible()
  await pane.getByRole('button', { name: '下一页', exact: true }).last().click()
  await expect(pane.getByText('本页 10 条观测', { exact: true })).toBeVisible()
  await expect(pane.getByText('100060', { exact: true })).toBeVisible()
  await pane.getByText('影像普查', { exact: true }).click()
  await expect(pane.getByRole('heading', { name: '任务 #2', exact: true })).toBeVisible()
  await expect(pane.getByText('错误关联', { exact: true }).first()).toBeVisible()
  await pane.getByRole('combobox', { name: '影像关联状态' }).focus()
  await pane.getByRole('combobox', { name: '影像关联状态' }).press('Enter')
  await page.getByRole('option', { name: '错误关联', exact: true }).click()
  await expect(pane.getByText('本页 1 条观测', { exact: true })).toBeVisible()
  await pane.getByRole('button', { name: '取消任务', exact: true }).click()
  const cancel = page.getByRole('dialog', { name: '取消普查任务' })
  await cancel.getByRole('button', { name: '取消', exact: true }).click()
  await expect(pane.getByRole('button', { name: '恢复', exact: true })).toBeEnabled()
  await pane.getByRole('button', { name: '取消任务', exact: true }).click()
  await cancel.getByRole('button', { name: '确定', exact: true }).click()
  await expect(pane.getByText('已取消', { exact: true })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('census-workbench.png'), fullPage: true })
})

test('影像异常归集保留无法归集组，定位仅打开候选列表', async ({ page }) => {
  test.setTimeout(90000)
  let searched = ''
  let detailRequests = 0
  await page.route('**/api/v1/system/data-relations/archives/search?*', async (route) => {
    const url = new URL(route.request().url())
    searched = url.searchParams.get('value') ?? ''
    expect(url.searchParams.get('type')).toBe('SJH')
    await route.fulfill({ json: { code: 200, data: [{ id: 1, bah: searched, sjh: null, patientName: '演示患者甲', scanCount: 2, matchType: 'IMPLICIT_SHELF' }] } })
  })
  await page.route('**/api/v1/system/data-relations/archives/1', async (route) => {
    detailRequests++
    await route.continue()
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await pane.getByText('影像普查', { exact: true }).click()
  await expect(pane.getByRole('heading', { name: '任务 #2', exact: true })).toBeVisible()
  await expect(pane.getByText('错误关联', { exact: true }).first()).toBeVisible()
  await pane.getByText('按上架号归集', { exact: true }).click()
  const unknown = pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '无法安全归集', exact: true }) })
  await expect(unknown).toBeVisible()
  await expect(unknown.getByRole('button', { name: '定位病案' })).toHaveCount(0)
  await unknown.getByRole('button', { name: '异常明细' }).click()
  await expect(pane.getByRole('heading', { name: '无法安全归集 · 异常明细' })).toBeVisible()
  const group = pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '100001', exact: true }) })
  await group.getByRole('button', { name: '异常明细' }).click()
  await expect(pane.getByRole('heading', { name: '上架号 100001 · 异常明细' })).toBeVisible()
  await expect(pane.getByText('本页 2 条异常', { exact: true })).toBeVisible()
  await group.getByRole('button', { name: '定位病案' }).click()
  await expect(page.getByRole('tab', { name: '病案工作台', exact: true })).toHaveAttribute('aria-selected', 'true')
  await expect(page.getByRole('textbox', { name: '病案查询值' })).toHaveValue('100001')
  await expect(page.getByText('低位病案号匹配', { exact: true })).toBeVisible()
  expect(searched).toBe('100001')
  expect(detailRequests).toBe(0)
})

test('历史异常复核：确认、重开、暂缓与正常空号只读', async ({ page }) => {
  test.setTimeout(90000)
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '100001 – 100006', exact: true }) }).getByRole('button', { name: '查看', exact: true }).click()
  await expect(pane.getByRole('heading', { name: '任务 #1', exact: true })).toBeVisible()
  const dialog = page.getByRole('dialog', { name: '历史异常复核' })
  // Explicit vacant number has no reviewable anomaly.
  const vacant = pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '100002', exact: true }) })
  await vacant.getByRole('button', { name: '复核', exact: true }).click()
  await expect(dialog.getByText('此观测无待复核信号', { exact: false })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '确认历史异常', exact: true })).toBeDisabled()
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  const gap = pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '100001', exact: true }) })
  await gap.getByRole('button', { name: '复核', exact: true }).click()
  await expect(dialog.getByText('暂无人工决策')).toBeVisible()
  await dialog.getByRole('button', { name: '确认历史异常', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '重新核实', exact: true })).toBeEnabled()
  await expect(dialog.getByText('已确认历史观测', { exact: true })).toHaveCount(2)
  await dialog.getByRole('button', { name: '重新核实', exact: true }).click()
  await dialog.getByRole('button', { name: '暂缓处理', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '重新核实', exact: true })).toBeEnabled()
  await expect(dialog.getByText('已暂缓', { exact: true })).toHaveCount(2)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await gap.getByRole('button', { name: '复核', exact: true }).click()
  await expect(dialog.getByText('版本 3', { exact: true })).toBeVisible()
  await expect(dialog.getByText('操作者 ID 42', { exact: false })).toHaveCount(3)
  await dialog.getByRole('button', { name: '检查当前数据', exact: true }).click()
  await expect(dialog.getByText('跨表观测状态未变化', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('columnheader', { name: '当前观测', exact: true })).toBeVisible()
  await expect(dialog.getByText('版本 3', { exact: true })).toBeVisible()
  await expect(dialog.getByText('已暂缓', { exact: true })).toHaveCount(2)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await pane.getByText('影像普查', { exact: true }).click()
  await expect(pane.getByRole('heading', { name: '任务 #2', exact: true })).toBeVisible()
  await pane.getByText('按上架号归集', { exact: true }).click()
  await pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '无法安全归集', exact: true }) }).getByRole('button', { name: '异常明细' }).click()
  await pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '3', exact: true }) }).getByRole('button', { name: '复核', exact: true }).click()
  await expect(dialog.getByText('影像 ID 3', { exact: true })).toBeVisible()
  await expect(dialog.getByText('暂无人工决策')).toBeVisible()
  await dialog.getByRole('button', { name: '检查当前数据', exact: true }).click()
  await expect(dialog.getByText('历史或当前身份依据不足', { exact: true })).toBeVisible()
  await expect(dialog.getByText('历史上架号证据不足', { exact: true })).toBeVisible()
  await expect(dialog.getByText('暂无人工决策')).toBeVisible()
  await dialog.getByRole('button', { name: '确认历史异常', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '重新核实', exact: true })).toBeEnabled()
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
})

test('复核写入拒绝时重新读取，权限失效时关闭并清除工作台', async ({ page }) => {
  test.setTimeout(90000)
  let writes = 0
  let reads = 0
  const route = '**/api/v1/system/data-relations/census/reviews/SHELF/1/100001*'
  await page.route(route, async (request) => {
    if (request.request().method() === 'POST') {
      writes++
      expect(request.request().postDataJSON()).toEqual({ expectedRevision: 0, action: 'CONFIRM' })
      await request.fulfill({ status: 409, json: { code: 409, message: '复核版本已变化，请刷新' } })
      return
    }
    reads++
    if (reads > 2) {
      await request.fulfill({ status: 403, json: { code: 403, message: '没有操作权限' } })
      return
    }
    await request.fulfill({ json: { code: 200, data: { writable: true, reviewable: true, status: reads === 1 ? 'OPEN' : 'DEFERRED', revision: reads === 1 ? 0 : 1, events: reads === 1 ? [] : [{ revision: 1, status: 'DEFERRED', actorId: '43', occurredAt: '2026-12-09T00:00:00Z' }], nextBefore: null } } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '100001 – 100006', exact: true }) }).getByRole('button', { name: '查看', exact: true }).click()
  await expect(pane.getByRole('heading', { name: '任务 #1', exact: true })).toBeVisible()
  const dialog = page.getByRole('dialog', { name: '历史异常复核' })
  const gap = pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '100001', exact: true }) })
  await gap.getByRole('button', { name: '复核', exact: true }).click()
  await dialog.getByRole('button', { name: '确认历史异常', exact: true }).click()
  await expect(dialog.getByText('复核版本已变化，请刷新')).toBeVisible()
  await expect(dialog.getByRole('button', { name: '重新核实' })).toBeEnabled()
  expect(writes).toBe(1)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await gap.getByRole('button', { name: '复核', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(pane.getByText('普查访问权限不足')).toBeVisible()
  await expect(gap).toHaveCount(0)
})

test('当前复验：关联通过仍保留历史状态，服务不可用不显示旧结果', async ({ page }) => {
  test.setTimeout(90000)
  let checks = 0
  let writes = 0
  await page.route('**/api/v1/system/data-relations/census/reviews/SCAN/2/1*', async (route) => {
    if (route.request().method() === 'POST') { writes++ }
    await route.fulfill({ json: { code: 200, data: { writable: false, reviewable: true, status: 'OPEN', revision: 0, events: [], nextBefore: null } } })
  })
  await page.route('**/api/v1/system/data-relations/census/rechecks/SCAN/2/1', async (route) => {
    checks++
    if (checks > 1) {
      await route.fulfill({ status: 503, json: { code: 503, message: '当前数据复验已关闭或系统维护中' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: { outcome: 'CURRENT_LINK_MATCH', identityComparison: 'SAME_SHELF_OBSERVED', historicalObservedAt: '2026-12-08T00:00:00Z', currentObservedAt: '2026-12-09T00:00:00Z', comparisons: [{ dimension: 'LINK', historical: 'UNLINKED', current: 'LINKED_MATCH' }] } } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await pane.getByText('影像普查', { exact: true }).click()
  await expect(pane.getByRole('heading', { name: '任务 #2', exact: true })).toBeVisible()
  await pane.getByRole('row').filter({ has: page.getByRole('cell', { name: '1', exact: true }) }).getByRole('button', { name: '复核', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '历史异常复核' })
  await expect(dialog.getByRole('button', { name: '确认历史异常' })).toBeDisabled()
  await dialog.getByRole('button', { name: '检查当前数据', exact: true }).click()
  await expect(dialog.getByText('当前关联通过规则检查', { exact: true })).toBeVisible()
  await expect(dialog.getByText('观测上架号一致（不保证完整身份）', { exact: true })).toBeVisible()
  await expect(dialog.getByText('待核实', { exact: true })).toBeVisible()
  await expect(dialog.getByText('暂无人工决策')).toBeVisible()
  await dialog.getByRole('button', { name: '检查当前数据', exact: true }).click()
  await expect(dialog.getByText('当前数据复验已关闭或系统维护中')).toBeVisible()
  await expect(dialog.getByText('当前关联通过规则检查', { exact: true })).toHaveCount(0)
  expect(writes).toBe(0)
})

test('任务详情与所选任务不匹配时禁止操作，刷新后同步本页待处理状态', async ({ page }) => {
  let wrong = true
  await page.route('**/api/v1/system/data-relations/census/jobs?*', async (route) => {
    await route.fulfill({ json: { code: 200, data: {
      rows: [{ id: '41', status: 'READY', revision: '1', processed: 0, total: 8, start_sjh: '1', end_sjh: '8', auto_run: false, consecutive_failures: 0 }],
      nextCursor: null,
    } } })
  })
  await page.route('**/api/v1/system/data-relations/census/shelf/41/matrix*', route => route.fulfill({ json: { code: 200, data: { rows: [], nextCursor: null } } }))
  await page.route('**/api/v1/system/data-relations/census/shelf/41/summary', route => route.fulfill({ json: { code: 200, data: {
    job: { id: wrong ? '42' : '41', status: wrong ? 'READY' : 'PAUSED', processed: 4, revision: '2', total: 8 },
    categories: [],
  } } }))
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await expect(pane.getByText('任务结果读取失败，不能判断是否存在异常')).toBeVisible()
  await expect(pane.getByRole('button', { name: '执行下一批' })).toBeDisabled()
  wrong = false
  await pane.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(pane.getByText('4 / 8', { exact: true })).toBeVisible()
  await expect(pane.getByRole('button', { name: '恢复', exact: true })).toBeEnabled()
  const pending = pane.getByRole('region', { name: '本页待处理任务' })
  await expect(pending.getByText('已暂停 1 项')).toBeVisible()
  await pending.getByRole('button', { name: '查看待处理任务' }).click()
  await expect(pane.getByRole('heading', { name: '任务 #41' })).toBeVisible()
})

test('任务摘要普通失败后明细拒绝仍清除普查列表', async ({ page }) => {
  await page.route('**/api/v1/system/data-relations/census/shelf/*/summary', route => route.fulfill({ status: 503, json: { code: 503 } }))
  await page.route('**/api/v1/system/data-relations/census/shelf/*/matrix*', async (route) => {
    await new Promise(resolve => setTimeout(resolve, 250))
    await route.fulfill({ status: 403, json: { code: 403 } })
  })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const pane = page.getByRole('tabpanel').filter({ visible: true })
  await expect(pane.getByText('普查访问权限不足')).toBeVisible()
  await expect(pane.getByRole('heading', { name: /任务 #/ })).toHaveCount(0)
  await expect(pane.getByRole('button', { name: '查看', exact: true })).toHaveCount(0)
})
