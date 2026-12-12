import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

async function setup(page: Page, permissions: string[]) {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enablePermission: true, enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: { code: 200, data: { id: 941, username: 'synthetic-scan', roleCode: 'OPERATOR', status: 'active', permissions, mustChangePassword: false } },
  }))
  const requests: string[] = []
  page.on('request', request => requests.push(new URL(request.url()).pathname))
  return requests
}

test('扫描统计与记录管理共用一个菜单，切换与历史返回保留路由和筛选', async ({ page }) => {
  const requests = await setup(page, ['statistics:read', 'record:read'])
  await page.goto('/statistics')
  const sidebar = page.locator('#mrr-sub-navigation')
  const menu = sidebar.getByRole('link', { name: '病案扫描统计', exact: true })
  await expect(menu).toHaveAttribute('aria-current', 'page')
  await expect(sidebar.locator('[title="记录管理"]')).toHaveCount(0, { timeout: 3000 })
  const group = page.getByRole('radiogroup', { name: '病案扫描视图' })
  await expect(group).toBeVisible()
  expect(requests.some(path => path.includes('/scan/cursor/'))).toBe(false)
  await group.getByRole('radio', { name: '统计概览' }).press('ArrowRight')
  await expect(page).toHaveURL(/\/records$/)
  await expect(group.getByRole('radio', { name: '记录管理' })).toBeFocused({ timeout: 3000 })
  await expect(group.getByRole('radio', { name: '记录管理' })).toBeChecked()
  await expect(menu).toHaveAttribute('aria-current', 'page')
  const field = page.locator('#records-bah')
  await field.fill('88173')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await group.getByText('统计概览').click()
  await expect(page).toHaveURL(/\/statistics$/)
  await page.goBack()
  await expect(field).toHaveValue('88173')
  await expect(menu).toHaveAttribute('aria-current', 'page')
  await page.setViewportSize({ width: 375, height: 812 })
  await expect(group).toBeInViewport()
  await expect.poll(() => group.evaluate(el => el.getBoundingClientRect().right <= window.innerWidth)).toBe(true)
})

for (const [permission, title, allowed, denied, forbidden] of [
  ['record:read', '病案扫描记录', '/records', '/statistics', '/api/v1/statistics'],
  ['statistics:read', '病案扫描统计', '/statistics', '/records', '/scan/cursor/'],
] as const) {
  test(`只有 ${permission} 时只进入获准视图，另一深链仍禁止`, async ({ page }) => {
    const requests = await setup(page, [permission])
    await page.goto(allowed)
    const sidebar = page.locator('#mrr-sub-navigation')
    await expect(sidebar.getByRole('link', { name: title, exact: true })).toHaveAttribute('aria-current', 'page')
    await expect(sidebar.locator('[title="记录管理"]')).toHaveCount(0)
    await expect(page.getByRole('radiogroup', { name: '病案扫描视图' })).toHaveCount(0)
    if (allowed === '/records') {
      await page.setViewportSize({ width: 375, height: 812 })
      await expect(page.locator('.records-page .mrr-page-header__aside')).toHaveCount(0)
    }
    await page.goto(denied)
    await expect(page.locator('[data-error-code="403"]')).toBeVisible()
    expect(requests.some(path => path.includes(forbidden))).toBe(false)
  })
}

test('无扫描权限时不显示工作区，两条深链均拒绝且不发起业务请求', async ({ page }) => {
  const requests = await setup(page, ['role:read'])
  await page.goto('/')
  await expect(page.locator('#mrr-sub-navigation')).toBeVisible()
  await expect(page.locator('#mrr-sub-navigation [title="病案扫描统计"], #mrr-sub-navigation [title="病案扫描记录"], #mrr-sub-navigation [title="记录管理"]')).toHaveCount(0)
  for (const path of ['/records', '/statistics']) {
    await page.goto(path)
    await expect(page.locator('[data-error-code="403"]')).toBeVisible()
  }
  expect(requests.some(path => path.includes('/scan/cursor/') || path.includes('/api/v1/statistics'))).toBe(false)
})
