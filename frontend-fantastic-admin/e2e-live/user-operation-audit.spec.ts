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
