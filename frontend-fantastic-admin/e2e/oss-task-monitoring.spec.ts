import { expect, test } from '@playwright/test'

const active = { id: 99, status: 'running', mode: 'pilot', totalCount: 10, processedCount: 1, failedCount: 0, rate: 10 }
test.beforeEach(async ({ page }) => {
  await page.route(/\/api\/v1\/oss\/migration\/readiness(?:\?|$)/, route => route.fulfill({ json: { code: 200, data: { ready: false, ossConfigured: true, sourcePathConfigured: true, sourcePathReadable: true, noActiveJob: false, pendingCount: 0, sampleSize: 0, sampleReadableCount: 0, sampleMissingCount: 0, sampleInvalidCount: 0, activeJob: active, warnings: [] } } }))
  await page.route(/\/api\/v1\/oss\/migration\/jobs\/99$/, route => route.fulfill({ json: { code: 200, data: active } }))
})

test('查看历史页不清除活动任务，历史失败可重试', async ({ page }) => {
  let fail = true
  await page.route(/\/api\/v1\/oss\/migration\/jobs(?:\?|$)/, async (route) => {
    const current = Number(new URL(route.request().url()).searchParams.get('page') || 1)
    if (current === 2 && fail) {
      fail = false
      await route.fulfill({ status: 503, json: { code: 503, message: '合成故障' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: { list: [{ id: current, mode: 'pilot', status: 'completed' }], total: 20 } } })
  })
  await page.goto('/oss-migration')
  const history = page.locator('.el-card').filter({ has: page.getByText('迁移任务历史', { exact: true }) })
  await expect(page.locator('.current-job-card')).toContainText('当前任务 #99')
  await history.locator('.btn-next').click()
  await expect(history).toContainText('任务历史读取失败，当前仍显示上次成功读取的第 1 页')
  await expect(page.locator('.current-job-card')).toContainText('当前任务 #99')
  await history.getByRole('button', { name: '刷新任务' }).click()
  const row = history.locator('.el-table__body .el-table__row').first()
  await expect(row.locator('td.mrr-table-sequence')).toHaveText('11')
  await expect(row.getByRole('cell', { name: '2', exact: true })).toBeVisible()
  await expect(history).not.toContainText('任务历史读取失败')
  await expect(page.locator('.current-job-card')).toContainText('当前任务 #99')
})

test('详情失败不冒充完整信息，可重新加载', async ({ page }) => {
  let fail = true
  let detailRequests = 0
  await page.route(/\/api\/v1\/oss\/migration\/jobs(?:\?|$)/, route => route.fulfill({ json: { code: 200, data: { list: [{ id: 1, status: 'completed', mode: 'pilot' }], total: 1 } } }))
  await page.route(/\/api\/v1\/oss\/migration\/jobs\/1$/, async (route) => {
    detailRequests++
    if (fail) { fail = false; await route.fulfill({ status: 503, json: { code: 503 } }) }
    else { await route.fulfill({ json: { code: 200, data: { id: 1, status: 'completed', totalCount: 123, processedCount: 100 } } }) }
  })
  await page.goto('/oss-migration')
  const history = page.locator('.el-card').filter({ has: page.getByText('迁移任务历史', { exact: true }) })
  await history.getByRole('button', { name: '查看任务详情', exact: true }).click()
  const drawer = page.getByRole('dialog', { name: '迁移任务详情' })
  await expect(drawer).toHaveClass(/mrr-drawer-shell/)
  expect(await drawer.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(drawer.locator('.el-drawer__footer')).toHaveCount(0)
  await expect.poll(async () => Math.abs((await drawer.boundingBox())!.width - Math.min(460, page.viewportSize()!.width))).toBeLessThanOrEqual(1)
  await expect(drawer).toContainText('任务详情暂不可用')
  await expect(drawer.locator('.el-descriptions')).toHaveCount(0)
  await drawer.getByRole('button', { name: '重新加载详情' }).click()
  await expect(drawer.getByRole('cell', { name: '100 张 / 123 张', exact: true })).toBeVisible()
  await expect.poll(() => detailRequests).toBe(2)
  await expect(drawer).toContainText('当前查看任务 #1')
  await expect(drawer).not.toContainText('任务详情暂不可用')
})

test('活动任务轮询拒绝错误任务身份，刷新后恢复原任务', async ({ page }) => {
  let reads = 0
  let invalid = true
  await page.route(/\/api\/v1\/oss\/migration\/jobs\/99$/, async (route) => {
    reads++
    const data = invalid ? { ...active, id: 100, status: 'completed' } : { ...active, processedCount: 5, rate: 50 }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/oss-migration')
  const card = page.locator('.current-job-card')
  await expect(card).toContainText('当前任务 #99')
  await expect.poll(() => reads).toBeGreaterThan(0)
  await expect(card).toContainText('当前任务 #99')
  await expect(card).not.toContainText('当前任务 #100')
  invalid = false
  const before = reads
  await page.getByRole('button', { name: '刷新全部', exact: true }).click()
  await expect.poll(() => reads).toBeGreaterThan(before)
  await expect(card).toContainText('已处理 5')
  await expect(card).toContainText('当前任务 #99')
})

test('统计失败不冒充未迁移，单独重试不重派任务', async ({ page }) => {
  let fail = true
  const writes: string[] = []
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.includes('/oss/migration/') && request.method() !== 'GET') {
      writes.push(request.method())
    }
  })
  await page.route('**/api/v1/oss/migration/statistics', route => route.fulfill(fail
    ? { status: 503, json: { code: 503, message: '合成统计故障' } }
    : { json: { code: 200, data: { totalCount: 60, migratedCount: 31, pendingCount: 18 } } }))
  await page.goto('/oss-migration')
  await expect(page.locator('.current-job-card')).toContainText('当前任务 #99')
  await expect(page.getByText('当前尚未开始正式 OSS 迁移')).toHaveCount(0)
  const grid = page.getByRole('region', { name: '迁移核心指标' })
  await expect(grid).toHaveCount(0)
  fail = false
  await page.getByRole('button', { name: '重试统计' }).click()
  await expect(grid.locator('.mrr-metric-card__value')).toHaveText(['60', '31', '18', '11'])
  await expect(page.locator('.current-job-card')).toContainText('当前任务 #99')
  expect(writes).toEqual([])
})
