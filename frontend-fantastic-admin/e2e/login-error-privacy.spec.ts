import { expect, test } from '@playwright/test'

test.use({ storageState: 'e2e/.auth/anonymous.json' })

for (const failure of ['unauthorized', 'network'] as const) {
  test(`登录${failure === 'unauthorized' ? '被拒绝' : '网络失败'}时不向控制台泄露请求内容`, async ({ page }) => {
    const marker = 'synthetic-only-login-value'
    await page.addInitScript(() => {
      const target = window as typeof window & { __testConsoleErrors?: unknown[][] }
      target.__testConsoleErrors = []
      const original = console.error.bind(console)
      console.error = (...args: unknown[]) => {
        target.__testConsoleErrors!.push(args)
        original(...args)
      }
    })
    await page.route('**/api/v1/auth/login', (route) => {
      if (failure === 'network') {
        return route.abort('failed')
      }
      return route.fulfill({ status: 401, json: { code: 401, message: '登录信息错误' } })
    })

    await page.goto('/login')
    await page.getByRole('textbox', { name: '用户名' }).fill('synthetic-user')
    await page.getByLabel('密码', { exact: true }).fill(marker)
    await page.getByRole('button', { name: '登录系统' }).click()
    await expect(page.getByText(failure === 'network' ? '登录失败，请重试' : '登录信息错误')).toBeVisible()
    await expect(page.getByRole('button', { name: '登录系统' })).toBeEnabled()

    const result = await page.evaluate((value) => {
      const logs = (window as typeof window & { __testConsoleErrors?: unknown[][] }).__testConsoleErrors ?? []
      const seen = new WeakSet<object>()
      function containsMarker(input: unknown, depth: number): boolean {
        if (typeof input === 'string') { return input.includes(value) }
        if (!input || typeof input !== 'object' || depth > 8 || seen.has(input)) { return false }
        seen.add(input)
        return Object.values(input).some(item => containsMarker(item, depth + 1))
      }
      return {
        loginErrorLogged: logs.some(args => args.some(arg => typeof arg === 'string' && arg.includes('Login failed:'))),
        leaked: logs.some(args => containsMarker(args, 0)),
      }
    }, marker)
    expect(result.loginErrorLogged).toBe(true)
    expect(result.leaked).toBe(false)
  })
}
