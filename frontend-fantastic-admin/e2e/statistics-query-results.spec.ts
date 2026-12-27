import type { Route } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { expectRequestAborted } from './helpers/request-abort'

const ok = (data: unknown) => ({ json: { code: 200, data } })

test('迟到查询不覆盖最新列表，导出只使用当前已加载的筛选', async ({ page, browserName }) => {
  let pending: Route | undefined
  let exportKeyword
  await page.route(/\/api\/v1\/statistics\/export\/csv(?:\?|$)/, (route) => {
    exportKeyword = new URL(route.request().url()).searchParams.get('keyword')
    return route.fulfill({ contentType: 'text/csv', body: 'case\r\nSYN-NEW\r\n' })
  })
  const payload = (marker: string) => ok({ list: [{ id: 41, bah: `SYN-${marker}`, date: '2026-11-01', pages: 2 }], total: 1, page: 1, size: 100 })
  await page.route(/\/api\/v1\/statistics(?:\?|$)/, (route) => {
    const query = new URL(route.request().url()).searchParams
    const keyword = query.get('keyword')
    if (keyword === 'OLD') {
      pending = route
      return
    }
    return route.fulfill(payload(keyword === 'NEW' ? 'NEW' : 'BASE'))
  })
  await page.goto('/statistics-archives')
  const table = page.locator('.el-table')
  await expect(table.getByText('SYN-BASE', { exact: true })).toBeVisible()
  const filter = page.getByRole('textbox', { name: '病案明细关键词' })
  await filter.fill('OLD')
  await filter.press('Enter')
  await expect.poll(() => Boolean(pending)).toBe(true)
  await expect(table.getByText('SYN-BASE', { exact: true })).toBeVisible()
  await expect(page.locator('.mrr-data-table-panel__content')).toHaveAttribute('aria-busy', 'true')
  const aborted = page.waitForEvent('requestfailed', request => request === pending!.request())
  await filter.fill('NEW')
  await filter.press('Enter')
  await expect(table.getByText('SYN-NEW', { exact: true })).toBeVisible()
  await pending!.fulfill(payload('OLD'))
  expectRequestAborted(await aborted, browserName)
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  await expect(table.getByText('SYN-NEW', { exact: true })).toBeVisible()
  await expect(table.getByText('SYN-OLD', { exact: true })).toHaveCount(0)
  await expect(filter).toHaveValue('NEW')
  await filter.fill('UNSUBMITTED')
  await expect(page.getByRole('button', { name: '导出表格', exact: true })).toBeDisabled()
  await filter.fill('NEW')
  const downloadReady = page.waitForEvent('download')
  await page.getByRole('button', { name: '导出表格', exact: true }).click()
  const download = await downloadReady
  expect(await download.failure()).toBeNull()
  expect(exportKeyword).toBe('NEW')
})

test('统计查询失败后重试会保留表头和请求的排序', async ({ page }) => {
  let failNext = false
  const sortRequests: string[] = []
  await page.route(/\/api\/v1\/statistics(?:\?|$)/, (route) => {
    const query = new URL(route.request().url()).searchParams
    sortRequests.push(`${query.get('sortBy')}:${query.get('sortOrder')}`)
    if (failNext) {
      failNext = false
      return route.fulfill({ status: 503, json: { code: 503, message: '合成查询失败' } })
    }
    const keyword = query.get('keyword')
    return route.fulfill(ok({ list: [{ id: 41, bah: keyword ? 'SYN-RETRY' : 'SYN-BASE', pages: 2 }], total: 1, page: 1, size: 100 }))
  })

  await page.goto('/statistics-archives')
  const table = page.locator('.el-table')
  await expect(table.getByText('SYN-BASE', { exact: true })).toBeVisible()
  await expect(table.getByRole('columnheader', { name: /^日期/ })).toHaveAttribute('aria-sort', 'descending')
  const header = table.getByRole('columnheader', { name: /^页数/ })
  await header.locator('.sort-caret.descending').click()
  await expect.poll(() => sortRequests.at(-1)).toBe('pages:desc')
  await expect(header).toHaveAttribute('aria-sort', 'descending')

  failNext = true
  const filter = page.getByRole('textbox', { name: '病案明细关键词' })
  await filter.fill('SYN-RETRY')
  await filter.press('Enter')
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await expect(retry).toBeVisible()
  await filter.fill('DRAFT')
  const nextQuery = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/api/v1/statistics'))
  await retry.press('Enter')
  expect(new URL((await nextQuery).url()).searchParams.get('keyword')).toBe('SYN-RETRY')
  await expect(table.getByText('SYN-RETRY', { exact: true })).toBeVisible()
  await expect(page.getByRole('region', { name: '病案明细列表' })).toBeFocused()
  await expect(filter).toHaveValue('DRAFT')
  await expect(page.getByText('筛选条件已修改，点击“查询”后生效。')).toBeVisible()
  await expect(page.getByRole('button', { name: '导出表格', exact: true })).toBeDisabled()
  expect(sortRequests.at(-1)).toBe('pages:desc')
  await expect(header).toHaveAttribute('aria-sort', 'descending')
  const beforeClear = sortRequests.length
  await header.click()
  await expect(table.getByRole('columnheader', { name: /^日期/ })).toHaveAttribute('aria-sort', 'descending')
  await expect.poll(() => sortRequests.slice(beforeClear)).toEqual(['date:desc'])
  await expect(filter).toHaveValue('DRAFT')
})

test('病案数据更改每页条数和翻页保留原结果，仍允许选择 200 条', async ({ page }) => {
  const queries: URLSearchParams[] = []
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (url.pathname.endsWith('/api/v1/statistics')) { queries.push(url.searchParams) }
  })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/statistics-archives')
  const rows = page.locator('.el-table__body tr.el-table__row')
  await expect(rows.first()).toBeVisible()
  const filter = page.getByRole('textbox', { name: '病案明细关键词' })
  await filter.fill('DRAFT')
  await page.locator('.el-pagination__sizes .el-select').click()
  await expect(page.getByRole('option', { name: /^200\s*条/ })).toBeVisible()
  await page.getByRole('option', { name: /^20\s*条/ }).click()
  await expect(rows).toHaveCount(20)
  await page.locator('.el-pagination .btn-next').click()
  await expect(page.locator('.mrr-data-table-panel__content')).not.toHaveAttribute('aria-busy', 'true')
  await expect.poll(() => queries.map(query => [query.get('page'), query.get('size'), query.has('keyword')])).toEqual([
    ['1', '100', false],
    ['1', '20', false],
    ['2', '20', false],
  ])
  await expect(rows.first().locator('td').first()).toHaveText('21')
  await expect(filter).toHaveValue('DRAFT')
})

test('病案类型失败可独立重试，不清空明细和筛选、不请求趋势', async ({ page }) => {
  let attempts = 0
  const requests: string[] = []
  page.on('request', req => requests.push(new URL(req.url()).pathname))
  await page.route('**/api/v1/statistics/type-summary', (route) => {
    if (++attempts === 1) {
      return route.fulfill({ status: 503, json: { code: 503, message: '合成类型查询失败' } })
    }
    return route.fulfill(ok([{ type: '合成病案' }]))
  })
  await page.route(/\/api\/v1\/statistics(?:\?|$)/, route => route.fulfill(ok({ list: [{ id: 41, bah: 'SYN-BASE' }], total: 1, page: 1, size: 100 })))
  await page.goto('/statistics-archives')
  const row = page.locator('.el-table').getByText('SYN-BASE', { exact: true })
  await expect(row).toBeVisible()
  const keyword = page.getByRole('textbox', { name: '病案明细关键词' })
  await keyword.fill('SYN-DRAFT')
  await page.getByRole('button', { name: '重试加载类型' }).press('Enter')
  await expect(page.getByRole('combobox', { name: '病案类型' })).toBeFocused()
  await page.locator('.search-type').click()
  await expect(page.getByRole('option', { name: '合成病案' })).toBeVisible()
  await expect(keyword).toHaveValue('SYN-DRAFT')
  await expect(row).toBeVisible()
  expect(attempts).toBe(2)
  expect(requests.some(path => path.endsWith('/api/v1/statistics/summary'))).toBe(false)
  expect(requests.filter(path => path.endsWith('/api/v1/statistics'))).toHaveLength(1)
  expect(requests.some(path => path.endsWith('/api/v1/statistics/date-summary'))).toBe(false)
})
