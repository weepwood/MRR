import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

async function storageSession(page: Page, permissions: string[]) {
  const profile = { id: 72, username: 'synthetic-storage', roleCode: 'DOCTOR', status: 'active', permissions, mustChangePassword: false }
  await isolateLocalVisualSettings(page)
  await page.addInitScript((user) => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { enablePermission: true, enableMotion: false },
      menu: { mode: 'single' },
    }))
    localStorage.setItem('mrr:auth:schema-version', '1')
    localStorage.setItem('mrr:auth:token', 'synthetic-storage-token')
    localStorage.setItem('mrr:auth:account', user.username)
    localStorage.setItem('mrr:auth:profile', JSON.stringify(user))
    localStorage.setItem('mrr:auth:permissions', JSON.stringify(user.permissions))
  }, profile)
  await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: profile } }))
}

async function storageLink(page: Page) {
  const sidebar = page.getByRole('navigation', { name: '次导航' })
  const business = sidebar.getByRole('button', { name: '业务', exact: true })
  await expect(business).toBeVisible()
  if (await business.getAttribute('aria-expanded') !== 'true') {
    await business.click()
  }
  const link = sidebar.getByRole('link', { name: '文件浏览', exact: true })
  await expect(link).toHaveCount(1)
  await expect(link).toBeVisible()
  await expect(sidebar.getByRole('link', { name: /^(OSS|Nginx) 文件浏览$/ })).toHaveCount(0)
  return link
}

for (const permissions of [['record:manage'], ['record:read', 'record:manage']]) {
  test(`文件浏览单入口支持双向切换，保留旧链接并隔离查询：${permissions.join('+')}`, async ({ page }) => {
    await storageSession(page, permissions)
    await page.goto('/oss-browser?prefix=demo')
    await expect(page.getByRole('heading', { name: 'OSS 文件浏览' })).toBeVisible()
    await expect(page).toHaveURL(/\/oss-browser\?prefix=demo$/)
    const link = await storageLink(page)
    await expect(link).toHaveAttribute('aria-current', 'page')
    const sources = page.getByRole('radiogroup', { name: '存储来源' })
    await expect(sources.getByRole('radio', { name: 'OSS' })).toBeChecked()
    await expect(page.getByRole('button', { name: '配置 OSS 存储' })).toHaveCount(0)
    const address = page.getByRole('textbox', { name: '目录路径' })
    await address.fill('0012/00123456-00789124/')
    await address.press('Enter')
    const sample = page.getByRole('button', { name: '0001.jpg', exact: true })
    await expect(sample).toBeVisible()
    await sources.getByText('Nginx', { exact: true }).click()
    await expect(page).toHaveURL(/\/nginx-browser$/)
    await expect(sources.getByRole('radio', { name: 'Nginx' })).toBeChecked()
    await expect(link).toHaveAttribute('aria-current', 'page')
    await expect(address).not.toHaveValue(/00123456/)
    await page.goBack()
    await expect(sample).toBeVisible()
    await expect(page).toHaveURL(/\/oss-browser\?prefix=demo$/)
    await expect(sources.getByRole('radio', { name: 'OSS' })).toBeChecked()
    await page.goto('/nginx-browser?path=example')
    await expect(page.getByRole('heading', { name: 'Nginx 文件浏览' })).toBeVisible()
    await expect(page).toHaveURL(/\/nginx-browser\?path=example$/)
    await sources.getByRole('radio', { name: 'Nginx' }).press('ArrowLeft')
    await expect(page).toHaveURL(/\/oss-browser$/)
    await expect(sources.getByRole('radio', { name: 'OSS' })).toBeChecked()
    await expect(sources.getByRole('radio', { name: 'OSS' })).toBeFocused()
  })
}

test('只有病案查看权限时，唯一文件浏览入口直达 Nginx，不挂载 OSS', async ({ page }) => {
  await storageSession(page, ['record:read'])
  const deniedRequests: string[] = []
  page.on('request', (request) => {
    if (request.url().includes('/api/v1/oss/browser')) { deniedRequests.push(request.url()) }
  })
  await page.goto('/patients')
  await (await storageLink(page)).click()
  await expect(page).toHaveURL(/\/nginx-browser$/)
  await expect(page.getByRole('heading', { name: 'Nginx 文件浏览' })).toBeVisible()
  await expect(page.getByRole('radiogroup', { name: '存储来源' })).toHaveCount(0)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.locator('.mrr-page-header__aside')).toHaveCount(0)
  await page.goto('/oss-browser')
  await expect(page.locator('[data-error-code="403"]')).toBeVisible()
  expect(deniedRequests).toEqual([])
})

test('无病案权限时不显示文件入口，两个旧链接均拒绝且不加载目录', async ({ page }) => {
  await storageSession(page, ['statistics:read'])
  const requests: string[] = []
  page.on('request', (request) => {
    if (/\/api\/v1\/(?:oss\/browser|nginx-browser)/.test(request.url())) { requests.push(request.url()) }
  })
  await page.goto('/statistics')
  const sidebar = page.getByRole('navigation', { name: '次导航' })
  const business = sidebar.getByRole('button', { name: '业务', exact: true })
  await expect(business).toBeVisible()
  if (await business.getAttribute('aria-expanded') !== 'true') { await business.click() }
  await expect(sidebar.getByRole('link', { name: /文件浏览/ })).toHaveCount(0)
  for (const path of ['/oss-browser', '/nginx-browser']) {
    await page.goto(path)
    await expect(page.locator('[data-error-code="403"]')).toBeVisible()
  }
  expect(requests).toEqual([])
})

for (const width of [1440, 1100, 390, 320]) {
  test(`文件来源切换不位移，OSS 管理操作紧随刷新且不溢出 ${width}px`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { enableMotion: false, pageTitleStyle: 'card' },
      menu: { mode: 'single' },
      layout: { enableMobileAdaptation: true },
    })))
    await page.setViewportSize({ width, height: 844 })
    await page.goto('/oss-browser')
    const sources = page.getByRole('radiogroup', { name: '存储来源' })
    const controls = page.locator('.storage-browser .source-bar')
    const refresh = controls.getByRole('button', { name: '刷新', exact: true })
    const check = page.getByRole('button', { name: '存储能力检测', exact: true })
    const config = page.getByRole('button', { name: '配置 OSS 存储', exact: true })
    await expect(refresh).toBeEnabled()
    await expect(check).toBeVisible()
    await expect(config).toBeVisible()
    const initial = (await sources.boundingBox())!
    const [refreshBox, checkBox, configBox] = await Promise.all([refresh, check, config].map(async button => (await button.boundingBox())!))
    expect(checkBox!.x).toBeGreaterThan(refreshBox!.x + refreshBox!.width)
    expect(configBox!.x).toBeGreaterThan(checkBox!.x + checkBox!.width)
    expect(Math.abs(checkBox!.y - refreshBox!.y)).toBeLessThanOrEqual(1)
    expect(Math.abs(configBox!.y - refreshBox!.y)).toBeLessThanOrEqual(1)
    expect(configBox!.x + configBox!.width).toBeLessThanOrEqual(width)
    await expect.poll(() => controls.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    await sources.getByText('Nginx', { exact: true }).click()
    await expect(sources.getByRole('radio', { name: 'Nginx' })).toBeChecked()
    await expect(refresh).toBeEnabled()
    await expect(check).toHaveCount(0)
    await expect(config).toHaveCount(0)
    for (const key of ['x', 'y', 'width', 'height'] as const) {
      await expect.poll(async () => Math.abs((await sources.boundingBox())![key] - initial[key])).toBeLessThanOrEqual(1)
    }
    await sources.getByText('OSS', { exact: true }).click()
    await expect(sources.getByRole('radio', { name: 'OSS' })).toBeChecked()
    await expect(controls.getByRole('button', { name: '配置 OSS 存储' })).toBeVisible()
  })
}

test('占满工作区时管理按钮仍可打开弹窗，关闭后保留占满状态', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/oss-browser')
  await page.getByRole('button', { name: '占满右侧内容区' }).click()
  const restore = page.getByRole('button', { name: '退出占满区域' })
  for (const [action, title] of [['存储能力检测', 'OSS 存储能力检测'], ['配置 OSS 存储', '配置 OSS 存储']] as const) {
    const button = page.locator('.source-bar').getByRole('button', { name: action, exact: true })
    await button.click()
    const dialog = page.getByRole('dialog', { name: title, exact: true })
    await expect(dialog).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(restore).toBeVisible()
  }
  await restore.click()
  await expect(page.getByRole('button', { name: '占满右侧内容区' })).toBeVisible()
})
