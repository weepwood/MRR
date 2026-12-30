import { Buffer } from 'node:buffer'
import { readFile } from 'node:fs/promises'
import process from 'node:process'
import { expect, test } from '@playwright/test'
import JSZip from 'jszip'
import { login } from './login'

const card = '000000000000073'
const csv = `bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei\r\nE2E-SYNTHETIC-0001,Synthetic Patient,${card},,,Synthetic Unit,,\r\n`
const apiPrefix = process.env.MRR_LIVE_API_PREFIX ?? '/proxy'

test.describe.configure({ mode: 'serial' })

// Reuse only the three synthetic sessions needed for the final cross-role check.
// Never persist tokens. A focused run can sign in independently without preceding tests.
const exportSessions = new Map<string, string>()
test.afterAll(() => { exportSessions.clear() })

test('real login, invalid file, dry run, commit and query', async ({ page, request }) => {
  const unauthorized = await request.get(`${apiPrefix}/api/v1/patients`)
  expect(unauthorized.status()).toBe(401)
  const token = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${token}` }
  await page.goto('/data-exchange?dataset=patients')
  const panel = page.locator('#pane-patients .dataset-card').filter({ has: page.getByRole('heading', { name: '数据导入', exact: true }) })
  await expect(panel).toBeVisible()
  await panel.locator('input[type=file]').setInputFiles({ name: 'invalid.csv', mimeType: 'text/csv', buffer: Buffer.from('wrong\r\nvalue\r\n') })
  const invalid = page.waitForResponse(r => r.url().includes('/data-exchange/patients/import'))
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const rejected = await (await invalid).json()
  expect(rejected.data.canImport).toBe(false)
  expect(rejected.data.errorRows).toBeGreaterThan(0)
  await expect(panel.getByRole('button', { name: '确认导入', exact: true })).toBeDisabled()
  const legacy = [
    'bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh',
    '10001111,Test A,,2026-01-01,9:08:01.123,,,,081000001',
    '10001112,Test B,,2026-01-01,2025-12-31 23:43,,,,81000002',
  ].join('\r\n')
  await panel.locator('input[type=file]').setInputFiles({ name: 'legacy.csv', mimeType: 'text/csv', buffer: Buffer.from(legacy) })
  const checked = page.waitForResponse(r => r.url().includes('/data-exchange/patients/import'))
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const summary = (await (await checked).json()).data
  expect(summary).toMatchObject({ canImport: true, dryRun: true, validRows: 2, insertedRows: 0 })
  expect(summary.patientWarnings).toEqual({ dateConflictRows: 1, sourceOnlyShelfRows: 1 })
  await expect(panel.getByRole('alert')).toContainText('入院日期与时间跨日 1 行 · 上架号超过 8 位 1 行（仅保留来源）')
  await panel.locator('input[type=file]').setInputFiles({ name: 'synthetic.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) })
  const dryRun = page.waitForResponse(r => r.url().includes('/data-exchange/patients/import'))
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const preview = await (await dryRun).json()
  expect(preview.code, preview.message).toBe(200)
  expect(preview.data.canImport).toBe(true)
  expect(preview.data.validRows).toBe(1)
  expect(preview.data.patientWarnings).toBeUndefined()
  await expect(panel.getByRole('alert')).toContainText('校验通过')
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

test('装箱表单与其他写入冲突时保留最新箱号及草稿，只读账号不得覆盖', async ({ page, request, browser, baseURL }) => {
  const editor = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${editor}` }
  const url = `${apiPrefix}/api/v1/archive-box-records`
  const initial = { bah: '00007621', boxNo: 'SYN-FIRST', status: 'NORMAL' }
  const created = await (await request.post(url, { headers, data: initial })).json()
  expect(created.code).toBe(200)
  expect(created.data.id).toBeGreaterThan(0)
  const target = `${url}/${created.data.id}`

  await page.goto('/archive-boxes')
  const row = page.getByRole('row').filter({ hasText: initial.boxNo })
  await row.getByRole('button', { name: '编辑装箱记录', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '编辑装箱记录' })
  const box = dialog.getByRole('textbox', { name: '实际箱号' })
  await expect(box).toHaveValue(initial.boxNo)
  await box.fill('SYN-DRAFT')
  const other = { ...initial, boxNo: 'SYN-OTHER' }
  const changed = await request.put(target, { headers, data: other })
  expect((await changed.json()).data.boxNo).toBe(other.boxNo)
  const saving = page.waitForResponse(r => r.url().endsWith(target) && r.request().method() === 'PUT')
  await dialog.getByRole('button', { name: '保存' }).click()
  const conflict = await saving
  expect(conflict.status()).toBe(409)
  expect((await conflict.json()).code).toBe(409)
  await expect(box).toHaveValue('SYN-DRAFT')

  const readerPage = await browser.newPage({ baseURL })
  try {
    const reader = await login(readerPage, 'e2e_reader')
    const denied = await request.put(target, { headers: { Authorization: `Bearer ${reader}` }, data: initial })
    expect(denied.status()).toBe(403)
  }
  finally { await readerPage.close() }
  const actual = await (await request.get(target, { headers })).json()
  expect(actual.data).toMatchObject({ ...other, id: created.data.id })
})

test('装箱旧确认不能删掉另一页已保存的修改，刷新后重新确认可删除', async ({ page, context, request }) => {
  const editor = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${editor}` }
  const url = `${apiPrefix}/api/v1/archive-box-records`
  const initial = { bah: '00741251', sjh: '00741251', boxNo: 'SYN-DELETE-A', status: 'NORMAL' }
  const created = await (await request.post(url, { headers, data: initial })).json()
  expect(created.code).toBe(200)
  const target = `${url}/${created.data.id}`
  await page.goto('/archive-boxes')
  const row = (box: string) => page.getByRole('row').filter({ hasText: box })
  await row(initial.boxNo).getByRole('button', { name: '删除装箱记录', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '删除装箱记录' })
  await expect(dialog).toContainText(initial.bah)
  const second = await context.newPage()
  await second.goto('/archive-boxes')
  await second.getByRole('row').filter({ hasText: initial.boxNo }).getByRole('button', { name: '编辑装箱记录', exact: true }).click()
  const edit = second.getByRole('dialog', { name: '编辑装箱记录' })
  await edit.getByRole('textbox', { name: '实际箱号' }).fill('SYN-DELETE-B')
  const saving = second.waitForResponse(r => r.url().endsWith(target) && r.request().method() === 'PUT')
  await edit.getByRole('button', { name: '保存' }).click()
  const newer = (await (await saving).json()).data
  expect(newer.boxNo).toBe('SYN-DELETE-B')
  await page.bringToFront()
  const confirm = async () => {
    const result = page.waitForResponse(r => r.url().endsWith(target) && r.request().method() === 'DELETE')
    await dialog.getByRole('button', { name: '删除', exact: true }).click()
    return result
  }
  const conflict = await confirm()
  expect(conflict.status()).toBe(409)
  expect((await conflict.json()).code).toBe(409)
  expect(conflict.request().headers()['x-record-version']).toBe(created.data.editVersion)
  expect((await request.delete(target, { headers })).status()).toBe(409)
  expect((await (await request.get(target, { headers })).json()).data).toMatchObject({ boxNo: newer.boxNo, editVersion: newer.editVersion })
  await row(newer.boxNo).getByRole('button', { name: '删除装箱记录', exact: true }).click()
  await expect(dialog).toContainText(newer.boxNo)
  const removed = await confirm()
  expect(removed.status()).toBe(200)
  expect((await removed.json()).code).toBe(200)
  expect(removed.request().headers()['x-record-version']).toBe(newer.editVersion)
  const refresh = second.waitForResponse(r => new URL(r.url()).pathname === url && r.request().method() === 'GET')
  await second.reload()
  const refreshed = await refresh
  expect(refreshed.status()).toBe(200)
  expect((await refreshed.json()).code).toBe(200)
  await expect(second.getByRole('button', { name: '新增', exact: true })).toBeVisible()
  await expect(second.getByRole('row').filter({ hasText: newer.boxNo })).toHaveCount(0)
})

test('导入后编辑患者时拒绝旧版本，重新查询后允许保存', async ({ page, request }) => {
  const editor = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${editor}` }
  const url = `${apiPrefix}/api/v1/patients`
  const bah = 'E2E-SYNTHETIC-0001'
  const query = async () => {
    const result = await request.post(`${url}/query`, { headers, data: { page: 1, size: 20, keyword: bah } })
    const body = await result.json()
    expect(body.data.list).toHaveLength(1)
    return body.data.list[0]
  }
  const original = await query()
  expect(original.editVersion).toMatch(/^[0-9a-f]{64}$/)
  await page.goto('/patients')
  await page.getByRole('button', { name: '编辑患者', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '编辑患者信息' })
  const department = dialog.getByRole('textbox', { name: '科室', exact: true })
  await expect(department).toHaveValue('Synthetic Unit')
  await department.fill('Draft')
  const target = `${url}/${original.id}`
  const data = { bah, name: original.name, idCard: card, department: 'Second', expectedVersion: original.editVersion }
  const changed = await request.put(target, { headers, data })
  expect((await changed.json()).data.department).toBe('Second')
  const saving = page.waitForResponse(r => r.url().endsWith(target) && r.request().method() === 'PUT')
  await dialog.getByRole('button', { name: '保存修改' }).click()
  expect((await saving).status()).toBe(409)
  await expect(department).toHaveValue('Draft')
  const current = await query()
  expect(current.department).toBe('Second')
  expect(current.editVersion).not.toBe(original.editVersion)
  const retry = await request.put(target, {
    headers,
    data: { ...data, expectedVersion: current.editVersion, department: 'Reviewed' },
  })
  expect(retry.status()).toBe(200)
  expect((await query()).department).toBe('Reviewed')
})

test('扫描批量下载验证真实 ZIP 内容、私有响应和只读拒绝', async ({ page, browser, baseURL, request }) => {
  exportSessions.set('e2e_zip', await login(page, 'e2e_zip'))
  page.setDefaultTimeout(12000)
  const cursor = page.waitForResponse(r => r.url().includes('/scan/cursor/condition'), { timeout: 15000 })
  await page.goto('/records')
  const records = (await (await cursor).json()).data.list
  expect(records).toHaveLength(1)
  await page.locator('.records-table tbody tr').first().locator('.el-checkbox').click({ timeout: 10000 })
  const path = '/api/v1/scan/batch-download'
  const response = page.waitForResponse(r => r.url().endsWith(path), { timeout: 15000 })
  const saved = page.waitForEvent('download', { timeout: 20000 })
  await page.getByRole('button', { name: '批量下载' }).click()
  const reply = await response
  expect(reply.status()).toBe(200)
  expect(reply.headers()['content-type']).toContain('application/octet-stream')
  expect(reply.headers()['cache-control']).toContain('no-store')
  const file = await saved
  expect(await file.failure()).toBeNull()
  const zip = await JSZip.loadAsync(await readFile(await file.path()), { checkCRC32: true })
  expect(Object.keys(zip.files)).toEqual(['7654300/synthetic.jpg'])
  expect(await zip.file('7654300/synthetic.jpg')!.async('string')).toBe('synthetic-zip-image')
  const view = await browser.newPage({ baseURL })
  try {
    const reader = await login(view, 'e2e_view')
    await view.goto('/records')
    await view.locator('.records-table tbody tr').first().locator('.el-checkbox').click({ timeout: 10000 })
    await expect(view.getByRole('button', { name: '批量下载' })).toBeDisabled()
    const denied = await request.post(`${apiPrefix}${path}`, {
      headers: { Authorization: `Bearer ${reader}` },
      data: { ids: [records[0].id] },
    })
    expect(denied.status()).toBe(403)
  }
  finally { await view.close() }
})

test('扫描导入保留已有分类并在类型冲突时退回整批', async ({ page, request }) => {
  const token = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${token}` }
  const url = `${apiPrefix}/api/v1/data-exchange/scan`
  const file = (rows: string) => ({
    name: 'synthetic-scan.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from(`sjh,bah,brxh,folder,filename,btype,filesize\n${rows}\n`),
  })
  const submit = async (rows: string) => {
    const reply = await request.post(`${url}/import?dryRun=false`, { headers, multipart: { file: file(rows) } })
    expect(reply.status()).toBe(200)
    return (await reply.json()).data
  }
  const key = '732194,732194,,synthetic-protected,page.jpg'
  expect(await submit(`${key},5,10`)).toMatchObject({ canImport: true, insertedRows: 1 })
  expect(await submit(`${key},,`)).toMatchObject({ canImport: true, duplicateRows: 1, updatedRows: 0 })
  const conflict = `${key},0,10\n732195,732195,,synthetic-protected,new.jpg,1,23`
  await page.goto('/data-exchange?dataset=scan')
  const panel = page.locator('#pane-scan .dataset-card').filter({ has: page.getByRole('heading', { name: '小批量导入', exact: true }) })
  await panel.locator('input[type=file]').setInputFiles(file(conflict))
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  await expect(panel.getByText(/已有影像类型不同/).first()).toBeVisible()
  await expect(panel.getByRole('button', { name: '确认导入', exact: true })).toBeDisabled()
  expect(await submit(conflict)).toMatchObject({ canImport: false, insertedRows: 0, updatedRows: 0, errorRows: 1 })
  const exported = await request.get(`${url}/export/csv`, { headers, params: { folder: 'synthetic-protected' } })
  expect(exported.status()).toBe(200)
  expect((await exported.text()).trim().split(/\r?\n/).slice(1)).toEqual([`${key},5,10`])
})

test('同次登记的两个上架号可并存，编辑清空一个被拒且保留原记录', async ({ page, request }) => {
  const token = await login(page, 'e2e_editor')
  const headers = { Authorization: `Bearer ${token}` }
  const bah = '10073111'
  const row = `${bah},Synthetic,,,,,,,`
  const file = {
    name: 'registration.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from(`bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh\n${row}411\n${row}412\n`),
  }
  const imported = await request.post(`${apiPrefix}/api/v1/data-exchange/patients/import?dryRun=false`, { headers, multipart: { file } })
  expect((await imported.json()).data.insertedRows).toBe(2)
  const url = `${apiPrefix}/api/v1/patients`
  const query = async () => {
    const response = await request.post(`${url}/query`, { headers, data: { page: 1, size: 10, keyword: bah } })
    return (await response.json()).data.list
  }
  const original = await query()
  expect(original).toHaveLength(2)
  const { id, editVersion } = original[0]
  const edit = await request.put(`${url}/${id}`, { headers, data: { bah, name: 'Synthetic', sjh: '', expectedVersion: editVersion } })
  expect((await edit.json()).message).toContain('缺少上架号')
  expect(await query()).toEqual(original)
})

test('统计重放在预检、正式回执及审计回查中区分匹配和变化', async ({ page, request }) => {
  const api = `${apiPrefix}/api/v1`
  const editor = await login(page, 'e2e_editor')
  exportSessions.set('e2e_editor', editor)
  const url = `${api}/data-exchange/statistics/import`
  const file = {
    name: 'replay.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from('bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate\n741291,C01,U01,2026-01-02,synthetic,12,741291,Synthetic,,,\n'),
  }
  const first = await request.post(`${url}?dryRun=false`, { headers: { Authorization: `Bearer ${editor}` }, multipart: { file } })
  expect((await first.json()).data).toMatchObject({ insertedRows: 1, matchedRows: 0, changedRows: 0 })
  await page.goto('/data-exchange?dataset=statistics')
  const panel = page.locator('#pane-statistics .dataset-card').filter({ has: page.getByRole('heading', { name: '数据导入', exact: true }) })
  await panel.locator('input[type=file]').setInputFiles(file)
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const metric = (label: string) => panel.locator('.summary-item').filter({ hasText: label }).locator('strong')
  await expect(metric('预计匹配')).toHaveText('1')
  await expect(metric('预计变化')).toHaveText('0')
  await panel.getByRole('button', { name: '确认导入', exact: true }).click()
  await expect(page.getByText(/匹配已有 1 条，其中预计变化 0 条/)).toBeVisible()
  const commit = page.waitForResponse(r => r.url().includes(url) && r.request().method() === 'POST')
  await page.getByRole('button', { name: '确认写入', exact: true }).click()
  const reply = await commit
  expect((await reply.json()).data).toMatchObject({ dryRun: false, insertedRows: 0, updatedRows: 1, matchedRows: 1, changedRows: 0 })
  await expect(metric('实际匹配')).toHaveText('1')
  await expect(metric('实际变化')).toHaveText('0')

  const session = await request.post(`${api}/auth/login`, { data: { username: 'e2e_auditor', password: process.env.MRR_LIVE_PASSWORD! } })
  exportSessions.set('e2e_auditor', (await session.json()).data.token)
  const auditor = { Authorization: `Bearer ${exportSessions.get('e2e_auditor')}` }
  const expectAudit = async (requestId: string | undefined, note: string) => {
    expect(requestId).toBeTruthy()
    await expect.poll(async () => {
      const audit = await request.get(`${api}/logs/audit/operations`, { headers: auditor, params: { username: 'e2e_editor', action: 'STATISTICS_IMPORT' } })
      return (await audit.json()).data.rows.find((row: { requestId: string }) => row.requestId === requestId)?.note
    }, { timeout: 20_000 }).toBe(note)
  }
  await expectAudit(reply.headers()['x-request-id'], '正式导入 新增 0 匹配 1 变化 0 重复 0')

  await test.step('旧统计 CSV 原样回导两次，登记原文和主档日期均不变', async () => {
    const editorHeaders = { Authorization: `Bearer ${editor}` }
    const download = async (path: 'statistics' | 'archives') => {
      const response = await request.get(`${api}/data-exchange/${path}/export/csv`, { headers: editorHeaders, params: path === 'statistics' ? { type: 'legacy-replay' } : { bah: '741292' } })
      expect(response.ok()).toBeTruthy()
      return response.body()
    }
    const exported = await download('statistics')
    const snapshot = await download('archives')
    expect(exported.toString()).toContain('2024.2.29')
    expect(snapshot.toString()).toContain('741292')
    const replayFile = { name: 'roundtrip.csv', mimeType: 'text/csv', buffer: exported }
    for (const dryRun of [true, false, false]) {
      const replay = await request.post(url, { headers: editorHeaders, params: { dryRun }, multipart: { file: replayFile } })
      expect((await replay.json()).data).toMatchObject({
        dryRun,
        canImport: true,
        insertedRows: 0,
        matchedRows: 1,
        changedRows: 0,
        duplicateRows: 1,
      })
      expect((await download('statistics')).equals(exported)).toBe(true)
      expect((await download('archives')).equals(snapshot)).toBe(true)
      if (dryRun) { continue }
      await expectAudit(replay.headers()['x-request-id'], '正式导入 新增 0 匹配 1 变化 0 重复 1')
    }
  })
})

test('异步 ZIP 建单去重，新增影像后旧文件拒绝续传且拒绝审计可追踪', async ({ request }) => {
  const api = `${apiPrefix}/api/v1`
  const jobs = `${api}/archive-exports/jobs`
  let headers = await access('e2e_zip')
  const create = async () => {
    const response = await request.post(jobs, {
      headers,
      data: { bah: '7654300', format: 'ZIP', idempotencyKey: 'synthetic-same-job' },
    })
    expect(response.status()).toBe(200)
    const body = await response.json()
    expect(body.data).toMatchObject({ plannedCount: 1, scope: 'WHOLE_ARCHIVE' })
    expect(body.data).not.toHaveProperty('sourceRevision')
    return body.data.id as string
  }
  const id = await create()
  expect(await create()).toBe(id)
  const status = async () => {
    const response = await request.get(`${jobs}/${id}`, { headers })
    expect(response.status()).toBe(200)
    return (await response.json()).data
  }
  await expect.poll(async () => (await status()).status).toBe('SUCCESS')
  const file = `${jobs}/${id}/download`
  const first = await request.get(file, { headers: { ...headers, Range: 'bytes=0-2' } })
  expect(first.status()).toBe(206)
  expect((await first.body()).length).toBe(3)
  const etag = first.headers().etag
  expect(etag).toBeTruthy()

  async function access(username: 'e2e_zip' | 'e2e_editor' | 'e2e_auditor') {
    const token = exportSessions.get(username)
    if (token) { return { Authorization: `Bearer ${token}` } }
    const response = await request.post(`${api}/auth/login`, { data: { username, password: process.env.MRR_LIVE_PASSWORD } })
    expect(response.status()).toBe(200)
    return { Authorization: `Bearer ${(await response.json()).data.token}` }
  }
  await test.step('退出后旧凭证不能继续下载，同账号重新登录也无法恢复旧凭证', async () => {
    const previous = headers
    expect((await request.post(`${api}/auth/logout`, { headers: previous })).status()).toBe(200)
    exportSessions.delete('e2e_zip')
    const rejected = await request.get(file, { headers: { ...previous, 'Range': 'bytes=3-', 'If-Range': etag } })
    expect(rejected.status()).toBe(401)
    expect(rejected.headers()['content-range']).toBeUndefined()
    expect(rejected.headers()['content-disposition']).toBeUndefined()
    headers = await access('e2e_zip')
    expect((await request.head(file, { headers: previous })).status()).toBe(401)
    const active = await request.head(file, { headers })
    expect(active.status()).toBe(200)
    expect(active.headers().etag).toBe(etag)
    expect(await status()).toMatchObject({ status: 'SUCCESS', downloadCount: 1 })
  })
  const added = await request.post(`${api}/data-exchange/scan/import?dryRun=false`, {
    headers: await access('e2e_editor'),
    multipart: {
      file: { name: 'extra.csv', mimeType: 'text/csv', buffer: Buffer.from('sjh,bah,brxh,folder,filename,btype,filesize\n7654300,7654300,,synthetic-extra,extra.jpg,1,20\n') },
    },
  })
  expect(added.status()).toBe(200)
  expect((await added.json()).data).toMatchObject({ canImport: true, insertedRows: 1 })
  const refused = await request.get(file, { headers: { ...headers, 'Range': 'bytes=3-', 'If-Range': etag } })
  expect(refused.status()).toBe(409)
  expect(refused.headers()['content-disposition']).toBeUndefined()
  expect(refused.headers()['content-range']).toBeUndefined()
  expect((await request.head(file, { headers })).status()).toBe(409)
  expect((await request.get(file, { headers })).status()).toBe(409)
  expect(await status()).toMatchObject({ plannedCount: 1, downloadCount: 1 })
  const auditor = await access('e2e_auditor')
  const receipt = refused.headers()['x-request-id']
  expect(receipt).toMatch(/^[a-f0-9]{16}$/)
  await expect.poll(async () => {
    const review = await request.get(`${api}/logs/audit/operations`, { headers: auditor, params: { username: 'e2e_zip' } })
    expect(review.status()).toBe(200)
    const rows = (await review.json()).data.rows
    return rows.filter((row: { requestId: string }) => row.requestId === receipt)
      .map(({ status, outcome }: { status: string, outcome: string }) => [status, outcome])
  }, { timeout: 20_000 }).toEqual([['409', 'FAILED']])
})
