import { expect, test } from '@playwright/test'

test('另一标签页切换账号后迟到的资料不会覆盖新账号', async ({ context, page }) => {
  // Delay delivery to the application while retaining real shared browser storage.
  await page.addInitScript(() => {
    window.addEventListener('storage', event => event.stopImmediatePropagation())
  })
  await page.goto('/login')
  await expect.poll(() => page.evaluate(() => Boolean(document.querySelector('#app')?.children.length)), { timeout: 45_000 }).toBe(true)
  await page.evaluate(async () => {
    const userPath = '/src/store/modules/user.ts'
    const apiPath = '/src/api/modules/user.ts'
    const { useUserStore } = await import(/* @vite-ignore */ userPath)
    const { default: api } = await import(/* @vite-ignore */ apiPath)
    const store = useUserStore()
    store.setSession({ token: 'synthetic-old', user: { username: 'old-user' } })
    let resolve!: (value: unknown) => void
    api.permission = () => new Promise((done) => { resolve = done })
    ;(window as any).finishOldProfile = () => resolve({ data: { username: 'old-user' } })
    ;(window as any).oldProfileRequest = store.getPermissions()
  })

  const other = await context.newPage()
  await other.goto('/favicon.ico')
  await other.evaluate(() => {
    localStorage.setItem('mrr:auth:token', 'synthetic-new')
    localStorage.setItem('mrr:auth:profile', JSON.stringify({ username: 'new-user' }))
  })
  await page.evaluate(async () => {
    ;(window as any).finishOldProfile()
    await (window as any).oldProfileRequest
  })
  await expect.poll(() => other.evaluate(() => JSON.parse(localStorage.getItem('mrr:auth:profile') || '{}').username)).toBe('new-user')
})
