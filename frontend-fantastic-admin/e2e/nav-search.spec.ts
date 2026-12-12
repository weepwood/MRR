import { expect, test } from '@playwright/test'

test('使用拼音首字母搜索导航并打开影像档案袋', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('button', { name: /^搜索/ })).toBeVisible()
  await page.keyboard.press('Control+k')

  const dialog = page.getByRole('dialog')
  const search = dialog.getByRole('textbox', { name: '搜索页面' })
  const archive = dialog.getByText('影像档案袋', { exact: true })

  await expect(search).toBeFocused()
  await search.fill('yx')
  await expect(archive).toBeVisible()

  await search.fill(' YXDAD ')
  await expect(archive).toBeVisible()

  await search.fill('lsyx')
  await expect(dialog.getByText('历史影像识别', { exact: true })).toBeVisible()
  await expect(archive).toHaveCount(0)

  for (const keyword of ['档案袋', '/archive/embed']) {
    await search.fill(keyword)
    await expect(archive).toBeVisible()
  }

  await search.fill('zzzzzz')
  await expect(dialog.getByText('没有找到你想要的')).toBeVisible()

  await search.fill('yx')
  await search.press('Enter')
  await expect(page).toHaveURL(/\/archive\/embed$/)
})

test('拼音搜索仅显示当前账号有权访问的菜单', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: {
      code: 200,
      data: { id: 20, username: 'navigation-viewer', status: 'active', permissions: ['system:read'] },
    },
  }))
  await page.goto('/')
  await page.getByRole('button', { name: /^搜索/ }).click()

  const dialog = page.getByRole('dialog')
  const search = dialog.getByRole('textbox', { name: '搜索页面' })
  await search.fill('yx')
  await expect(dialog.getByText('没有找到你想要的')).toBeVisible()
})

test('合并后的菜单仍可通过旧标题或 URL 打开相应视图', async ({ page }) => {
  await page.goto('/')
  const openSearch = page.getByRole('button', { name: /^搜索/ })
  for (const [keyword, visibleMenu, path] of [
    ['记录管理', '病案扫描统计', '/records'],
    ['JLGL', '病案扫描统计', '/records'],
    ['扫描页数据', '病案扫描统计', '/records'],
    ['病案明细', '病案扫描统计', '/statistics-archives'],
    ['统计明细', '统计明细', '/statistics-detail'],
    ['数据关系工作台', '病案工作台', '/data-relations'],
    ['接口响应分析', '系统监控', '/monitoring#response-analysis'],
    ['NGINX 文件浏览', '文件浏览', '/nginx-browser'],
  ]) {
    await openSearch.click()
    const dialog = page.getByRole('dialog', { name: '导航搜索' })
    const search = dialog.getByRole('textbox', { name: '搜索页面' })
    await search.fill(keyword)
    await expect(dialog.getByText(visibleMenu, { exact: true })).toHaveCount(1)
    await search.press('Enter')
    await expect(page).toHaveURL(new RegExp(`${path}$`))
  }
})

test('导航搜索不暴露同组未获授权的旧路由', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: {
      code: 200,
      data: { id: 21, username: 'workspace-viewer', status: 'active', permissions: ['record:read'] },
    },
  }))
  await page.goto('/')
  await page.getByRole('button', { name: /^搜索/ }).click()
  const dialog = page.getByRole('dialog', { name: '导航搜索' })
  const search = dialog.getByRole('textbox', { name: '搜索页面' })
  for (const keyword of ['/statistics', 'basmtj', '病案明细', '/oss-browser']) {
    await search.fill(keyword)
    await expect(dialog.getByText('没有找到你想要的')).toBeVisible()
  }
  await search.fill('/nginx-browser')
  await expect(dialog.getByText('文件浏览', { exact: true })).toBeVisible()
})

test('只有统计权限时不会从导航搜索泄露旧扫描页入口', async ({ page }) => {
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: {
      code: 200,
      data: { id: 22, username: 'statistics-viewer', status: 'active', permissions: ['statistics:read'] },
    },
  }))
  await page.goto('/')
  await page.getByRole('button', { name: /^搜索/ }).click()
  const dialog = page.getByRole('dialog', { name: '导航搜索' })
  const search = dialog.getByRole('textbox', { name: '搜索页面' })
  for (const keyword of ['记录管理', 'JLGL', '扫描页数据']) {
    await search.fill(keyword)
    await expect(dialog.getByText('没有找到你想要的')).toBeVisible()
  }
  await search.fill('病案明细')
  await expect(dialog.getByText('病案扫描统计', { exact: true })).toBeVisible()
})
