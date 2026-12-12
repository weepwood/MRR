import { expect, test } from '@playwright/test'

test('监控完整状态页打开同一条时间轴，展开分钟明细复用已取得的样本', async ({ page, context }) => {
  let minuteReads = 0
  await context.route(/\/api\/v1\/public\/status\/minutes(?:\?|$)/, async (route) => {
    minuteReads++
    await route.fallback()
  })
  await page.goto('/monitoring')
  await page.setViewportSize({ width: 390, height: 844 })
  const availability = page.getByRole('region', { name: '服务可用性状态', exact: true })
  await availability.scrollIntoViewIfNeeded()
  const statusTab = context.waitForEvent('page')
  await availability.getByRole('link', { name: '完整状态页', exact: true }).click()
  const status = await statusTab
  await expect(status).toHaveURL(/\/status$/)
  await expect(status.locator('.day-cell')).toHaveCount(90)
  await expect(status.locator('.availability-track svg')).toBeVisible()
  const minuteDetails = status.locator('.minute-history-card button[aria-expanded]')
  await expect(minuteDetails).toHaveAttribute('aria-expanded', 'false')
  await expect(status.locator('.minute-cell')).toHaveCount(0)
  expect(minuteReads).toBe(1)

  await minuteDetails.focus()
  await minuteDetails.press('Enter')
  await expect(minuteDetails).toHaveAttribute('aria-expanded', 'true')
  await expect(status.locator('.minute-cell')).toHaveCount(1440)
  await minuteDetails.press('Enter')
  await expect(status.locator('.minute-cell')).toHaveCount(0)
  expect(minuteReads).toBe(1)
})
