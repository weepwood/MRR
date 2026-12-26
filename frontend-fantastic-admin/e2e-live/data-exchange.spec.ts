import type { Page } from '@playwright/test'
import { Buffer } from 'node:buffer'
import process from 'node:process'
import { expect, test } from '@playwright/test'

const card = '000000000000073'
const csv = `bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei\r\nE2E-SYNTHETIC-0001,Synthetic Patient,${card},,,Synthetic Unit,,\r\n`
const apiPrefix = process.env.MRR_LIVE_API_PREFIX ?? '/proxy'

async function login(page: Page, account: string) {
  await page.goto('/login')
  await page.locator('#login-account').fill(account)
  await page.locator('#login-password').fill(process.env.MRR_LIVE_PASSWORD!)
  const response = page.waitForResponse(r => r.url().endsWith('/api/v1/auth/login') && r.request().method() === 'POST')
  await page.locator('button[type=submit]').click()
  const body = await (await response).json()
  expect(body.code).toBe(200)
  await expect(page).not.toHaveURL(/\/login/)
  return body.data.token as string
}

test.describe.configure({ mode: 'serial' })

test('real login, invalid file, dry run, commit and query', async ({ page, request }) => {
  const unauthorized = await request.get(`${apiPrefix}/api/v1/patients`)
  expect(unauthorized.status()).toBe(401)
  const token = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${token}` }
  await page.goto('/data-exchange?dataset=patients')
  const panel = page.locator('.dataset-card').filter({ has: page.getByRole('heading', { name: '患者数据导入', exact: true }) })
  await expect(panel).toBeVisible()
  await panel.locator('input[type=file]').setInputFiles({ name: 'invalid.csv', mimeType: 'text/csv', buffer: Buffer.from('wrong\r\nvalue\r\n') })
  const invalid = page.waitForResponse(r => r.url().includes('/data-exchange/patients/import'))
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const rejected = await (await invalid).json()
  expect(rejected.data.canImport).toBe(false)
  expect(rejected.data.errorRows).toBeGreaterThan(0)
  await expect(panel.getByRole('button', { name: '确认导入', exact: true })).toBeDisabled()
  await panel.locator('input[type=file]').setInputFiles({ name: 'synthetic.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) })
  const dryRun = page.waitForResponse(r => r.url().includes('/data-exchange/patients/import'))
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const preview = await (await dryRun).json()
  expect(preview.code, preview.message).toBe(200)
  expect(preview.data.canImport).toBe(true)
  expect(preview.data.validRows).toBe(1)
  expect(preview.data.dryRun).toBe(true)
  const before = await request.get(`${apiPrefix}/api/v1/patients?keyword=E2E-SYNTHETIC-0001`, { headers })
  expect((await before.json()).data.total).toBe(0)
  await panel.getByRole('button', { name: '确认导入', exact: true }).click()
  const commit = page.waitForResponse(r => r.url().includes('/data-exchange/patients/import'))
  await page.getByRole('button', { name: '确认写入', exact: true }).click()
  expect((await (await commit).json()).data.insertedRows).toBe(1)
  const after = await request.get(`${apiPrefix}/api/v1/patients?keyword=E2E-SYNTHETIC-0001`, { headers })
  const result = await after.json()
  expect(result.data.total).toBe(1)
  expect(result.data.list[0].bah).toBe('E2E-SYNTHETIC-0001')
})

test('导入后两条身份查询返回同一病案，档案令牌只允许原会话恢复', async ({ page, request, browser, baseURL }) => {
  const editor = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${editor}` }
  const data = { idCard: card }
  const search = `${apiPrefix}/api/v1/search`
  const patients = await (await request.post(`${search}/getBAHByID`, { headers, data })).json()
  expect(patients.code).toBe(200)
  expect(patients.data.map((row: { bah: string }) => row.bah)).toEqual(['E2E-SYNTHETIC-0001'])
  const endpoint = `${search}/archive-cases`
  const archive = await (await request.post(endpoint, { headers, data })).json()
  expect(archive.code).toBe(200)
  expect(archive.data.maskedIdCard).toBe('0000*******0073')
  expect(archive.data.cases).toHaveLength(1)
  expect(archive.data.cases[0].patientRecordId).toBe(patients.data[0].id)
  expect(archive.data.cases[0].bah).toBe(patients.data[0].bah)
  expect(JSON.stringify(archive.data.cases)).not.toContain(card)
  const params = { id: archive.data.token }
  const restored = await (await request.get(endpoint, { headers, params })).json()
  expect(restored.code).toBe(200)
  expect(restored.data.cases).toEqual(archive.data.cases)

  const other = await browser.newContext({ baseURL })
  try {
    const reader = await login(await other.newPage(), 'e2e_reader')
    const denied = await (await request.get(endpoint, {
      headers: { Authorization: `Bearer ${reader}` },
      params,
    })).json()
    expect(denied.code).toBe(403)
    expect(denied.data?.cases).toBeUndefined()
  }
  finally { await other.close() }

  // 只读账号在权限检查即被拒；另一个有查询权的会话才能验证令牌绑定。
  const second = await browser.newContext({ baseURL })
  try {
    const next = await login(await second.newPage(), 'e2e_editor')
    expect(next !== editor).toBe(true)
    const auth = { Authorization: `Bearer ${next}` }
    const fresh = await (await request.post(endpoint, { headers: auth, data })).json()
    expect(fresh.code).toBe(200)
    const denied = await (await request.get(endpoint, { headers: auth, params })).json()
    expect(denied.code).toBe(400)
    expect(denied.data?.cases).toBeUndefined()
  }
  finally { await second.close() }
})

test('real read-only account receives 403 on write', async ({ page, request }) => {
  const token = await login(page, 'e2e_reader')
  const response = await request.post(`${apiPrefix}/api/v1/data-exchange/patients/import?dryRun=false`, {
    headers: { Authorization: `Bearer ${token}` },
    multipart: { file: { name: 'denied.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) } },
  })
  expect(response.status()).toBe(403)
})
