import type { APIRequestContext, Page } from '@playwright/test'
import { readFile } from 'node:fs/promises'
import process from 'node:process'
import { expect } from '@playwright/test'

const endpoint = `${process.env.MRR_LIVE_API_PREFIX ?? '/proxy'}/api/v1/system/data-quality/database-check`

export async function checkDatabaseDownload(page: Page, request: APIRequestContext, headers: Record<string, string>) {
  await page.goto('/archive-workbench')
  const panel = page.getByRole('region', { name: '数据库检查', exact: true })
  await expect(panel.getByRole('button', { name: '导出脱敏汇总' })).toBeDisabled()
  await panel.getByRole('button', { name: '一键检查' }).click()
  await expect(panel).toContainText('检查完成')
  const summary = await request.get(endpoint, { headers })
  const snapshot = (await summary.json()).data
  expect(snapshot.status).toBe('SUCCESS')
  expect(snapshot.findings.filter((r: { item: string }) => r.item === '总行数')).toHaveLength(5)
  await page.goto('/data-relations')
  await panel.getByRole('button', { name: /查看结果/ }).click()
  await expect(panel).toContainText('交叉检查')
  const saved = page.waitForEvent('download')
  await panel.getByRole('button', { name: '导出脱敏汇总' }).click()
  const file = await saved
  expect(file.suggestedFilename()).toMatch(/^MRR-数据库检查-脱敏汇总.*\.csv$/)
  const text = await readFile(await file.path(), 'utf8')
  expect(text).toContain('预检,数据库,只读事务,通过')
  expect(text).toContain('不足5')
  const lines = text.replace(/^\uFEFF/, '').trimEnd().split('\r\n')
  expect(lines[0]).toBe('类别,范围,检查项,结果或原因,数量')
  expect(lines).toHaveLength(1 + snapshot.guards.length + snapshot.findings.length)
  const hidden = new Set<string>()
  for (const row of snapshot.findings) {
    if (row.count > 0 && row.count < 5) { hidden.add(row.source === '证件' ? '住院' : row.source) }
  }
  for (const row of snapshot.findings) {
    const masked = row.item === '总行数' && hidden.has(row.source)
    const count = masked ? '已隐藏' : row.count > 0 && row.count < 5 ? '不足5' : String(row.count)
    expect(lines).toContain([row.source, row.scope, row.item, row.detail, count].join(','))
  }
  expect(text).not.toMatch(/summary_source|example_source_id|current_archive_id|candidate_archive_id|source_id|priority|next_step/i)
  expect(text).not.toMatch(/Synthetic Patient|E2E-SYNTHETIC|000000000000073|7654300|synthetic.jpg|e2e_settings|archive_id|idcard/i)
  expect(text).not.toContain(snapshot.id)
}

export async function denyDatabaseCheck(page: Page, request: APIRequestContext, token: string) {
  const headers = { Authorization: `Bearer ${token}` }
  await page.goto('/data-relations')
  await expect(page.getByRole('region', { name: '数据库检查', exact: true })).toHaveCount(0)
  expect((await request.get(endpoint, { headers })).status()).toBe(403)
  expect((await request.post(endpoint, { headers })).status()).toBe(403)
  expect((await request.get(`${endpoint}/unavailable/export`, { headers })).status()).toBe(403)
}
