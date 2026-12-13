import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'

test('仅用合成回执：患者校验不显示预计新增零，确认后不重复写入', async ({ page }) => {
  const writes: boolean[] = []
  await page.route('**/api/v1/data-exchange/patients/import**', async (route) => {
    const body = route.request().postDataBuffer()?.toString() || ''
    const dryRun = body.includes('name="dryRun"\r\n\r\ntrue')
    writes.push(!dryRun)
    await route.fulfill({
      json: {
        code: 200,
        message: 'success',
        data: {
          dataset: 'MR_PATIENT',
          dryRun,
          canImport: true,
          validRows: 1,
          totalRows: 1,
          insertedRows: dryRun ? 0 : 1,
          updatedRows: 0,
          duplicateRows: 0,
          errorRows: 0,
          errors: [],
        },
      },
    })
  })
  await page.goto('/data-exchange?dataset=patients')
  const panel = page.locator('.dataset-card:visible').first()
  await panel.locator('input[type=file]').setInputFiles({ name: 'synthetic.csv', mimeType: 'text/csv', buffer: Buffer.from('synthetic') })
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const commit = panel.getByRole('button', { name: '确认导入', exact: true })
  await expect(commit).toBeEnabled()
  await expect(panel).not.toContainText('预计新增')
  await commit.click()
  const dialog = page.getByRole('dialog', { name: '确认正式导入' })
  await expect(dialog).toContainText('有效唯一行 1 条')
  await expect(dialog).not.toContainText('预计新增')
  await dialog.getByRole('button', { name: '确认写入' }).click()
  await expect(panel).toContainText('实际新增')
  await expect(commit).toBeDisabled()
  expect(writes).toEqual([false, true])
})
