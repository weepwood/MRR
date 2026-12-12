import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('权限草稿：检索、选择、筛选、重置与矩阵隔离', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/permissions')
  const role = page.locator('.role-card:not(.admin)').first()
  await role.getByRole('button', { name: '编辑' }).click()
  const editor = role.locator('.role-edit-form')
  await expect(editor.getByLabel('搜索编辑权限')).toBeFocused()
  const summary = editor.locator('.editor-summary')
  const initial = (await summary.textContent())!
  const item = editor.locator('input[type=checkbox]:enabled:not(:checked)').first()
  const name = await item.getAttribute('aria-label')
  await editor.getByLabel('搜索编辑权限').fill(name!)
  await editor.getByRole('checkbox', { name: name!, exact: true }).press('Space')
  await expect(summary).toContainText('实际新增')
  await editor.getByLabel('搜索编辑权限').fill('')
  await editor.getByText('已变更', { exact: true }).click()
  await expect(editor.getByRole('checkbox', { name: name!, exact: true })).toBeChecked()
  for (const width of [1440, 1100, 760, 390, 375]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => editor.evaluate(node => node.scrollWidth - node.clientWidth)).toBeLessThanOrEqual(1)
  }
  await editor.getByRole('button', { name: '重置权限' }).click()
  await expect(summary).toHaveText(initial)
  await page.getByLabel('搜索权限矩阵').fill('record:pdf:export')
  await expect(page.locator('.matrix-card .el-table__row')).toHaveCount(1)
  await expect(summary).toHaveText(initial)
  await editor.getByRole('button', { name: '取消' }).click()
  await expect(role.getByRole('button', { name: '编辑' })).toBeFocused()
})
