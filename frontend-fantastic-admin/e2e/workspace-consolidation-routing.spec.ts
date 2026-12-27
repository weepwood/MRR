import { expect, test } from '@playwright/test'

test('旧响应链接保留查询，直达同页接口区域并能重新载入', async ({ page }) => {
  await page.goto('/response-analysis?entry=legacy')
  const url = /\/monitoring\?entry=legacy#response-analysis$/
  const section = page.getByRole('region', { name: '接口响应分析', exact: true })
  await expect(page).toHaveURL(url)
  await expect(page.getByRole('heading', { level: 1, name: '系统与数据库监控' })).toHaveCount(1)
  await expect(section).toBeInViewport()
  await page.reload()
  await expect(page).toHaveURL(url)
  await expect(section).toBeInViewport()
})

test('只读系统角色只从合并入口进入关系总览，不在搜索中列出未获准的病案核对路径', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: {
      code: 200,
      data: { id: 17, username: 'relation-viewer', status: 'active', permissions: ['system:read'] },
    },
  }))
  await page.goto('/data-relations')
  const sidebar = page.locator('#mrr-sub-navigation')
  const workbench = sidebar.getByRole('link', { name: '病案工作台', exact: true })
  await expect(workbench).toHaveAttribute('href', '/data-relations')
  await expect(sidebar.getByRole('link', { name: '数据关系工作台', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: /^搜索/ }).click()
  const searchDialog = page.getByRole('dialog', { name: '导航搜索' })
  await searchDialog.getByRole('textbox', { name: '搜索页面' }).fill('/archive-workbench')
  await expect(searchDialog.getByText('没有找到你想要的')).toBeVisible()
})

test('没有系统读取权限时，旧工作台和监控深链接均拒绝', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: {
      code: 200,
      data: { id: 18, username: 'record-viewer', status: 'active', permissions: ['record:read'] },
    },
  }))
  for (const path of ['/archive-workbench', '/data-relations', '/response-analysis', '/monitoring#response-analysis']) {
    await page.goto(path)
    await expect(page.locator('[data-error-code="403"]')).toBeVisible()
  }
})

for (const authorized of [false, true]) {
  test(authorized ? '双权限角色优先进入核对页并能搜索关系总览' : '无业务权限时旧工作台链接被拒绝', async ({ page }) => {
    await page.route('**/api/v1/auth/me', route => route.fulfill({
      json: { code: 200, data: {
        id: 19,
        username: 'synthetic-workspace',
        roleCode: 'OPERATOR',
        status: 'active',
        permissions: authorized ? ['system:read', 'record:read'] : [],
      } },
    }))
    await page.goto('/archive-workbench')
    if (!authorized) {
      await expect(page.locator('[data-error-code="403"]')).toBeVisible()
      await expect(page.getByRole('textbox', { name: '病案查询值' })).toHaveCount(0)
      return
    }
    const sidebar = page.locator('#mrr-sub-navigation')
    await expect(sidebar.getByRole('link', { name: '病案工作台', exact: true })).toHaveAttribute('href', '/archive-workbench')
    await expect(page.getByRole('textbox', { name: '病案查询值' })).toBeVisible()
    await page.getByRole('button', { name: /^搜索/ }).click()
    const search = page.getByRole('dialog', { name: '导航搜索' }).getByRole('textbox', { name: '搜索页面' })
    await search.fill('数据关系工作台')
    await search.press('Enter')
    await expect(page).toHaveURL(/\/data-relations$/)
  })
}
