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
