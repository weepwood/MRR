import process from 'node:process'
import { expect, test } from '@playwright/test'
import { checkDatabaseDownload, denyDatabaseCheck } from './database-check'
import { login } from './login'

test('真实设置表单与另一个旧会话分别提交，冲突后核对并重新确认', async ({ page, request, browser }) => {
  const endpoint = `${process.env.MRR_LIVE_API_PREFIX ?? '/proxy'}/api/v1/settings`
  const password = process.env.MRR_LIVE_PASSWORD!
  const session = await request.post(`${process.env.MRR_LIVE_API_PREFIX ?? '/proxy'}/api/v1/auth/login`, { data: { username: 'e2e_settings', password } })
  expect(session.status()).toBe(200)
  const headers = { Authorization: `Bearer ${(await session.json()).data.token}` }
  const before = (await (await request.get(endpoint, { headers })).json()).data
  const save = async (data: Record<string, unknown>) => (await (await request.put(endpoint, { data, headers })).json()).code
  const setup = { systemShortName: 'Original', archiveThumbnailSize: '240', _expected: {
    systemShortName: before.systemShortName ?? null,
    archiveThumbnailSize: before.archiveThumbnailSize ?? null,
  } }
  expect(await save(setup)).toBe(200)
  await login(page, 'e2e_settings')
  await page.goto('/settings?section=system')
  const name = page.getByRole('textbox', { name: '系统简称', exact: true })
  await expect(name).toHaveValue('Original')
  await name.fill('Draft')
  expect(await save({ systemShortName: 'Remote', _expected: { systemShortName: 'Original' } })).toBe(200)
  const submit = async () => {
    await page.getByRole('button', { name: '保存设置', exact: true }).click()
    await page.getByRole('dialog', { name: '确认保存设置' }).getByRole('button', { name: '确认保存', exact: true }).click()
  }
  await submit()
  const conflict = page.getByRole('region', { name: '核对设置冲突' })
  await expect(conflict).toContainText('Original')
  await expect(conflict).toContainText('Draft')
  await expect(conflict).toContainText('Remote')
  await conflict.getByRole('button', { name: '保留我的草稿' }).click()
  await submit()
  await expect(page.locator('.section-save-summary')).toContainText('已与服务器同步')
  const latest = (await (await request.get(endpoint, { headers })).json()).data
  expect(latest.systemShortName).toBe('Draft')
  expect(latest.archiveThumbnailSize).toBe('240')
  await page.locator('.settings-nav-item').filter({ hasText: '打印与导出' }).click()
  await page.locator('.print-section .el-segmented').first().getByText('A4 双图').click()
  await page.getByRole('switch', { name: 'A4 双图页码' }).press('Space')
  await page.locator('.settings-nav-item').filter({ hasText: '档案浏览' }).click()
  await page.getByRole('switch', { name: '全屏自动长图' }).press('Space')
  await page.getByRole('switch', { name: '工具栏自动隐藏' }).press('Space')
  await submit()
  await expect(page.locator('.section-save-summary')).toContainText('已与服务器同步')
  // A clean browser with record:read only must see the actual reading default.
  const viewer = await browser.newPage({ baseURL: new URL(page.url()).origin })
  try {
    const viewHeaders = { Authorization: `Bearer ${await login(viewer, 'e2e_view')}` }
    expect((await request.get(endpoint, { headers: viewHeaders })).status()).toBe(403)
    const response = viewer.waitForResponse(r => r.url().endsWith('/api/v1/settings/archive'))
    await viewer.goto('/archive?bah=7654300')
    const projection = (await (await response).json()).data
    expect(projection).toMatchObject({
      archiveThumbnailSize: '240',
      archivePrintTemplate: 'double',
      archivePrintDoublePageNumbers: 'true',
      archiveToolbarAutoHide: 'false',
      archiveFullscreenAutoLong: 'true',
    })
    expect(projection).not.toHaveProperty('systemShortName')
    await viewer.getByRole('button', { name: '更多显示设置' }).click()
    const panel = viewer.locator('.archive-reading-settings-dialog')
    await expect(panel.locator('.reading-source')).toContainText('全院设置')
    await expect(panel.getByRole('slider', { name: '缩略图宽度' })).toHaveAttribute('aria-valuenow', '240')
    await expect(panel.getByRole('switch', { name: '自动隐藏工具栏' })).not.toBeChecked()
    await expect(panel.getByRole('radio', { name: '自动长图阅读' })).toBeChecked()
  }
  finally { await viewer.close() }
  const restore = await request.delete(`${endpoint}/archiveThumbnailSize`, { headers, data: { _expected: { archiveThumbnailSize: '240' } } })
  expect((await restore.json()).code).toBe(200)
  expect((await (await request.get(endpoint, { headers })).json()).data).not.toHaveProperty('archiveThumbnailSize')
  await test.step('沿用管理会话执行数据库检查并跨工作台视图下载脱敏汇总', () => checkDatabaseDownload(page, request, headers))
})

test('只读管理账号可以查看生效范围，不能修改或恢复普通设置', async ({ page, request }) => {
  const token = await login(page, 'e2e_observer')
  await page.goto('/settings?section=system')
  await expect(page.locator('.section-save-summary')).toContainText('只读')
  await expect(page.getByRole('textbox', { name: '系统名称', exact: true })).not.toBeEditable()
  await expect(page.getByRole('button', { name: '恢复默认', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '保存设置', exact: true })).toBeDisabled()
  await page.locator('.settings-nav-item').filter({ hasText: '打印与导出' }).click()
  await expect(page.locator('.print-section svg[role=img]')).toHaveCount(2)
  await expect(page.getByRole('switch', { name: 'A4 双图页码' })).toBeDisabled()
  await expect(page.getByRole('spinbutton', { name: 'A4 单图页边距' })).toBeDisabled()
  await test.step('只读账号不能检查或导出数据库汇总', () => denyDatabaseCheck(page, request, token))
})
