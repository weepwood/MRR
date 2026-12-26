import { expect, test } from '@playwright/test'
import { trackResizeErrors } from './helpers/resize-errors'

test('退出档案页面后清理病案本地状态并保留偏好', async ({ page }) => {
  await page.route('**/api/v1/img/search?**', route => route.fulfill({ json: { code: 200, data: [{ id: 94001, bah: '00009401', sjh: '', filename: 'synthetic.png', btype: 3, pages: 1, uploadFlag: 1, img_url: '/synthetic.png' }] } }))
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.goto('/archive/embed?bah=00009401')
  await expect(page.locator('.archive-bottom-actions')).toBeVisible({ timeout: 30_000 })
  await page.locator('.thumb-item').first().hover()
  await page.locator('.thumb-check').first().click()
  await expect.poll(() => page.evaluate(() => Object.keys(localStorage).some(key => key.startsWith('MRR-ADMIN:archive-selection:')))).toBe(true)
  await page.evaluate(() => {
    localStorage.setItem('MRR-ADMIN:archive-image-versions', '{"synthetic":1}')
    localStorage.setItem('MRR-ADMIN:archive-search-history:v1', '["synthetic"]')
    localStorage.setItem('mrr:archive:preference', 'keep')
  })
  await page.locator('.account-area .account-trigger').click()
  await page.getByRole('menuitem', { name: '退出登录' }).click()
  await page.getByRole('dialog', { name: '确认退出登录？' }).getByRole('button', { name: '退出登录', exact: true }).click()
  await expect(page).toHaveURL(/\/login/)
  expect(page.url()).not.toContain('00009401')
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  const result = await page.evaluate(() => ({
    remaining: Object.keys(localStorage).filter(key => key.startsWith('MRR-ADMIN:archive-selection:') || key === 'MRR-ADMIN:archive-image-versions' || key === 'MRR-ADMIN:archive-search-history:v1'),
    preference: localStorage.getItem('mrr:archive:preference'),
  }))
  expect(result.remaining).toEqual([])
  expect(result.preference).toBe('keep')
})

test('退出后晚到的影像刷新不重建本地病案状态', async ({ page }) => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  let settle!: () => void
  const settled = new Promise<void>((resolve) => { settle = resolve })
  let releaseGuard!: () => void
  const guardGate = new Promise<void>((resolve) => { releaseGuard = resolve })
  let guardStarted!: () => void
  const guardPending = new Promise<void>((resolve) => { guardStarted = resolve })
  let requests = 0
  await page.route('**/api/v1/img/search?**', async (route) => {
    requests++
    if (requests > 1) { await gate }
    await route.fulfill({ json: { code: 200, data: [{ id: 94001, bah: '00009401', sjh: '', filename: 'synthetic.png', btype: 3, pages: 1, uploadFlag: 1, img_url: '/synthetic.png' }] } }).catch(() => {})
    if (requests > 1) { settle() }
  })
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: { code: 200, data: [] } }))
  try {
    await page.goto('/archive/embed?bah=00009401')
    await expect(page.locator('.archive-bottom-actions')).toBeVisible({ timeout: 30_000 })
    await page.getByRole('button', { name: '刷新', exact: true }).click()
    await expect.poll(() => requests).toBeGreaterThan(1)
    await page.locator('.account-area .account-trigger').click()
    await page.getByRole('menuitem', { name: '退出登录' }).click()
    // 直接暂停登录导航，避免依赖开发模式探测的缓存、轮询和超时。
    await page.exposeFunction('holdLoginNavigation', async () => {
      guardStarted()
      await guardGate
    })
    await page.evaluate(() => {
      // Vite 热更新后无版本的动态导入可能创建第二个路由，只拦截已挂载应用的导航。
      const root = document.querySelector<HTMLElement & { __vue_app__?: import('vue').App }>('#app')
      const router = root?.__vue_app__?.config.globalProperties.$router
      if (!router || router.currentRoute.value.path !== '/archive/embed') {
        throw new Error('未找到当前档案袋页面的路由')
      }
      router.beforeEach(async (to) => {
        if (to.name === 'login') {
          await (window as Window & { holdLoginNavigation: () => Promise<void> }).holdLoginNavigation()
        }
      })
    })
    await page.getByRole('dialog', { name: '确认退出登录？' }).getByRole('button', { name: '退出登录', exact: true }).click({ noWaitAfter: true })
    await guardPending
    // 此时权限已失效，旧影像控件应隐藏，但登录跳转尚未提交。
    await expect(page).toHaveURL(/\/archive\/embed/)
    await expect(page.locator('.archive-bottom-actions')).toHaveCount(0)
    await expect.poll(() => page.evaluate(() => localStorage.getItem('mrr:auth:token'))).toBeNull()
    release()
    await settled
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    expect(await page.evaluate(() => localStorage.getItem('MRR-ADMIN:archive-image-versions'))).toBeNull()
    expect(await page.evaluate(() => Object.keys(localStorage).filter(key => key.startsWith('MRR-ADMIN:archive-selection:')))).toEqual([])
    releaseGuard()
    await expect(page).toHaveURL(/\/login/)
  }
  finally { release(); releaseGuard() }
})

test('沉浸式父布局在桌面和窄屏切换后退出时恢复普通页面', async ({ page }) => {
  const resizeErrors = await trackResizeErrors(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.goto('/archive/embed?bah=00800001')
  await expect(page.locator('body')).toHaveClass(/archive-immersive/)
  const shell = page.locator('.layout .wrapper .main-container')
  const main = shell.locator('.main')
  await expect(shell).toBeVisible()
  await expect(shell.locator('.toolbar-container')).toBeHidden()
  await expect(main).toHaveCSS('padding-top', '0px')
  await expect(main).toHaveCSS('overflow-y', 'hidden')
  await expect(page.locator('.thumb-item').first()).toBeVisible()
  for (const width of [1100, 760, 390, 1440]) {
    await page.setViewportSize({ width, height: 900 })
    await page.evaluate(async () => {
      for (let frame = 0; frame < 4; frame++) { await new Promise(requestAnimationFrame) }
    })
    await expect(main).toHaveCSS('overflow-y', width <= 1100 ? 'visible' : 'hidden')
    await expect(shell).toHaveCSS('overflow-y', width <= 1100 ? 'visible' : 'hidden')
    await expect(main).toHaveCSS('padding-top', '0px')
    await expect(page.locator('.archive-page')).toBeVisible()
  }
  expect(resizeErrors).toEqual([])
  const nav = page.getByRole('navigation', { name: '次导航' })
  const system = nav.getByRole('button', { name: '系统', exact: true })
  const users = nav.getByRole('link', { name: '用户管理', exact: true })
  if (!await users.isVisible()) { await system.click() }
  await users.click()
  await expect(page).toHaveURL(/\/users$/)
  await expect(page.locator('body')).not.toHaveClass(/archive-immersive/)
  await expect(shell.locator('.toolbar-container')).toBeVisible()
  await expect.poll(() => main.evaluate(el => Number.parseFloat(getComputedStyle(el).paddingTop))).toBeGreaterThan(0)
})

test('编辑未提交的编号不改变当前选页或覆盖其他档案的选择', async ({ page }) => {
  await page.route('**/other.png*', route => route.fulfill({
    contentType: 'image/svg+xml',
    body: '<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"/>',
  }))
  await page.route('**/api/v1/img/search?**', route => route.fulfill({ json: { code: 200, data: [
    new URL(route.request().url()).searchParams.get('bah') === '00009402'
      ? { id: 94002, bah: '00009402', sjh: '', filename: 'other.png', btype: 3, pages: 1, uploadFlag: 1, img_url: '/other.png' }
      : { id: 94001, bah: '00009401', sjh: '', filename: 'synthetic.png', btype: 3, pages: 1, uploadFlag: 1, img_url: '/synthetic.png' },
  ] } }))
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.goto('/archive/embed?bah=00009401')
  await page.locator('.thumb-item').first().hover()
  await page.locator('.thumb-check').first().click()
  const selected = page.locator('.archive-selection-actions')
  await expect(selected).toContainText('已选 1 张')
  const other = 'MRR-ADMIN:archive-selection:00009402:none'
  await page.evaluate(key => localStorage.setItem(key, '["94002"]'), other)
  await page.locator('input[name="archive-bah"]').fill('00009402')
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => resolve())))
  expect(await page.evaluate(key => localStorage.getItem(key), other)).toBe('["94002"]')
  await expect(selected).toContainText('已选 1 张')
  await page.locator('input[name="archive-bah"]').press('Enter')
  await expect(page).toHaveURL(/bah=00009402/)
  await expect(page.locator('.thumb-item img').first()).toHaveAttribute('src', /other\.png/)
  await expect(selected).toContainText('已选 1 张')
  expect(await page.evaluate(() => localStorage.getItem('MRR-ADMIN:archive-selection:00009401:none'))).toBe('["94001"]')
})
