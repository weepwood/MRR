import { Buffer } from 'node:buffer'
import process from 'node:process'
import { expect, test } from '@playwright/test'

test('真实审计账号核对登录、导入预校验与拒绝访问，不返回上传内容', async ({ page, request }) => {
  const api = `${process.env.MRR_LIVE_API_PREFIX ?? '/proxy'}/api/v1`
  const password = process.env.MRR_LIVE_PASSWORD!
  const endpoint = `${api}/logs/audit/operations`
  async function login(username: string) {
    const reply = await request.post(`${api}/auth/login`, { data: { username, password } })
    expect(reply.status()).toBe(200)
    return { Authorization: `Bearer ${(await reply.json()).data.token}` }
  }
  const viewer = await login('e2e_view')
  const denied = await request.get(endpoint, { headers: viewer })
  expect(denied.status()).toBe(403)
  const editor = await login('e2e_editor')
  const rejected = await request.post(`${api}/data-exchange/patients/import?dryRun=true`, {
    headers: editor,
    multipart: {
      file: { name: 'unshared-fixture.csv', mimeType: 'text/csv', buffer: Buffer.from('invalid\r\nprivate-test-data\r\n') },
    },
  })
  expect((await rejected.json()).data.canImport).toBe(false)
  const receipt = rejected.headers()['x-request-id']
  expect(receipt).toMatch(/^[a-f0-9]{16}$/)

  await page.goto('/login')
  await page.locator('#login-account').fill('e2e_auditor')
  await page.locator('#login-password').fill(password)
  await page.locator('button[type=submit]').click()
  await expect(page).not.toHaveURL(/\/login/)
  await page.goto('/logs')
  await page.getByRole('button', { name: '用户操作审计' }).click()
  const dialog = page.getByRole('dialog', { name: '用户操作审计' })
  await expect(dialog.locator('.summary')).toBeVisible()
  // Access logs are buffered. Poll the requested account only, never rely on test ordering.
  const filter = dialog.getByLabel('精确账号')
  let reviewId = ''
  await filter.fill('e2e_editor')
  await expect.poll(async () => {
    const response = page.waitForResponse(r => r.url().includes('/logs/audit/operations?') && r.request().method() === 'GET')
    await dialog.getByRole('button', { name: '查询', exact: true }).click()
    const result = await response
    expect(result.headers()['cache-control']).toContain('no-store')
    const payload = await result.json()
    reviewId = result.headers()['x-request-id']
    expect(payload.data.labels.RULE_PUBLISH).toBe('发布分类规则集')
    const rows = payload.data.rows
    expect(rows.every((row: { username: string }) => row.username === 'e2e_editor')).toBe(true)
    expect(JSON.stringify(payload)).not.toMatch(/unshared-fixture|private-test-data|requestBody|queryString|auditDescription/)
    return rows.some((row: { requestId: string }) => row.requestId === receipt)
  }, { intervals: [500, 1000, 2000], timeout: 20_000 }).toBe(true)
  const match = dialog.locator('.operation-row').filter({ hasText: receipt })
  await expect(match).toContainText('预校验未通过')
  await expect(match).toContainText('异常或未通过')
  await filter.fill('e2e_view')
  await dialog.getByRole('button', { name: '查询', exact: true }).click()
  const viewerRows = dialog.locator('.operation-row')
  await expect(viewerRows.filter({ hasText: denied.headers()['x-request-id'] })).toContainText('访问被拒')
  await expect(viewerRows.filter({ hasText: '登录' }).first()).toContainText('e2e_view')

  // A reviewer is also accountable. Find the very request that inspected the editor.
  expect(reviewId).toMatch(/^[a-f0-9]{16}$/)
  await filter.fill('e2e_auditor')
  await expect.poll(async () => {
    const response = page.waitForResponse(r => r.url().includes('/logs/audit/operations?') && r.request().method() === 'GET')
    await dialog.getByRole('button', { name: '查询', exact: true }).click()
    const payload = await (await response).json()
    return payload.data.rows.some((row: { requestId: string, action: string, username: string }) =>
      row.requestId === reviewId && row.action === 'OPERATION_REVIEW' && row.username === 'e2e_auditor')
  }, { intervals: [500, 1000, 2000], timeout: 20_000 }).toBe(true)
  const review = dialog.locator('.operation-row').filter({ hasText: reviewId })
  await expect(review).toContainText('查阅用户操作审计')
  await review.locator('.request-link').click()
  await expect(dialog).not.toBeVisible()
  const table = page.locator('.mrr-data-table-panel__content')
  await expect(table).toContainText(reviewId)
  await expect(table.locator('.el-table__body tbody tr')).toHaveCount(1)
})

test('真实装箱变更仅记录已提交的差异，连续拒绝可定位且不能混入账号分析', async ({ request, page }) => {
  const api = `${process.env.MRR_LIVE_API_PREFIX ?? '/proxy'}/api/v1`
  const password = process.env.MRR_LIVE_PASSWORD!
  const endpoint = `${api}/logs/audit/operations`
  async function login(username: string) {
    const reply = await request.post(`${api}/auth/login`, { data: { username, password } })
    expect(reply.status()).toBe(200)
    return { Authorization: `Bearer ${(await reply.json()).data.token}` }
  }
  const editor = await login('e2e_editor')
  const viewer = await login('e2e_view')
  const url = `${api}/archive-box-records`
  const original = { bah: '00007628', boxNo: 'PRIVATE-ORIGINAL', status: 'NORMAL' }
  const created = await request.post(url, { headers: editor, data: original })
  const id = (await created.json()).data.id
  expect(id).toBeGreaterThan(0)
  const update = { ...original, status: 'MISSING', boxNo: null, remark: 'PRIVATE-CHANGE' }
  const saved = await request.put(`${url}/${id}`, { headers: editor, data: update })
  expect(saved.status()).toBe(200)
  const receipt = saved.headers()['x-request-id']
  const repeated = await request.put(`${url}/${id}`, { headers: editor, data: update })
  expect(repeated.status()).toBe(200)
  const conflict = await request.put(`${url}/${id}`, {
    headers: editor,
    data: { ...original, originalDetails: { boxNo: original.boxNo, status: original.status } },
  })
  expect(conflict.status()).toBe(409)
  for (let i = 0; i < 3; i++) {
    expect((await request.get(endpoint, { headers: viewer })).status()).toBe(403)
  }
  const auditor = await login('e2e_auditor')
  await expect.poll(async () => {
    const reply = await request.get(endpoint, { headers: auditor, params: { username: 'e2e_editor', action: 'BOX_EDIT' } })
    expect(reply.status()).toBe(200)
    const { data } = await reply.json()
    expect(JSON.stringify(data)).not.toMatch(/PRIVATE-ORIGINAL|PRIVATE-CHANGE|00007628|DIFF1/)
    const ids = data.rows.map((r: { requestId: string }) => r.requestId)
    return [receipt, repeated.headers()['x-request-id'], conflict.headers()['x-request-id']].every(value => ids.includes(value))
  }, { timeout: 20_000 }).toBe(true)
  const reply = await request.get(endpoint, { headers: auditor, params: { username: 'e2e_editor', changesOnly: 'true' } })
  const { data } = await reply.json()
  const changed = data.rows.find((r: { requestId: string }) => r.requestId === receipt)
  expect(changed.changes).toEqual(expect.arrayContaining([
    { field: '装箱状态', before: '正常', after: '缺失' },
    { field: '实际箱号', before: '已填写（脱敏）', after: '未填写' },
  ]))
  expect(data.rows.some((r: { requestId: string }) => [repeated.headers()['x-request-id'], conflict.headers()['x-request-id']].includes(r.requestId))).toBe(false)
  const detail = await request.get(`${api}/logs/${changed.id}`, { headers: auditor })
  expect(detail.status()).toBe(200)
  const originalLog = (await detail.json()).data
  expect(originalLog.requestId).toBe(receipt)
  expect(originalLog.auditDescription).toContain('装箱状态 正常 → 缺失')
  expect(originalLog.auditDescription).not.toMatch(/DIFF1|PRIVATE-ORIGINAL|PRIVATE-CHANGE|00007628/)
  expect(data.analysis.changes).toBe(data.total)
  expect(data.alerts.items.every((a: { username: string }) => a.username === 'e2e_editor')).toBe(true)
  await expect.poll(async () => {
    const watch = await request.get(`${endpoint}/watch`, { headers: auditor })
    const stats = (await watch.json()).data
    expect(JSON.stringify(stats)).not.toContain('e2e_view')
    return stats.count
  }, { timeout: 20_000 }).toBeGreaterThan(0)

  await page.goto('/login')
  await page.locator('#login-account').fill('e2e_auditor')
  await page.locator('#login-password').fill(password)
  await page.locator('button[type=submit]').click()
  await expect(page).not.toHaveURL(/\/login/)
  await page.goto('/logs')
  await page.locator('.watch-trigger').click()
  const dialog = page.getByRole('dialog', { name: '用户操作审计' })
  await expect(dialog.locator('.alert-item').filter({ hasText: 'e2e_view' })).toContainText('连续访问被拒')
  await dialog.getByLabel('精确账号').fill('e2e_editor')
  await dialog.getByRole('button', { name: '查询', exact: true }).click()
  await dialog.getByRole('button', { name: '变更追踪' }).click()
  await expect(dialog.locator('.operation-row').filter({ hasText: receipt })).toContainText('正常 → 缺失')
  await dialog.getByRole('button', { name: '行为分析' }).click()
  await expect(dialog.locator('.activity-hour')).toHaveCount(24)
  await expect(dialog).not.toContainText('PRIVATE-CHANGE')
})
