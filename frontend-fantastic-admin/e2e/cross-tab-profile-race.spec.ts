import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

test('另一标签页切换账号后迟到的资料不会覆盖新账号', async ({ context, page }) => {
  // Delay delivery to the application while retaining real shared browser storage.
  await page.addInitScript(() => {
    window.addEventListener('storage', event => event.stopImmediatePropagation())
  })
  await page.goto('/login')
  await expect(page.locator('.login-page')).toBeVisible()
  const other = await context.newPage()
  await other.goto('/favicon.ico')

  // 在真实请求进入浏览器后切换账号，不依赖 Vite 动态导入与应用拿到同一个 API 模块实例。
  let switched = false
  await page.route('**/api/v1/auth/me', async (route) => {
    await other.evaluate(() => {
      localStorage.setItem('mrr:auth:token', 'synthetic-new')
      localStorage.setItem('mrr:auth:profile', JSON.stringify({ username: 'new-user' }))
    })
    switched = true
    await route.fulfill({ json: { code: 200, data: { username: 'late-old-profile' } } })
  })
  const account = await page.evaluate(async () => {
    const userPath = '/src/store/modules/user.ts'
    const { useUserStore } = await import(/* @vite-ignore */ userPath)
    const store = useUserStore()
    store.setSession({ token: 'synthetic-old', user: { username: 'old-user' } })
    await store.getPermissions()
    return store.profile.username
  })
  expect(switched).toBe(true)
  expect(account).not.toBe('late-old-profile')
  expect(await other.evaluate(() => localStorage.getItem('mrr:auth:token'))).toBe('synthetic-new')
  expect(await other.evaluate(() => JSON.parse(localStorage.getItem('mrr:auth:profile') || '{}').username)).toBe('new-user')
})

test('共享令牌替换但事件未送达时，旧请求不能返回业务数据或清除新会话', async ({ context, page }) => {
  await page.addInitScript(() => {
    window.addEventListener('storage', event => event.stopImmediatePropagation())
  })
  await page.goto('/login')
  await expect.poll(() => page.evaluate(() => Boolean(document.querySelector('#app')?.children.length)), { timeout: 45_000 }).toBe(true)
  await page.evaluate(async () => {
    const storePath = '/src/store/modules/user.ts'
    const apiPath = '/src/api/index.ts'
    const { useUserStore } = await import(/* @vite-ignore */ storePath)
    const { default: api } = await import(/* @vite-ignore */ apiPath)
    const store = useUserStore()
    store.setSession({ token: 'synthetic-old', user: { username: 'old-user' } })
    ;(window as any).oldResponse = api.get('/api/v1/logs/search', {
      skipResponseMetrics: true,
      skipGlobalError: true,
      adapter: (config: unknown) => new Promise((resolve) => {
        ;(window as any).finishOldResponse = () => resolve({ config, status: 200, statusText: 'OK', headers: {}, data: { code: 200, data: ['synthetic-old-data'] } })
      }),
    }).then(() => 'resolved', (error: { code?: string }) => error.code)
    ;(window as any).logoutOldSession = () => store.requestLogout()
  })
  await expect.poll(() => page.evaluate(() => typeof (window as any).finishOldResponse)).toBe('function')
  const other = await context.newPage()
  try {
    await other.goto('/favicon.ico')
    await other.evaluate(() => {
      localStorage.setItem('mrr:auth:token', 'synthetic-new')
      localStorage.setItem('mrr:auth:profile', JSON.stringify({ username: 'new-user' }))
    })
    const result = await page.evaluate(async () => {
      ;(window as any).finishOldResponse()
      return (window as any).oldResponse
    })
    expect(result).toBe('ERR_CANCELED')
    await page.evaluate(() => (window as any).logoutOldSession())
    const shared = await other.evaluate(() => ({
      token: localStorage.getItem('mrr:auth:token'),
      username: JSON.parse(localStorage.getItem('mrr:auth:profile') || '{}').username,
    }))
    expect(shared).toEqual({ token: 'synthetic-new', username: 'new-user' })
  }
  finally { await other.close() }
})
