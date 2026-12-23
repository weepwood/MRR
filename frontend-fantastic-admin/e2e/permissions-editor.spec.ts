import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('权限草稿：检索、选择、筛选、重置与矩阵隔离', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/permissions')
  const role = page.locator('.role-card:not(.admin)').first()
  const cardHeight = await role.evaluate(el => el.getBoundingClientRect().height)
  const matrixTop = await page.locator('.matrix-card').evaluate(el => el.getBoundingClientRect().top + window.scrollY)
  await role.getByRole('button', { name: '编辑' }).click()
  const dialog = page.getByRole('dialog', { name: /编辑角色/ })
  await expect(dialog).toBeVisible()
  const editor = dialog.locator('.role-edit-form')
  await expect.poll(() => role.evaluate(el => el.getBoundingClientRect().height)).toBe(cardHeight)
  await expect.poll(() => page.locator('.matrix-card').evaluate(el => el.getBoundingClientRect().top + window.scrollY)).toBe(matrixTop)
  await expect(editor.getByLabel('搜索编辑权限')).toBeFocused()
  const summary = editor.locator('.editor-summary')
  await expect(dialog.getByRole('heading', { name: '权限选择' })).toBeVisible()
  await expect(dialog.getByRole('heading', { name: '变更预览' })).toBeVisible()
  const roleName = dialog.getByRole('textbox', { name: '角色名称' })
  await expect(roleName).toBeVisible()
  const originalName = await roleName.inputValue()
  await roleName.fill('   ')
  await expect(dialog.getByRole('button', { name: '保存', exact: true })).toBeDisabled()
  await roleName.fill(originalName)
  await expect(dialog.getByRole('button', { name: '保存', exact: true })).toBeEnabled()
  await expect(dialog.getByRole('textbox', { name: '角色描述' })).toBeVisible()
  await expect.poll(() => editor.evaluate((node) => {
    const fields = node.querySelector('.editor-metadata')!.getBoundingClientRect()
    const review = node.querySelector('.editor-summary')!.getBoundingClientRect()
    return fields.bottom <= review.top + 1
  })).toBe(true)
  const initial = (await summary.textContent())!
  const item = editor.locator('input[type=checkbox]:enabled:not(:checked)').first()
  const name = await item.getAttribute('aria-label')
  await editor.getByLabel('搜索编辑权限').fill(name!)
  await editor.getByRole('checkbox', { name: name!, exact: true }).press('Space')
  await expect(summary).toContainText('实际新增')
  await editor.getByLabel('搜索编辑权限').fill('')
  const filter = editor.getByRole('radiogroup', { name: '筛选权限' })
  await expect(filter).toHaveClass(/el-segmented/)
  await filter.getByRole('radio', { name: '未授权', exact: true }).focus()
  await page.keyboard.press('ArrowRight')
  await expect(filter.getByRole('radio', { name: '已变更', exact: true })).toBeChecked()
  await expect(editor.getByRole('checkbox', { name: name!, exact: true })).toBeChecked()
  for (const width of [1440, 1100, 760, 390, 375]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => editor.evaluate(node => node.scrollWidth - node.clientWidth)).toBeLessThanOrEqual(1)
    await expect.poll(() => editor.evaluate((node) => {
      const catalog = node.querySelector('.permission-catalog')!.getBoundingClientRect()
      const review = node.querySelector('.editor-review')!.getBoundingClientRect()
      return review.left >= catalog.right - 1
    })).toBe(width > 900)
  }
  await dialog.getByRole('button', { name: '核对变更' }).click()
  await expect(dialog.locator('.editor-review')).toBeFocused()
  await dialog.getByRole('button', { name: '重置权限' }).click()
  await expect(summary).toHaveText(initial)
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).not.toBeVisible()
  await expect(role.getByRole('button', { name: '编辑' })).toBeFocused()
  await page.getByLabel('搜索权限矩阵').fill('record:pdf:export')
  await expect(page.locator('.matrix-card .el-table__row')).toHaveCount(1)
})

test('角色保存后列表异常时提供重试，恢复后只用已确认的新版本', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  let role = { code: 'SYNTHETIC', name: '合成角色', description: '原说明', permissions: 'record:read,record:edit', editVersion: 'a'.repeat(64) }
  let failRefresh = false
  const writes: unknown[] = []
  await page.route('**/api/v1/auth/roles**', async (route) => {
    if (route.request().method() === 'PUT') {
      const body = route.request().postDataJSON()
      writes.push(body)
      role = { ...role, description: body.description, editVersion: 'b'.repeat(64) }
      failRefresh = true
      await route.fulfill({ json: { code: 200, data: role } })
      return
    }
    await route.fulfill({ json: { code: 200, data: failRefresh ? null : [role] } })
    failRefresh = false
  })
  await page.goto('/permissions')
  const card = page.locator('.role-card').filter({ hasText: '合成角色' })
  await card.getByRole('button', { name: '编辑' }).click()
  const dialog = page.getByRole('dialog', { name: /编辑角色/ })
  await dialog.getByRole('textbox', { name: '角色描述' }).fill('新说明')
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expect(page.getByText('角色列表响应无效，请重试')).toBeVisible()
  await expect(card).toHaveCount(0)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(card).toContainText('新说明')
  expect(writes).toEqual([expect.objectContaining({ expectedVersion: 'a'.repeat(64), permissions: 'record:read,record:edit' })])
})
