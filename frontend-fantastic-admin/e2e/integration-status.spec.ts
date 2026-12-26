import { expect, test } from '@playwright/test'

test('集成状态不完整时提示重试，恢复后展示有效状态', async ({ page }) => {
  let complete = false
  await page.route('**/api/v1/integration/archive/status*', async (route) => {
    const data = complete
      ? { enabled: false, requestIp: '127.0.0.1', clients: [], ticketTtlSeconds: 90, sessionTtlSeconds: 1800, timestampToleranceSeconds: 300, maxArchivesPerTicket: 100 }
      : { enabled: false }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/auth-test')
  await page.getByRole('tab', { name: '外部影像票据', exact: true }).click()
  const error = page.getByText('集成状态响应不完整，请检查接口后重试', { exact: true })
  await expect(error).toBeVisible()
  for (const name of ['允许下载', '使用手工签名']) {
    const control = page.getByRole('switch', { name, exact: true })
    await expect(page.locator('.el-switch').filter({ has: control })).toBeVisible()
    await control.focus()
    await expect(control).toBeFocused()
  }
  await expect(page.getByRole('textbox', { name: 'X-MRR-Signature', exact: true })).toBeVisible()
  const meta = page.locator('.status-meta')
  await expect(meta.locator('span')).toHaveText(['状态接口 HTTP：200', 'Ticket：—', 'Session：—', '时间容差：—', '单次最多：—'])
  complete = true
  await page.getByRole('button', { name: '检查后端配置', exact: true }).click()
  await expect(page.getByText('外部系统集成未启用', { exact: true })).toBeVisible()
  await expect(error).toHaveCount(0)
  await expect(meta.locator('span')).toHaveText(['状态接口 HTTP：200', 'Ticket：90 秒', 'Session：1800 秒', '时间容差：±300 秒', '单次最多：100 份'])
  for (const width of [375, 1440]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => page.evaluate(() => {
      const blocks = document.querySelectorAll('.test-context, .check-item, .external-stack .el-card__body, .request-form, .config-panel')
      return Array.from(blocks).filter(el => el.scrollWidth > el.clientWidth + 1).map(el => el.className)
    })).toEqual([])
  }
  const help = page.locator('.setup-help')
  await help.locator('summary').click()
  await expect(help.locator('p')).toBeVisible()
  await expect(page.locator('.test-context')).toContainText('2 / 30')
})

test('认证测试台窄屏五个页签可直接操作，令牌操作与发送分组', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 844 })
  await page.goto('/auth-test')
  const tabs = page.getByRole('tablist', { name: '认证接口测试视图' })
  await expect(tabs.getByRole('tab')).toHaveCount(5)
  for (const name of ['外部影像票据', '内部登录与 JWT', '受保护接口调试', 'OSS 检查', '请求记录']) {
    const tab = tabs.getByRole('tab', { name, exact: true })
    await expect(tab).toBeInViewport({ ratio: 0.99 })
    await tab.click()
    await expect(tab).toHaveAttribute('aria-selected', 'true')
    // 非浮动滚动条会占用视口宽度，按实际可用区域检查横向溢出。
    await expect.poll(() => page.locator('html').evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
    if (name === '受保护接口调试') {
      await expect(page.locator('.token-options').getByRole('button', { name: '使用当前 Token' })).toBeVisible()
      await expect(page.locator('.send-actions').getByRole('button', { name: '发送请求' })).toBeVisible()
    }
  }
})

test('测试令牌未通过身份核验时保留当前会话', async ({ page }) => {
  await page.goto('/auth-test')
  await page.getByRole('tab', { name: '内部登录与 JWT' }).click()
  const context = page.locator('.test-context')
  const account = context.locator('dd').first()
  const before = (await account.textContent())!.trim()
  await page.route('**/api/v1/auth/me', route => route.fulfill({ status: 401, json: { code: 401, message: '合成会话失效' } }))
  await page.getByPlaceholder('登录成功后自动填入，也可手动粘贴').fill('synthetic-session')
  await page.getByRole('button', { name: '应用到当前会话' }).click()
  await expect(page.getByText('无法确认测试账号，已保留当前会话')).toBeVisible()
  await expect(account).toHaveText(before)
  await expect(page.getByRole('tab', { name: '内部登录与 JWT' })).toHaveAttribute('aria-selected', 'true')
  await expect(page).toHaveURL(/auth-test/)
})
