import { expect, test } from '@playwright/test'
import { settleGeometry } from './helpers/settled-geometry'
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
  const metrics = page.getByRole('region', { name: '统计明细概览' })
  await expect(cards).toHaveCount(18)
  await expect(metrics.getByText('未知', { exact: true })).toHaveCount(2)
  const listCalls = queries.length
  await page.getByRole('button', { name: '重试加载统计概况' }).press('Enter')
  await expect(metrics).toBeFocused()
  await expect(metrics.getByText('未知', { exact: true })).toHaveCount(0)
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

test('窄屏统计明细能看全选中的类型、病案号和上架号', async ({ page }) => {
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
  for (const width of [390, 350, 320]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => type.locator('.el-select__selected-item:visible').evaluateAll(items =>
      items.some(el => el.textContent?.trim() === '住院病案' && el.scrollWidth <= el.clientWidth + 1),
    )).toBe(true)
    for (const label of ['病案号', '上架号']) {
      await expect.poll(() => page.getByRole('textbox', { name: label, exact: true })
        .evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    }
  }
  expect(errors).toEqual([])
})

test('统计明细页头无重复操作，绿色导出在高级筛选右侧，档案袋只有箭头且键盘可用', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 1366, height: 768 })
  await page.goto('/statistics-detail')
  const details = page.locator('.statistics-detail-page')
  await expect(details.getByRole('heading', { name: '统计明细' })).toBeVisible()
  await expect(details.locator('.mrr-page-header').getByRole('button')).toHaveCount(0)
  const filters = details.locator('.archive-filters')
  const csv = filters.getByRole('button', { name: '导出 CSV' })
  const advanced = filters.getByRole('button', { name: /高级筛选/ })
  await expect(csv).toBeEnabled()
  await expect(csv).toHaveClass(/el-button--success/)
  const rgb = await csv.evaluate(el => getComputedStyle(el).color.match(/\d+/g)?.map(Number))
  expect(rgb).toBeDefined()
  expect(rgb![1]).toBeGreaterThan(Math.max(rgb![0], rgb![2]))
  for (const width of [1366, 1920, 1280]) {
    await page.setViewportSize({ width, height: 768 })
    await settleGeometry(filters)
    const a = (await advanced.boundingBox())!
    const b = (await csv.boundingBox())!
    const row = (await filters.boundingBox())!
    expect(b.x).toBeGreaterThan(a.x + a.width)
    expect(Math.abs(a.y - b.y)).toBeLessThanOrEqual(1)
    expect(Math.abs(row.x + row.width - b.x - b.width)).toBeLessThanOrEqual(1)
    if (width >= 1366) {
      expect(Math.abs(row.y - b.y)).toBeLessThanOrEqual(1)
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
