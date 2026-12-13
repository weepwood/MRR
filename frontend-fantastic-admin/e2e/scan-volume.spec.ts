import { expect, test } from '@playwright/test'

test('旧版扫描 CSV 仍可下载，但不能凭行数继续分卷', async ({ page }) => {
  await page.goto('/data-exchange?dataset=scan')
  const button = page.getByRole('button', { name: '导出 CSV', exact: true })
  await expect(button).toBeEnabled()
  const received = page.waitForEvent('download')
  await button.click()
  const csv = await received
  expect(csv.suggestedFilename()).toMatch(/^mr_scan-.*\.csv$/)
  expect(await csv.failure()).toBeNull()
  await expect(page.getByText(/未返回分卷信息/)).toBeVisible()
  await expect(page.getByRole('button', { name: '导出下一卷' })).toHaveCount(0)
})
