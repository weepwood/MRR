import { expect, test } from '@playwright/test'

test('演示数据表浏览共享记录、脱敏字段、分页与精确过滤', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/database-browse')
  await expect(page.getByRole('heading', { name: '数据表浏览', exact: true })).toBeVisible()
  await page.getByRole('combobox').click()
  await page.getByRole('option').filter({ hasText: '影像记录（合成）' }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 50 行')
  await expect(page.locator('.result-table').getByText('26****31', { exact: true }).first()).toBeVisible()
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('2')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 14 行')
  await expect(page.locator('.result-table td.mrr-table-sequence .cell').first()).toHaveText('51')
  await page.getByRole('button', { name: '上一页', exact: true }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 50 行')
  await page.getByPlaceholder('输入病案号', { exact: true }).fill('26070000')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 2 行')
  await expect(page.locator('.result-table td.mrr-table-sequence .cell')).toHaveText(['1', '2'])
  await expect(page.locator('.result-table').getByText('26****00', { exact: true })).toHaveCount(2)
  await expect(page.getByRole('button', { name: '下一页', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 50 行')

  const header = page.locator('.result-table .el-table__header-wrapper')
  const name = header.getByText('migration_status', { exact: true })
  await expect(name).toBeVisible()
  const desktopHeight = await header.evaluate(el => el.clientHeight)
  await page.setViewportSize({ width: 375, height: 900 })
  await expect(page.locator('body')).toHaveAttribute('data-mode', 'mobile')
  await expect.poll(() => header.evaluate(el => el.clientWidth < 375 && el.scrollWidth > el.clientWidth)).toBe(true)
  // 保留完整字段名和表内横滚，不能靠裁切、换行增高表头来吸收列宽变化。
  await expect.poll(() => name.evaluate(el => ({
    headerHeight: el.closest('.el-table__header-wrapper')!.clientHeight,
    fits: el.scrollWidth <= el.clientWidth && el.clientHeight <= Number.parseFloat(getComputedStyle(el).lineHeight) + 1,
  }))).toEqual({ headerHeight: desktopHeight, fits: true })
})

test('游标结果刷新期间保留上一页，首次查询使用独立骨架', async ({ page }) => {
  let release: (() => void) | undefined
  function resumeRequest() {
    if (!release) { throw new Error('没有待继续的数据库查询') }
    const resume = release
    release = undefined
    resume()
  }
  await page.route('**/api/v1/system/database/browse/tables/scan/rows**', async (route) => {
    await new Promise<void>((resolve) => { release = resolve })
    await route.fallback()
  })
  try {
    await page.goto('/database-browse')
    await page.getByRole('button', { name: '浏览影像记录（合成）' }).click()
    await expect.poll(() => Boolean(release)).toBe(true)
    await expect(page.locator('.mrr-data-table-panel__content .app-loading')).toBeVisible()
    await expect(page.locator('.result-table')).toHaveCount(0)
    resumeRequest()
    await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
    await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 50 行')

    await page.getByRole('button', { name: '下一页', exact: true }).click()
    await expect.poll(() => Boolean(release)).toBe(true)
    await expect(page.locator('.mrr-data-table-panel__content')).toHaveAttribute('aria-busy', 'true')
    await expect(page.locator('.result-table').getByText('26****31', { exact: true }).first()).toBeVisible()
    await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
    await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 50 行')
    await expect(page.getByRole('button', { name: '下一页', exact: true })).toBeDisabled()
    resumeRequest()
    await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('2')
    await expect(page.locator('.mrr-cursor-pagination__summary')).toContainText('本页 14 行')
    await expect(page.locator('.mrr-data-table-panel__content')).not.toHaveAttribute('aria-busy', 'true')
  }
  finally {
    release?.()
  }
})

test('目录条目读表结构时显示加载提示，键盘进入后能修正超额筛选', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  let resume!: () => void
  const gate = new Promise<void>((resolve) => { resume = resolve })
  const filters: string[] = []
  const fields = ['甲', '乙', '丙', '丁', '戊', '己']
  await page.route('**/api/v1/system/database/browse/tables/scan', async (route) => {
    await gate
    await route.fulfill({ json: { code: 200, data: {
      tableKey: 'scan',
      label: '影像记录（合成）',
      maxPageSize: 50,
      requireFilter: true,
      columns: fields.map((label, i) => ({ name: `f${i}`, label, type: 'TEXT', mask: 'NONE', filterable: true, allowedOps: ['EQ'] })),
    } } })
  })
  await page.route('**/api/v1/system/database/browse/tables/scan/rows**', async (route) => {
    filters.push(new URL(route.request().url()).searchParams.get('filter') ?? '')
    await route.fulfill({ json: { code: 200, data: {
      tableKey: 'scan',
      page: 1,
      size: 50,
      hasMore: false,
      rows: [],
      tookMs: 1,
      columns: fields.map((label, i) => ({ name: `f${i}`, label, type: 'TEXT' })),
    } } })
  })
  await page.goto('/database-browse')
  const open = page.getByRole('button', { name: '浏览影像记录（合成）' })
  try {
    await open.press('Enter')
    await expect(page.getByRole('status', { name: '正在加载表结构' })).toBeVisible()
    await expect(page.locator('.result-table')).toHaveCount(0)
  }
  finally { resume() }
  const input = (label: string) => page.getByRole('textbox', { name: label, exact: true })
  await expect(input('甲')).toBeFocused()
  const search = page.getByRole('button', { name: '查询', exact: true })
  await expect(search).toBeDisabled()
  for (const field of fields) { await input(field).fill('1') }
  await input('己').press('Enter')
  await expect(search).toBeDisabled()
  await expect(page.getByRole('alert').filter({ hasText: '最多使用 5 个过滤条件' })).toBeVisible()
  await input('丁').clear()
  await expect(search).toBeEnabled()
  await search.click()
  await expect(page.getByText('没有符合条件的数据', { exact: true })).toBeVisible()
  expect(filters).toEqual(['f0:EQ:1,f1:EQ:1,f2:EQ:1,f4:EQ:1,f5:EQ:1'])
  await page.getByRole('button', { name: '返回目录' }).click()
  await expect(open).toBeFocused()
})

test('目录与表结构加载失败时，键盘重试后焦点随内容恢复', async ({ page }) => {
  for (const suffix of ['', '/scan']) {
    await page.route(`**/api/v1/system/database/browse/tables${suffix}`, route => route.fulfill({
      status: 503,
      json: { code: 503, message: '合成测试：暂时无法加载' },
    }), { times: 1 })
  }
  await page.goto('/database-browse')
  const retry = page.getByRole('button', { name: '重试请求', exact: true })
  await retry.press('Enter')
  const directory = page.getByRole('region', { name: '已授权数据表' })
  await expect(directory.getByRole('button', { name: '浏览病案主数据（合成）' })).toBeFocused()
  await directory.getByRole('button', { name: '浏览影像记录（合成）' }).press('Enter')
  await expect(retry).toBeFocused()
  await retry.press('Enter')
  await expect(page.locator('.result-table')).toBeVisible()
  await expect(page.getByPlaceholder('输入病案号', { exact: true })).toBeFocused()
  await expect(retry).toHaveCount(0)
})

test('授权目录可翻到最后一张表，返回清除结果并保留目录页', async ({ page }) => {
  const data = Array.from({ length: 9 }, (_, i) => ({ label: `合成表${i}`, tableKey: i === 8 ? 'scan' : `table_${i}`, estimatedRows: 64, estimated: false }))
  await page.route('**/api/v1/system/database/browse/tables', route => route.fulfill({ json: { code: 200, data } }))
  await page.goto('/database-browse')
  const directory = page.getByRole('region', { name: '已授权数据表' })
  await directory.getByRole('button', { name: '下一页', exact: true }).click()
  const last = directory.getByRole('button', { name: '浏览合成表8' })
  await last.press('Enter')
  await expect(page.locator('.result-table')).toBeVisible()
  await page.getByRole('button', { name: '返回目录' }).click()
  await expect(last).toBeFocused()
  await expect(page.locator('.result-table')).toHaveCount(0)
  await expect(directory.getByRole('button', { name: '下一页', exact: true })).toBeDisabled()
})
