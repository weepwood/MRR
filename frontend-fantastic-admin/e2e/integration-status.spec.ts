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
  complete = true
  await page.getByRole('button', { name: '检查后端配置', exact: true }).click()
  await expect(page.getByText('外部系统集成未启用', { exact: true })).toBeVisible()
  await expect(error).toHaveCount(0)
})
