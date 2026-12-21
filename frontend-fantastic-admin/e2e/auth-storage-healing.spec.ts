import { expect, test } from '@playwright/test'

test.use({ storageState: 'e2e/.auth/anonymous.json' })

async function installLegacySession(page: import('@playwright/test').Page, values: Record<string, string>) {
  await page.addInitScript((entries) => {
    localStorage.clear()
    for (const [key, value] of Object.entries(entries)) {
      localStorage.setItem(key, value)
    }
  }, values)
}

test.describe('登录状态迁移与自愈', () => {
  test.beforeEach(async ({ page }) => {
    await page.route('**/api/v1/public/status/developer-mode', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { enabled: false, accessMode: 'DISABLED' } }),
      })
    })
  })

  test('匿名访问旧身份证深链时不把标识带入登录地址', async ({ page }) => {
    await installLegacySession(page, { 'mrr:demo:logged-out': '1' })
    await page.goto('/idcard/SYNTHETIC-A?from=SYNTHETIC-B')
    await expect(page).toHaveURL(/\/login/)
    expect(new URL(page.url()).searchParams.get('redirect')).toBe('/idcard')
    expect(page.url()).not.toContain('SYNTHETIC')
  })

  test('旧版强制改密与权限在服务端验证前不会成为最终状态', async ({ page }) => {
    await installLegacySession(page, {
      token: 'legacy-token',
      profile: JSON.stringify({
        username: 'doctor',
        mustChangePassword: true,
        permissions: ['stale:permission'],
      }),
      permissions: JSON.stringify(['stale:permission']),
    })
    await page.route('**/api/v1/auth/me', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            id: 20,
            username: 'doctor',
            displayName: '测试医生',
            status: 'active',
            mustChangePassword: false,
            permissions: ['record:read'],
          },
        }),
      })
    })

    await page.goto('/records', { waitUntil: 'domcontentloaded' })

    await expect(page).toHaveURL(/\/records/)
    await expect.poll(() => page.evaluate(() => localStorage.getItem('mrr:auth:token'))).toBe('legacy-token')
    // 旧键迁移（写入 mrr:auth:token）与「服务端校验后用 /api/v1/auth/me 的结果覆盖
    // profile 与权限」是两拍异步写入。只等迁移完成就断言 profile，会读到尚未被服务端
    // 结果覆盖的旧值（mustChangePassword 仍为 true），因此这里等到服务端结果真正落盘。
    await expect.poll(() => page.evaluate(() => {
      const profile = JSON.parse(localStorage.getItem('mrr:auth:profile') || '{}')
      return profile.mustChangePassword
    })).toBe(false)
    await expect.poll(
      () => page.evaluate(() => JSON.parse(localStorage.getItem('mrr:auth:permissions') || '[]')),
    ).toEqual(['record:read'])
    const state = await page.evaluate(() => ({
      token: localStorage.getItem('mrr:auth:token'),
      legacyToken: localStorage.getItem('token'),
      profile: JSON.parse(localStorage.getItem('mrr:auth:profile') || '{}'),
      permissions: JSON.parse(localStorage.getItem('mrr:auth:permissions') || '[]'),
    }))
    expect(state.token).toBe('legacy-token')
    expect(state.legacyToken).toBeNull()
    expect(state.profile.mustChangePassword).toBe(false)
    expect(state.permissions).toEqual(['record:read'])
  })

  test('401 会清理新旧认证键但保留记住用户名和业务偏好', async ({ page }) => {
    await installLegacySession(page, {
      'token': 'expired-token',
      'profile': JSON.stringify({ username: 'doctor' }),
      'permissions': '[]',
      'login_account': 'doctor',
      'mrr:archive:preference': 'keep-me',
      'MRR-ADMIN:archive-selection:synthetic': '["1"]',
      'MRR-ADMIN:archive-image-versions': '{"synthetic":1}',
    })
    await page.route('**/api/v1/auth/me', async (route) => {
      await route.fulfill({
        status: 401,
        contentType: 'application/json',
        body: JSON.stringify({ code: 'UNAUTHORIZED', message: 'Token 已失效' }),
      })
    })

    await page.goto('/records', { waitUntil: 'domcontentloaded' })
    await expect(page).toHaveURL(/\/login/, { timeout: 15_000 })

    const state = await page.evaluate(() => ({
      token: localStorage.getItem('mrr:auth:token'),
      legacyToken: localStorage.getItem('token'),
      profile: localStorage.getItem('mrr:auth:profile'),
      rememberedAccount: localStorage.getItem('mrr:login:remembered-account'),
      businessPreference: localStorage.getItem('mrr:archive:preference'),
      selection: localStorage.getItem('MRR-ADMIN:archive-selection:synthetic'),
      imageVersions: localStorage.getItem('MRR-ADMIN:archive-image-versions'),
    }))
    expect(state.token).toBeNull()
    expect(state.legacyToken).toBeNull()
    expect(state.profile).toBeNull()
    expect(state.rememberedAccount).toBe('doctor')
    expect(state.businessPreference).toBe('keep-me')
    expect(state.selection).toBeNull()
    expect(state.imageVersions).toBeNull()
  })

  test('认证服务 503 时保留候选 Token 并进入可恢复登录状态', async ({ page }) => {
    await page.addInitScript(() => {
      const original = console.error.bind(console)
      console.error = (...args: unknown[]) => {
        if (args.some(arg => typeof arg === 'string' && arg.includes('Session verification unavailable'))) {
          document.documentElement.dataset.sessionLog = typeof args.at(-1)
        }
        original(...args)
      }
    })
    await installLegacySession(page, {
      'token': 'candidate-token',
      'profile': JSON.stringify({ username: 'doctor', mustChangePassword: true }),
      'permissions': JSON.stringify(['stale:permission']),
      'mrr:archive:preference': 'keep-me',
    })
    await page.route('**/api/v1/auth/me', async (route) => {
      await route.fulfill({
        status: 503,
        contentType: 'application/json',
        body: JSON.stringify({ code: 'AUTH_SERVICE_UNAVAILABLE', message: '认证服务暂时不可用' }),
      })
    })

    await page.goto('/records', { waitUntil: 'domcontentloaded' })
    await expect(page).toHaveURL(/\/login/, { timeout: 15_000 })
    expect(new URL(page.url()).searchParams.get('session')).toBe('unavailable')

    const state = await page.evaluate(() => ({
      token: localStorage.getItem('mrr:auth:token'),
      legacyToken: localStorage.getItem('token'),
      businessPreference: localStorage.getItem('mrr:archive:preference'),
    }))
    expect(await page.locator('html').getAttribute('data-session-log')).toBe('number')
    expect(state.token).toBe('candidate-token')
    expect(state.legacyToken).toBeNull()
    expect(state.businessPreference).toBe('keep-me')
  })
})

for (const replacement of ['synthetic-b', '']) {
  test(`另一标签页${replacement ? '更换账号' : '退出'}后当前页失效且不覆盖共享存储`, async ({ page, context }) => {
    await context.route('**/api/v1/public/status/developer-mode', route => route.fulfill({ json: { code: 200, data: { enabled: false, accessMode: 'DISABLED' } } }))
    await context.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: { username: 'synthetic-a', roleCode: 'OPERATOR', permissions: ['log:read'], status: 'active', mustChangePassword: false } } }))
    await installLegacySession(page, { token: 'synthetic-a', profile: '{}', permissions: '[]' })
    await page.goto('/logs')
    await expect(page.getByRole('heading', { name: '日志管理' })).toBeVisible()
    let logoutRequests = 0
    await page.route('**/api/v1/auth/logout', (route) => {
      logoutRequests++
      return route.fulfill({ json: { code: 200 } })
    })
    await page.locator('.account-area .account-trigger').click()
    await page.getByRole('menuitem', { name: '退出登录' }).click()
    const oldConfirmation = page.getByRole('dialog', { name: '确认退出登录？' })
    await expect(oldConfirmation).toBeVisible()
    const other = await context.newPage()
    try {
      await other.goto('/login')
      await other.evaluate((value) => {
        if (value) {
          localStorage.setItem('mrr:auth:token', value)
        }
        else { localStorage.removeItem('mrr:auth:token') }
      }, replacement)
      await expect(page).toHaveURL(/\/login/)
      await expect(page.getByRole('heading', { name: '日志管理' })).toHaveCount(0)
      await expect(oldConfirmation).toHaveCount(0)
      expect(logoutRequests).toBe(0)
      await expect.poll(() => other.evaluate(() => localStorage.getItem('mrr:auth:token'))).toBe(replacement || null)
    }
    finally { await other.close() }
  })
}
