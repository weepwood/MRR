import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { expectInputHints, settleGeometry } from './helpers/settled-geometry'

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

for (const [path, name] of [
  ['/users', '关键词'],
  ['/patients', '关键词'],
  ['/data-exchange?dataset=patients', '病案号 / 姓名 / 身份证号 / 科室'],
  ['/archive-boxes', '综合搜索'],
  ['/runtime-errors', '关键字'],
  ['/logs', '关键字'],
  ['/audit-images', '关键字'],
]) {
  test(`${path} 空框可辨认，输入和清除不改变筛选布局`, async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        app: { enableMotion: false },
        layout: { enableMobileAdaptation: true },
      }))
    })
    await page.goto(path)
    const input = page.getByRole('textbox', { name, exact: true })
    const box = page.locator('.el-input').filter({ has: input })
    const bar = page.locator('.mrr-filter-bar').filter({ has: input })
    await expect(input).toBeEnabled()
    const checkEmptyField = async (width: number) => {
      if (path === '/archive-boxes') {
        await expect(input).toHaveJSProperty('placeholder', '')
        await expect(box.locator('.el-input__prefix [class~="i-lucide:search"]')).toBeVisible()
        return
      }
      await expectInputHints(input, width)
    }
    if (path === '/patients' || path === '/data-exchange?dataset=patients') {
      await expect(input).toHaveAttribute('placeholder', /病案号.+姓名.+证件号.+科室.+病区.+床位/)
    }
    await expect(input).toHaveValue('')
    for (const width of [1440, 1280, 1100, 375, 320]) {
      await page.setViewportSize({ width, height: 900 })
      await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
      await settleGeometry(bar)
      await checkEmptyField(width)
      if (path === '/logs' || path === '/audit-images') {
        await expect(input).toHaveAttribute('placeholder', /request-id:/)
        const user = bar.locator('.mrr-user-search-select .el-select__placeholder')
        await expect(user).toBeVisible()
        expect.soft(await user.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
        if (width >= 1280) {
          const rows = await bar.locator('.el-form-item:visible,.mrr-filter-bar__actions').evaluateAll(els => els.map(el => el.getBoundingClientRect().top))
          expect(rows.length).toBeGreaterThanOrEqual(4)
          expect(Math.max(...rows) - Math.min(...rows)).toBeLessThanOrEqual(2)
        }
      }
      if (path === '/archive-boxes' && width === 320) {
        const widths = await bar.locator('.mrr-filter-bar__fields .el-input').evaluateAll(nodes => nodes.map(el => el.clientWidth))
        expect(widths).toHaveLength(4)
        expect.soft(Math.max(...widths) - Math.min(...widths)).toBeLessThanOrEqual(1)
      }
    }
    const position = () => box.evaluate((el) => {
      const rect = el.getBoundingClientRect()
      return [Math.round(rect.left), Math.round(rect.width), el.clientHeight]
    })
    const before = await position()
    await input.fill('sample')
    await expect(input).toHaveValue('sample')
    expect(await position()).toEqual(before)
    await box.locator('.el-input__clear').click()
    await expect(input).toHaveValue('')
    await expect(input).toBeFocused()
    expect(await position()).toEqual(before)
    await checkEmptyField(320)
  })
}
