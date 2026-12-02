import { expect, test } from '@playwright/test'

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
    await page.route('**/api/v1/public/status/developer-mode', async (route) => {
      guardStarted()
      await guardGate
      await route.fulfill({ json: { code: 200, data: { enabled: false, accessMode: 'DISABLED' } } }).catch(() => {})
    })
    await page.evaluate(async () => {
      const modulePath = '/src/api/modules/developer-mode.ts'
      const module = await import(/* @vite-ignore */ modulePath)
      module.clearDeveloperModeProbeCache()
    })
    await page.getByRole('dialog', { name: '确认退出登录？' }).getByRole('button', { name: '退出登录', exact: true }).click({ noWaitAfter: true })
    await guardPending
    expect(await page.evaluate(() => localStorage.getItem('mrr:auth:token'))).toBeNull()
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
