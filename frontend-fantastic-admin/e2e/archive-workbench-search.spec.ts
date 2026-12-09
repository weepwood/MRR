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
test('旧工作台标注字段与查询按钮同底边，窄屏无横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '病案工作台', exact: true }).click()
  const filter = page.locator('.archive-search-filter')
  await expect(filter).toBeVisible()
  await expect.poll(() => filter.evaluate((el) => {
    const boxes = [...el.querySelectorAll('.el-select__wrapper, .el-input__wrapper, .mrr-filter-bar__actions > .el-button')].map(node => node.getBoundingClientRect())
    return boxes.length === 3 && boxes.every(b => Math.abs(b.bottom - boxes[0]!.bottom) <= 1 && Math.abs(b.height - boxes[0]!.height) <= 1)
  })).toBe(true)
  await page.setViewportSize({ width: 375, height: 900 })
  await expect.poll(() => filter.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await expect(page.getByRole('textbox', { name: '病案查询值' })).toBeVisible()
  await expect(page.getByRole('button', { name: '查询', exact: true })).toBeVisible()
})
