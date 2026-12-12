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

test('扫描统计与扫描页数据共用一个菜单，切换与历史返回保留路由和筛选', async ({ page }) => {
  const requests = await setup(page, ['statistics:read', 'record:read'])
  await page.goto('/statistics')
  const sidebar = page.locator('#mrr-sub-navigation')
  const menu = sidebar.getByRole('link', { name: '病案扫描统计', exact: true })
  await expect(menu).toHaveAttribute('aria-current', 'page')
  await expect(sidebar.locator('[title="扫描页数据"]')).toHaveCount(0, { timeout: 3000 })
  const group = page.getByRole('radiogroup', { name: '病案扫描视图' })
  await expect(group).toBeVisible()
  expect(requests.some(path => path.includes('/scan/cursor/'))).toBe(false)
  await group.getByRole('radio', { name: '统计概览' }).press('ArrowRight')
  await expect(page).toHaveURL(/\/records$/)
  await expect(group.getByRole('radio', { name: '扫描页数据' })).toBeFocused({ timeout: 3000 })
  await expect(group.getByRole('radio', { name: '扫描页数据' })).toBeChecked()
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
  ['record:read', '扫描页数据', '/records', '/statistics', '/api/v1/statistics'],
  ['statistics:read', '病案扫描统计', '/statistics', '/records', '/scan/cursor/'],
] as const) {
  test(`只有 ${permission} 时只进入获准视图，另一深链仍禁止`, async ({ page }) => {
    const requests = await setup(page, [permission])
    await page.goto(allowed)
    const sidebar = page.locator('#mrr-sub-navigation')
    await expect(sidebar.getByRole('link', { name: title, exact: true })).toHaveAttribute('aria-current', 'page')
    await expect(sidebar.locator('[title="记录管理"]')).toHaveCount(0)
    const views = page.getByRole('radiogroup', { name: '病案扫描视图' })
    if (allowed === '/statistics') {
      await expect(views.getByRole('radio')).toHaveCount(2)
      await expect(views.getByRole('radio', { name: '扫描页数据' })).toHaveCount(0)
      await views.getByText('病案数据').click()
      await expect(page).toHaveURL(/\/statistics-archives$/)
      await expect(page.getByRole('textbox', { name: '病案明细关键词' })).toBeVisible()
    }
    if (allowed === '/records') {
      await expect(views).toHaveCount(0)
      await page.setViewportSize({ width: 375, height: 812 })
      await expect(page.locator('.records-page .mrr-page-header__aside')).toHaveCount(0)
    }
    if (allowed === '/records') {
      await page.goto('/statistics-archives')
      await expect(page.locator('[data-error-code="403"]')).toBeVisible()
    }
    await page.goto(denied)
    await expect(page.locator('[data-error-code="403"]')).toBeVisible()
    expect(requests.some(path => path.includes(forbidden))).toBe(false)
  })
}

test('无扫描权限时不显示工作区，三条深链均拒绝且不发起业务请求', async ({ page }) => {
  const requests = await setup(page, ['role:read'])
  await page.goto('/')
  await expect(page.locator('#mrr-sub-navigation')).toBeVisible()
  await expect(page.locator('#mrr-sub-navigation [title="病案扫描统计"], #mrr-sub-navigation [title="病案数据"], #mrr-sub-navigation [title="扫描页数据"]')).toHaveCount(0)
  for (const path of ['/records', '/statistics', '/statistics-archives']) {
    await page.goto(path)
    await expect(page.locator('[data-error-code="403"]')).toBeVisible()
  }
  expect(requests.some(path => path.includes('/scan/cursor/') || path.includes('/api/v1/statistics'))).toBe(false)
})

for (const width of [1440, 1100, 390]) {
  test(`扫描工作区 ${width}px：切换控件原位、按需加载、病案数据筛选可恢复`, async ({ page }) => {
    const requests = await setup(page, ['statistics:read', 'record:read'])
    await page.setViewportSize({ width, height: 900 })
    await page.goto('/statistics')
    const group = page.getByRole('radiogroup', { name: '病案扫描视图' })
    await expect(group).toBeVisible()
    await expect(group.locator('label')).toHaveText(['统计概览', '扫描页数据', '病案数据'])
    await expect(page.getByRole('button', { name: '刷新数据' })).toHaveCount(0)
    const filter = page.getByRole('textbox', { name: '病案明细关键词' })
    await expect(filter).toHaveCount(0)
    expect(requests.some(path => path.endsWith('/api/v1/statistics'))).toBe(false)
    const rect = () => group.evaluate((el) => {
      const { x, y, width } = el.getBoundingClientRect()
      return [x, y, width].map(Math.round)
    })
    const origin = await rect()
    expect(origin[0] + origin[2]).toBeLessThanOrEqual(width)
    for (const [index, label] of ['扫描页数据', '病案数据', '统计概览', '病案数据'].entries()) {
      await group.getByText(label).click()
      await expect(group.getByRole('radio', { name: label })).toBeChecked()
      await expect(page.getByRole('heading', { name: label === '统计概览' ? '病案扫描数据统计' : label, exact: true, level: 1 })).toBeVisible()
      await expect.poll(rect).toEqual(origin)
      if (label === '病案数据') {
        await expect(filter).toBeVisible()
        if (index === 1) { await filter.fill('SYN-881') }
      }
    }
    await expect(filter).toHaveValue('SYN-881')
  })
}
