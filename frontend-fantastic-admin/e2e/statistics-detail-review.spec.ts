import { expect, test } from '@playwright/test'
import { expectInputHints, settleGeometry } from './helpers/settled-geometry'
import { prepareVisualPage } from './helpers/ui-page-review'

test('统计概况单独重试，调整档案袋列数不会提交草稿，显式查询和重置才切换结果', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 390, height: 844 })
  const queries: URLSearchParams[] = []
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (url.pathname.endsWith('/api/v1/statistics')) {
      queries.push(url.searchParams)
    }
  })
  await page.route('**/api/v1/statistics/summary', route => route.fulfill({
    status: 503,
    json: { code: 503, message: '合成概况读取失败' },
  }), { times: 1 })
  await page.goto('/statistics-detail')
  const cards = page.locator('.archive-folder-card')
  const trigger = page.getByRole('button', { name: '查看统计明细概览' })
  const metrics = page.getByRole('dialog', { name: '统计明细概览' })
  await expect(cards).toHaveCount(18)
  await trigger.click()
  await expect(metrics.getByText('未知', { exact: true })).toHaveCount(3)
  await page.keyboard.press('Escape')
  await expect(metrics).toBeHidden()
  const listCalls = queries.length
  await page.getByRole('button', { name: '重试加载统计概况' }).press('Enter')
  await expect(trigger).toBeFocused()
  await trigger.press('Enter')
  await expect(metrics).toBeVisible()
  await expect(metrics.getByText('未知', { exact: true })).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(metrics).toBeHidden()
  expect(queries).toHaveLength(listCalls)

  const keyword = page.getByRole('textbox', { name: '综合筛选' })
  const notice = page.getByText('筛选条件已修改，点击“查询”后生效。')
  await keyword.fill('NOT-SUBMITTED')
  await expect(notice).toBeVisible()
  await page.setViewportSize({ width: 1680, height: 810 })
  await expect(cards).toHaveCount(20)
  expect(queries.at(-1)?.get('size')).toBe('20')
  expect(queries.every(query => !query.has('keyword'))).toBe(true)
  await expect(keyword).toHaveValue('NOT-SUBMITTED')
  await expect(page.getByRole('button', { name: '导出 CSV' })).toBeDisabled()
  await keyword.press('Enter')
  await expect(page.getByText('没有符合查询条件的统计明细')).toBeVisible()
  await expect(page.locator('.mrr-data-table-panel__pagination')).toHaveCount(0)
  expect(queries.at(-1)?.get('keyword')).toBe('NOT-SUBMITTED')
  await expect(notice).toHaveCount(0)
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(cards).toHaveCount(20)
  await expect(keyword).toHaveValue('')
  expect(queries.at(-1)?.has('keyword')).toBe(false)
  expect(errors).toEqual([])
})

test('第二页失败不会自动改查第一页，重试仍读第二页且不提交新草稿', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 390, height: 844 })
  const pages: string[] = []
  let failed = false
  await page.route(/\/api\/v1\/statistics(?:\?|$)/, (route) => {
    const params = new URL(route.request().url()).searchParams
    pages.push(params.get('page') ?? '')
    expect(params.has('keyword')).toBe(false)
    if (failed) {
      return route.fulfill({ status: 503, json: { code: 503, message: '合成翻页失败' } })
    }
    return route.fallback()
  })
  await page.goto('/statistics-detail')
  const pager = page.locator('.mrr-data-table-panel__pagination .el-pagination')
  const result = page.getByRole('region', { name: '档案查询结果' })
  await expect(result.locator('.archive-folder-card')).toHaveCount(18)
  failed = true
  await pager.locator('.btn-next').click()
  const retry = result.getByRole('button', { name: '重试', exact: true })
  await expect(retry).toBeVisible()
  await expect(pager).toHaveCount(0)
  await page.getByRole('textbox', { name: '综合筛选' }).fill('DRAFT')
  failed = false
  await retry.press('Enter')
  await expect(result.locator('.folder-tab').first()).toHaveText('#19')
  await expect(result).toBeFocused()
  await expect(pager.locator('.el-pager .is-active')).toHaveText('2')
  expect(pages).toEqual(['1', '2', '2'])
  expect(errors).toEqual([])
})

test('明细连续失败后仍可重试，用户主动移入输入框时不抢焦点', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  const list = /\/api\/v1\/statistics(?:\?|$)/
  let release!: () => void
  const pending = new Promise<void>((resolve) => { release = resolve })
  let attempts = 0
  await page.route(list, async (route) => {
    attempts++
    if (attempts <= 2) {
      return route.fulfill({ status: 503, json: { code: 503, message: '合成列表失败' } })
    }
    if (attempts === 3) { await pending }
    return route.fallback()
  })
  await page.goto('/statistics-detail')
  const result = page.getByRole('region', { name: '档案查询结果' })
  const retry = result.getByRole('button', { name: '重试', exact: true })
  const keyword = page.getByRole('textbox', { name: '综合筛选' })
  try {
    await retry.press('Enter')
    await expect.poll(() => attempts).toBe(2)
    await expect(retry).toBeFocused()
    await retry.press('Enter')
    await expect.poll(() => attempts).toBe(3)
    await keyword.fill('DRAFT')
  }
  finally { release() }
  await expect(result.locator('.archive-folder-card').first()).toBeVisible()
  await expect(keyword).toBeFocused()
  await expect(keyword).toHaveValue('DRAFT')
  expect(errors).toEqual([])
})

test('统计明细桌面和窄屏能看全选中的类型、病案号和上架号', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route('**/api/v1/statistics/summary', route => route.fulfill({
    json: { code: 200, data: { total: { totalRecords: 64, totalPages: 3004 }, uniqueBAHCount: 32, byType: [{ type: '住院病案' }] } },
  }))
  await page.goto('/statistics-detail')
  await page.locator('.archive-folder-card').first().waitFor()
  const type = page.locator('.filter-type')
  await type.click()
  await page.getByRole('option', { name: '住院病案', exact: true }).click()
  for (const label of ['病案号', '上架号']) {
    await page.getByRole('textbox', { name: label, exact: true }).fill('87654321')
  }
  for (const width of [1366, 1440, 1280, 390, 350, 320]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => type.locator('.el-select__selected-item:visible').evaluateAll(items =>
      items.some(el => el.textContent?.trim() === '住院病案' && el.scrollWidth <= el.clientWidth + 1),
    )).toBe(true)
    for (const label of ['病案号', '上架号']) {
      await page.getByRole('textbox', { name: label, exact: true }).focus()
      await expect.poll(() => page.getByRole('textbox', { name: label, exact: true })
        .evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    }
  }
  expect(errors).toEqual([])
})

test('统计明细批量查询与导出在筛选栏相邻同规格，档案袋只有箭头且键盘可用', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 1366, height: 768 })
  await page.goto('/statistics-detail')
  const details = page.locator('.statistics-detail-page')
  await expect(details.getByRole('heading', { name: '统计明细' })).toBeVisible()
  const header = details.locator('.mrr-page-header')
  await expect(header.getByRole('button')).toHaveCount(1)
  await header.getByRole('button', { name: '查看统计明细概览' }).click()
  const overview = page.getByRole('dialog', { name: '统计明细概览' })
  await expect(overview.getByRole('button', { name: '查看不同登记病案号数说明' })).toBeVisible()
  await expect(overview.getByRole('button', { name: '查看登记页数合计（全库）说明' })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(overview).toBeHidden()
  const filters = details.locator('.archive-filters')
  const batch = details.getByRole('button', { name: '批量查询', exact: true })
  const csv = filters.getByRole('button', { name: '导出 CSV' })
  const advanced = filters.getByRole('button', { name: /高级筛选/ })
  await expect(csv).toBeEnabled()
  await expect(csv).toHaveClass(/el-button--success/)
  const buttonStyle = (el: Element) => {
    const { height, fontSize, fontWeight, paddingInlineStart, paddingInlineEnd, borderRadius, columnGap } = getComputedStyle(el)
    return { height, fontSize, fontWeight, paddingInlineStart, paddingInlineEnd, borderRadius, columnGap }
  }
  expect(await batch.evaluate(buttonStyle)).toEqual(await csv.evaluate(buttonStyle))
  expect(await batch.evaluate(buttonStyle)).toEqual(await advanced.evaluate(buttonStyle))
  await expect(filters.locator('.mrr-filter-bar__business').getByRole('button')).toHaveText(['批量查询', '导出 CSV'])
  const rgb = await csv.evaluate(el => getComputedStyle(el).color.match(/\d+/g)?.map(Number))
  expect(rgb).toBeDefined()
  expect(rgb![1]).toBeGreaterThan(Math.max(rgb![0], rgb![2]))
  const sizes = [1366, 1440, 1920, 1024, 768, 390, 320, 1280].map(width => ({ width, maxWidth: '' }))
  sizes.unshift({ width: 1280, maxWidth: '950px' }, { width: 1366, maxWidth: '1030px' })
  for (const { width, maxWidth } of sizes) {
    await page.setViewportSize({ width, height: 768 })
    await filters.evaluate((bar, limit) => { bar.style.maxWidth = limit }, maxWidth)
    await settleGeometry(filters)
    const advancedBox = (await advanced.boundingBox())!
    const batchBox = (await batch.boundingBox())!
    const csvBox = (await csv.boundingBox())!
    const row = (await filters.boundingBox())!
    await expectInputHints(filters.getByRole('textbox', { name: '综合筛选' }), width)
    expect(csvBox.x).toBeGreaterThan(batchBox.x + batchBox.width)
    expect(Math.abs(batchBox.y - csvBox.y)).toBeLessThanOrEqual(1)
    if (width >= 768) {
      expect(batchBox.x).toBeGreaterThan(advancedBox.x + advancedBox.width)
      expect(Math.abs(advancedBox.y - csvBox.y)).toBeLessThanOrEqual(1)
    }
    expect(Math.abs(row.x + row.width - csvBox.x - csvBox.width)).toBeLessThanOrEqual(1)
    if (width >= 1280) {
      expect(Math.abs(row.y - csvBox.y)).toBeLessThanOrEqual(1)
      expect((await filters.locator('.filter-keyword').boundingBox())!.width).toBeLessThanOrEqual(192)
    }
  }
  const arrow = details.locator('.archive-folder-card').first().getByRole('button', { name: '查看影像', exact: true })
  await expect(arrow).toHaveText('')
  await expect(arrow.locator('.folder-action-icon')).toBeVisible()
  await expect(csv).toBeEnabled()
  const download = page.waitForEvent('download')
  await csv.click()
  expect((await download).suggestedFilename()).toMatch(/^statistics-\d+\.csv$/)
  await arrow.press('Enter')
  await expect(page).toHaveURL(/\/archive\/embed\?.*from=statistics-detail/)
  expect(errors).toEqual([])
})

test('档案列表批量查询按上架号去重，保留当前筛选并只导出匹配登记', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  const bodies: { batch: { bah?: string, sjh?: string }[] }[] = []
  page.on('request', (request) => {
    if (request.url().includes('/api/v1/statistics/batch-query')) {
      expect(request.url()).not.toContain('?')
      bodies.push(request.postDataJSON())
    }
  })
  await page.goto('/statistics-detail')
  const cards = page.locator('.archive-folder-card')
  await expect(cards.first()).toBeVisible()
  await page.getByRole('textbox', { name: '综合筛选' }).fill('26070000')
  const open = page.getByRole('button', { name: /^批量查询/ })
  await open.click()
  const dialog = page.getByRole('dialog', { name: '批量查询' })
  const codes = dialog.getByRole('textbox', { name: '查档编号' })
  await expect(codes).toBeFocused()
  await codes.fill('上架号\n90000001\n90000003\n90000001')
  await expect(dialog.getByText(/已合并 1 行重复编号/)).toBeVisible()
  await codes.press('Control+Enter')
  await expect(cards).toHaveCount(1)
  await expect(cards).toContainText(['90000001'])
  await expect(page.getByRole('button', { name: '清除批量查询' })).toContainText('批量筛选 2 项')
  await expect(page.locator('.archive-filters .mrr-filter-bar__business button')).toHaveText(['批量查询', '导出 CSV'])
  expect(bodies.at(-1)).toMatchObject({ keyword: '26070000', batch: [{ sjh: '90000001' }, { sjh: '90000003' }] })
  await expect(page.getByRole('button', { name: '导出 CSV' })).toBeEnabled()
  const response = page.waitForResponse(r => r.url().endsWith('/statistics/batch-query/export/csv'))
  await page.getByRole('button', { name: '导出 CSV' }).click()
  const csv = await (await response).text()
  expect(csv).toContain('90000001')
  expect(csv).not.toMatch(/90000002|90000003/)
  expect(bodies.at(-1)?.batch).toEqual(bodies[0].batch)
  await open.click()
  await expect(codes).toHaveValue(/90000001/)
  await codes.fill('26070000\t90000003')
  await dialog.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByText('没有符合查询条件的统计明细')).toBeVisible()
  const keyword = page.getByRole('textbox', { name: '综合筛选' })
  await keyword.fill('NOT-SUBMITTED')
  await page.getByRole('button', { name: '清除批量查询', exact: true }).click()
  await expect(cards).toHaveCount(2)
  await expect(keyword).toHaveValue('NOT-SUBMITTED')
  await expect(page.getByRole('button', { name: '导出 CSV' })).toBeDisabled()
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(cards.nth(2)).toBeVisible()
  expect(errors).toEqual([])
})

test('窄屏按多组病案号查询，翻页和切换列表沿用批次，重置后恢复', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/statistics-detail')
  const cards = page.locator('.archive-folder-card')
  await expect(cards).toHaveCount(18)
  await page.getByRole('button', { name: '批量查询', exact: true }).press('Enter')
  const dialog = page.getByRole('dialog', { name: '批量查询' })
  const codes = dialog.getByRole('textbox', { name: '查档编号' })
  await expect(codes).toBeFocused()
  await codes.fill('26070000\t90000001\n26070001\t')
  await expect(dialog.getByRole('alert')).toContainText('第 2 行')
  const submit = dialog.getByRole('button', { name: '查询', exact: true })
  await expect(submit).toBeDisabled()
  await codes.fill('')
  await dialog.getByText('病案号', { exact: true }).click()
  const batch = Array.from({ length: 10 }, (_, i) => String(26070000 + i))
  await codes.fill(batch.join('\n'))
  for (const width of [320, 390, 768, 1366, 390]) {
    await page.setViewportSize({ width, height: 844 })
    await settleGeometry(dialog)
    expect(await dialog.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    expect(await dialog.locator('.batch-input').evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  }
  await submit.click()
  const pager = page.locator('.mrr-data-table-panel__pagination .el-pagination')
  await expect(pager).toContainText('20')
  await expect(cards).toHaveCount(18)
  const next = page.waitForRequest(r => r.url().endsWith('/statistics/batch-query') && r.postDataJSON().page === 2)
  await pager.locator('.btn-next').click()
  expect((await next).postDataJSON().batch).toEqual(batch.map(bah => ({ bah })))
  await expect(cards).toHaveCount(2)
  await page.getByText('列表', { exact: true }).click()
  await expect(page.locator('.archive-list .el-table__body tr.el-table__row')).toHaveCount(2)
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(pager).toContainText('64')
  await expect(page.getByRole('button', { name: '清除批量查询' })).toHaveCount(0)
  await page.getByRole('button', { name: '批量查询', exact: true }).click()
  await expect(codes).toHaveValue('')
  expect(errors).toEqual([])
})

test('仅有上架号的统计登记沿用档案袋的上架号查询并保留原值', async ({ page }) => {
  await page.route('**/api/v1/statistics/batch-query', route => route.fulfill({
    json: { code: 200, data: { total: 1, list: [{ bah: null, sjh: '08003002', pages: 1, type: '住院病案' }] } },
  }))
  await page.goto('/statistics-detail')
  await page.locator('.archive-folder-card').first().waitFor()
  await page.getByRole('button', { name: /^批量查询/ }).click()
  const input = page.getByRole('dialog', { name: '批量查询' }).getByRole('textbox', { name: '查档编号' })
  await input.fill('08003002')
  await input.press('Control+Enter')
  const row = page.locator('.archive-folder-card').filter({ hasText: '08003002' })
  const query = page.waitForRequest(r => new URL(r.url()).pathname.endsWith('/img/search'))
  await row.getByRole('button', { name: '查看影像' }).click()
  await expect(page).toHaveURL(/\/archive\/embed\?/)
  const params = new URL((await query).url()).searchParams
  expect(params.get('sjh')).toBe('08003002')
  expect(params.has('bah')).toBe(false)
})
