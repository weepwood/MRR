import { expect, test } from '@playwright/test'

test('退出失败立即隐藏病案，只在用户确认后重试注销', async ({ page }) => {
  const methods: string[] = []
  let contexts = 0
  await page.route('**/api/v1/external/archive/context**', (route) => {
    contexts++
    return route.fulfill({ json: { code: 200, data: {
      clientId: 'synthetic',
      externalUserId: 'test',
      allowDownload: false,
      expiresIn: 60,
      cases: [{ bah: '00009301' }],
    } } })
  })
  await page.route('**/api/v1/external/archive/images**', route => route.fulfill({ json: { code: 200, data: [] } }))
  let releaseFailure!: () => void
  const failure = new Promise<void>((resolve) => { releaseFailure = resolve })
  await page.route('**/api/v1/external/archive/logout', async (route) => {
    methods.push(route.request().method())
    const status = methods.length === 1 ? 503 : 200
    if (status === 503) { await failure }
    return route.fulfill({ status, json: { code: status, message: 'synthetic-detail' } })
  })
  await page.goto('/archive?external=ticket&bah=00009301')
  await expect(page.getByRole('main').getByRole('heading', { level: 1, name: '外部影像档案袋' })).toHaveCount(1)
  await expect(page.getByRole('button', { name: '退出调阅' })).toHaveCount(0)
  await page.keyboard.press('Alt+Shift+x')
  await expect(page).toHaveURL(/\/archive\/external\?exit=1$/)
  try {
    const exit = page.getByRole('main')
    await expect(exit.getByRole('heading', { level: 1, name: '退出外部调阅' })).toHaveCount(1)
    await expect(exit.getByRole('status').getByText('正在退出外部调阅')).toBeVisible()
    await expect(page.locator('.archive-page')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '重试退出' })).toHaveCount(0)
  }
  finally {
    releaseFailure()
  }
  await expect(page.getByText('尚未确认退出')).toBeVisible()
  await expect(page.locator('body')).not.toContainText(/00009301|synthetic-detail/)
  expect(methods).toEqual(['POST'])
  await page.getByRole('button', { name: '重试退出' }).click()
  await expect(page.getByText('已退出外部调阅')).toBeVisible()
  await page.reload()
  await expect(page.getByText('无法确认退出状态')).toBeVisible()
  expect(methods).toEqual(['POST', 'POST'])
  expect(contexts).toBe(1)
})

test('演示服务无法确认外调注销，不签发 Cookie 或返回成功回执', async ({ request }) => {
  const response = await request.post('/proxy/api/v1/external/archive/logout')
  expect(response.status()).toBe(503)
  expect(response.headers()['set-cookie']).toBeUndefined()
  expect(await response.json()).toMatchObject({ code: 503 })
})

test('从外调返回内部入口再后退时重新核验，过期会话不恢复影像', async ({ page }) => {
  let expired = false
  let images = 0
  await page.route('**/api/v1/external/archive/context**', route => expired
    ? route.fulfill({ status: 401, json: { code: 401, message: '合成会话已过期' } })
    : route.fulfill({ json: { code: 200, data: {
        clientId: 'synthetic',
        externalUserId: 'test',
        allowDownload: false,
        expiresIn: 60,
        cases: [{ bah: '00009301' }],
      } } }))
  await page.route('**/api/v1/external/archive/images**', (route) => {
    images++
    return route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.goto('/archive?id=external-ticket&bah=00009301')
  await expect(page.locator('.archive-page')).toHaveAttribute('aria-keyshortcuts', 'Alt+Shift+X')
  await expect.poll(() => images).toBeGreaterThan(0)
  await page.goto('/archive/embed')
  await expect(page.getByRole('main')).toHaveCount(1)
  await expect(page.getByRole('main').getByRole('heading', { level: 1, name: '影像档案袋' })).toHaveCount(1)
  await expect(page.locator('.archive-page')).toBeVisible()
  await expect(page.getByRole('button', { name: '退出调阅' })).toHaveCount(0)
  await expect(page.locator('html')).not.toHaveAttribute('data-mrr-access-mode', 'external-ticket')
  expired = true
  const prior = images
  await page.goBack()
  await expect(page.getByText('无法访问影像档案袋')).toBeVisible()
  await expect(page.locator('.archive-page')).toHaveCount(0)
  await expect(page.locator('html')).not.toHaveAttribute('data-mrr-access-mode', 'external-ticket')
  expect(images).toBe(prior)
})

test('外调指定记录不在当前授权内时停止调阅，不展示另一份病案', async ({ page }) => {
  let images = 0
  await page.route('**/api/v1/external/archive/context**', route => route.fulfill({ json: { code: 200, data: {
    clientId: 'synthetic',
    externalUserId: 'test',
    allowDownload: false,
    expiresIn: 60,
    cases: [{ bah: '00009301', sjh: '000002' }],
  } } }))
  await page.route('**/api/v1/external/archive/images**', (route) => {
    images++
    return route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.goto('/archive?external=ticket&bah=00009301&sjh=000001')
  await expect(page.getByText('未能确认指定的住院记录，请从外部系统重新发起访问')).toBeVisible()
  await expect(page.locator('.archive-page')).toHaveCount(0)
  await expect(page.locator('body')).not.toContainText('000002')
  expect(images).toBe(0)
})
