import { expect, test } from '@playwright/test'
import { prepareVisualPage } from './helpers/ui-page-review'

const ok = (data: unknown) => ({ json: { code: 200, data } })

test('患者表格重试和翻页沿用原请求体，保留草稿，重新查询后可重置', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 390, height: 844 })
  const queries: { keyword?: string, page: number, size: number }[] = []
  let failOnce = true
  await page.route('**/api/v1/patients/query**', (route) => {
    const request = route.request()
    expect(request.method()).toBe('POST')
    expect(new URL(request.url()).search).toBe('')
    const query = request.postDataJSON()
    queries.push(query)
    if (failOnce && query.keyword) {
      failOnce = false
      return route.fulfill({ status: 503, json: { code: 503, message: '合成列表读取失败' } })
    }
    const empty = query.keyword === 'DRAFT'
    return route.fulfill(ok({
      list: empty ? [] : [{ id: query.page, bah: query.page === 1 ? '00004217' : '00004218' }],
      total: empty ? 0 : 21,
      page: query.page,
      size: query.size,
    }))
  })
  await page.goto('/patients')
  const table = page.getByRole('region', { name: '患者表格', exact: true })
  const filter = table.getByRole('textbox', { name: '关键词' })
  const first = table.getByRole('link', { name: '00004217' })
  await expect(first).toBeVisible()
  await filter.fill('SUBMITTED')
  await filter.press('Enter')
  const retry = table.getByRole('button', { name: '重试', exact: true })
  await expect(retry).toBeVisible()
  await filter.fill('DRAFT')
  await retry.press('Enter')
  await expect(first).toBeVisible()
  await expect(table.getByRole('region', { name: '患者列表' })).toBeFocused()
  await expect(filter).toHaveValue('DRAFT')
  const notice = table.getByText('筛选条件已修改，点击“查询”后生效。')
  await expect(notice).toBeVisible()
  await table.locator('.el-pagination .btn-next').click()
  await expect(table.getByRole('link', { name: '00004218' })).toBeVisible()
  expect(queries).toEqual([
    { page: 1, size: 20 },
    { keyword: 'SUBMITTED', page: 1, size: 20 },
    { keyword: 'SUBMITTED', page: 1, size: 20 },
    { keyword: 'SUBMITTED', page: 2, size: 20 },
  ])
  await filter.press('Enter')
  await expect(table.getByText('没有符合查询条件的患者记录')).toBeVisible()
  await expect(table.locator('.el-pagination')).toHaveCount(0)
  await expect(notice).toHaveCount(0)
  expect(queries.at(-1)).toEqual({ keyword: 'DRAFT', page: 1, size: 20 })
  await table.getByRole('button', { name: '重置', exact: true }).click()
  await expect(first).toBeVisible()
  await expect(filter).toHaveValue('')
  expect(queries.at(-1)).toEqual({ page: 1, size: 20 })
  expect(errors).toEqual([])
})

test('患者分析缺证和分组无记录时给出对应说明，切换条件时隐藏旧分组和空分页', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'dark')
  await page.setViewportSize({ width: 350, height: 844 })
  let release!: () => void
  const waiting = new Promise<void>((resolve) => { release = resolve })
  const empty = { list: [], total: 0, page: 1, size: 10 }
  const flags: string[] = []
  await page.route('**/api/v1/patients/analytics/summary?**', route => route.fulfill(ok({
    year: 2026,
    totalRecords: 10,
    totalArchives: 10,
    yearArchives: 4,
    missingIdCardRecords: 0,
    confirmedMultiRecordGroups: 0,
    suspectedMultiRecordGroups: 1,
  })))
  await page.route('**/api/v1/patients/analytics/missing-idcard?**', route => route.fulfill(ok(empty)))
  await page.route('**/api/v1/patients/analytics/multi-record-groups?**', async (route) => {
    const flag = new URL(route.request().url()).searchParams.get('includeSuspected')
    flags.push(String(flag))
    if (flag === 'false') {
      await waiting
      return route.fulfill(ok(empty))
    }
    return route.fulfill(ok({ ...empty, total: 1, list: [{
      matchType: 'NAME_ONLY',
      confidence: 'LOW',
      patientName: '合成分组',
      recordCount: 2,
      archiveCount: 2,
      archiveNumbers: ['00004217', '00004218'],
    }] }))
  })
  await page.goto('/patients')
  await page.getByRole('radio', { name: '患者表格' }).press('ArrowRight')
  await expect(page.getByRole('radio', { name: /身份证为空记录/ })).toBeChecked()
  const missing = page.getByRole('region', { name: /身份证为空记录/ })
  await expect(missing.getByText('暂无缺少身份证号的患者记录')).toBeVisible()
  await expect(missing.locator('.el-pagination')).toHaveCount(0)
  expect(flags).toEqual([])
  await page.getByRole('radio', { name: /身份证为空记录/ }).press('ArrowRight')
  await expect(page.getByRole('radio', { name: /多病案号分组/ })).toBeChecked()
  const multi = page.getByRole('region', { name: /多病案号分组/ })
  const toggle = multi.getByRole('switch', { name: '包含仅姓名相同的疑似分组' })
  try {
    await expect(multi.getByText('合成分组')).toBeVisible()
    await expect(multi.getByRole('combobox', { name: '多病案号分组每页条数' })).toBeVisible()
    await toggle.press('Space')
    await expect.poll(() => flags).toEqual(['true', 'false'])
    await expect(multi.locator('.mrr-data-table-panel__content')).toHaveAttribute('aria-busy', 'true')
    await expect(multi.getByText('合成分组')).toHaveCount(0)
    await expect(multi.locator('.el-pagination')).toHaveCount(0)
    await expect(toggle).toBeFocused()
  }
  finally { release() }
  await expect(multi.getByText('暂无身份证号一致的多病案号分组')).toBeVisible()
  await expect(multi.locator('.el-pagination')).toHaveCount(0)
  await expect(page.getByRole('radio', { name: '多病案号分组（0）' })).toBeChecked()
  await toggle.press('Space')
  await expect(multi.getByText('合成分组')).toBeVisible()
  expect(flags).toEqual(['true', 'false', 'true'])
  expect(errors).toEqual([])
})
