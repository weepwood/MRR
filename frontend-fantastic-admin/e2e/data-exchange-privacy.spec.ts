import { expect, test } from '@playwright/test'

test('患者 CSV 使用请求体传递关键词并正常交付文件', async ({ page }) => {
  const keyword = 'synthetic-private-export'
  const sensitiveUrls: string[] = []
  page.on('request', (request) => { if (request.url().includes(keyword)) { sensitiveUrls.push(request.url()) } })
  await page.route('**/api/v1/data-exchange/patients/export/csv', async (route) => {
    expect(route.request().method()).toBe('POST')
    expect(new URL(route.request().url()).search).toBe('')
    expect(route.request().postDataJSON()).toEqual({ keyword })
    await route.fulfill({ json: { code: 200, message: 'success', data: { text: '\uFEFFbah,name\nSYNTHETIC,Test\n', name: 'mrr-demo-patients.csv' } } })
  })
  await page.goto('/data-exchange?dataset=patients', { waitUntil: 'domcontentloaded' })
  await page.getByRole('textbox', { name: '病案号 / 姓名 / 身份证号 / 科室' }).fill(keyword)
  const pending = page.waitForEvent('download')
  await page.getByRole('button', { name: '导出 CSV', exact: true }).click()
  const download = await pending
  expect(download.suggestedFilename()).toMatch(/^mr_patient-.*\.csv$/)
  expect(await download.failure()).toBeNull()
  expect(sensitiveUrls).toEqual([])
})
