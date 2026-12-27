import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
})

async function checkSearch(page: Page, name: string) {
  const field = page.getByRole('textbox', { name, exact: true })
  await expect(field).toBeVisible()
  await expect(field).toHaveAttribute('aria-label', name, { timeout: 3000 })
  await expect.soft(field).toHaveAttribute('placeholder', /^(?!搜索).+$/, { timeout: 1500 })
  await field.fill('sample')
  const icon = page.locator('.el-input').filter({ has: field }).locator('.el-input__prefix [class~="i-lucide:search"]')
  await expect.soft(icon).toBeVisible({ timeout: 2000 })
  await expect(field).toHaveValue('sample')
  await field.clear()
  await expect(field).toHaveValue('')
}

test('权限矩阵及角色编辑器内可辨认两处独立检索', async ({ page }) => {
  await page.goto('/permissions')
  await checkSearch(page, '搜索权限矩阵')
  await page.locator('.role-card:not(.admin)').first().getByRole('button', { name: '编辑' }).click()
  await expect(page.getByRole('dialog', { name: /编辑角色/ })).toBeVisible()
  await checkSearch(page, '搜索编辑权限')
})

test('运维权限矩阵填值后仍可通过名称与图标定位搜索框', async ({ page }) => {
  await page.goto('/operations-center?tab=permissions')
  await expect(page.getByRole('tab', { name: '权限矩阵' })).toHaveAttribute('aria-selected', 'true')
  await checkSearch(page, '搜索接口、操作或权限')
})

test('箱号视图及运行参数检索以占位提示说明范围', async ({ page }) => {
  await page.goto('/archive-boxes')
  await page.getByText('箱号视图', { exact: true }).click()
  await checkSearch(page, '搜索箱号')
  await page.goto('/settings?section=runtime')
  await checkSearch(page, '搜索运行参数')
})

test('组件页的数据示例沿用业务页检索样式', async ({ page }) => {
  await page.goto('/ui-components')
  await page.getByRole('button', { name: /数据与组合/ }).click()
  await checkSearch(page, '筛选示例')
})
