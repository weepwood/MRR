import type { Locator } from '@playwright/test'
import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'

async function expectResultInView(alert: Locator, action: Locator) {
  await expect(alert).toBeInViewport({ ratio: 0.99 })
  await expect(action).toBeInViewport({ ratio: 0.99 })
  // 给右下角的回到顶部按钮留出空间，即使它暂时隐藏，提示也不应贴住屏幕底边。
  await expect.poll(() => alert.evaluate(el => window.innerHeight - el.getBoundingClientRect().bottom)).toBeGreaterThanOrEqual(48)
}

const patientPreview = {
  dataset: 'MR_PATIENT',
  fileName: 'synthetic.csv',
  encoding: 'UTF-8',
  dryRun: true,
  canImport: true,
  validRows: 1,
  totalRows: 1,
  insertedRows: 0,
  updatedRows: 0,
  duplicateRows: 0,
  errorRows: 0,
  errorsTruncated: false,
  errors: [],
}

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
        data: { ...patientPreview, dryRun, insertedRows: dryRun ? 0 : 1 },
      },
    })
  })
  await page.goto('/data-exchange?dataset=patients')
  const panel = page.locator('.dataset-card:visible').first()
  await panel.locator('input[type=file]').setInputFiles({ name: 'synthetic.csv', mimeType: 'text/csv', buffer: Buffer.from('synthetic') })
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  const commit = panel.getByRole('button', { name: '确认导入', exact: true })
  await expect(commit).toBeEnabled()
  await expect(panel.getByRole('alert')).toContainText('校验通过')
  await expect(panel).not.toContainText('预计新增')
  await commit.click()
  const dialog = page.getByRole('dialog', { name: '确认正式导入' })
  await expect(dialog).toContainText('患者数据导入')
  await expect(dialog).toContainText('有效唯一行 1 条')
  await expect(dialog).not.toContainText('预计新增')
  await dialog.getByRole('button', { name: '确认写入' }).click()
  await expect(panel).toContainText('实际新增')
  await expect(panel.getByRole('alert')).toContainText('导入完成')
  await expect(panel.getByRole('alert')).not.toContainText('校验通过')
  await expect(commit).toBeDisabled()
  expect(writes).toEqual([false, true])
})

test('仅用合成回执，重新校验遇到文件级错误时撤销确认入口并显示行列', async ({ page }) => {
  const message = '第 2 行第 1 列长数字可能已丢失精度，请核对原始资料并重新录为文本'
  const checks: boolean[] = []
  let release!: () => void
  const delayed = new Promise<void>((resolve) => { release = resolve })
  await page.route('**/api/v1/data-exchange/patients/import**', async (route) => {
    const request = route.request()
    expect(request.method()).toBe('POST')
    checks.push(request.postDataBuffer()?.includes(Buffer.from('name="dryRun"\r\n\r\ntrue')) ?? false)
    if (checks.length === 1) {
      await route.fulfill({ json: { code: 200, data: { ...patientPreview, fileName: 'synthetic.xlsx', encoding: 'Excel' } } })
      return
    }
    if (checks.length === 2 || checks.length === 4) {
      if (checks.length === 4) { await delayed }
      await route.fulfill({ json: { code: 400, message, data: null } })
      return
    }
    await route.fulfill({ json: {
      code: 200,
      data: {
        ...patientPreview,
        fileName: 'corrected.csv',
        validRows: 0,
        canImport: false,
        errorRows: 1,
        errors: [{ rowNumber: 2, field: 'ruyuan', message: '入院日期必须是 YYYY-MM-DD', value: 'synthetic-invalid' }],
      },
    } })
  })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/data-exchange?dataset=patients')
  const panel = page.locator('.dataset-card:visible').first()
  const validate = panel.getByRole('button', { name: '校验文件', exact: true })
  const commit = panel.getByRole('button', { name: '确认导入', exact: true })
  // 拦截接口只核对浏览器对回执的反应，文件内容不送解析器。
  await panel.locator('input[type=file]').setInputFiles({
    name: 'synthetic.xlsx',
    mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    buffer: Buffer.from('synthetic'),
  })
  await validate.click()
  await expect(commit).toBeEnabled()
  await expectResultInView(panel.getByRole('alert'), commit)
  await expect(panel.getByText('数据行', { exact: true })).toBeVisible()
  await validate.click()
  const alert = panel.getByRole('alert').filter({ hasText: message })
  await expect(alert.getByText(message, { exact: true })).toBeVisible()
  await expectResultInView(alert, validate)
  await expect(validate).toBeEnabled()
  await expect(commit).toBeDisabled()
  await expect(panel.getByText('数据行', { exact: true })).toHaveCount(0)
  await panel.locator('input[type=file]').setInputFiles({
    name: 'corrected.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from('synthetic'),
  })
  await expect(alert).toHaveCount(0)
  await expect(commit).toBeDisabled()
  expect(checks).toEqual([true, true])

  await validate.click()
  const rejected = panel.getByRole('alert').filter({ hasText: '校验未通过' })
  await expect(rejected).toContainText('第 2 行')
  await expect(rejected).toContainText('入院日期必须是 YYYY-MM-DD')
  await expect(rejected).not.toContainText('synthetic-invalid')
  await expectResultInView(rejected, validate)
  await expect(panel.getByRole('cell', { name: 'ruyuan' })).toBeVisible()
  await expect(panel.getByRole('button', { name: '下载错误报告' })).toBeEnabled()
  await expect.poll(() => panel.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  await expect(alert).toHaveCount(0)
  await expect(commit).toBeDisabled()
  expect(checks).toEqual([true, true, true])

  // 等待校验时已离开操作区，回执不得强制滚回表单。
  const sent = page.waitForRequest('**/api/v1/data-exchange/patients/import**')
  try {
    await validate.click()
    await sent
    await page.evaluate(() => window.scrollTo(0, 0))
    await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(0)
    await expect(validate).not.toBeInViewport()
  }
  finally {
    release()
  }
  await expect(alert).toBeVisible()
  await expect(alert).not.toBeInViewport()
  expect(await page.evaluate(() => window.scrollY)).toBe(0)
  expect(checks).toEqual([true, true, true, true])
})

test('患者预检只提示跨日和长号计数，保留手动确认入口', async ({ page }) => {
  const patientWarnings = { dateConflictRows: 1, sourceOnlyShelfRows: 1 }
  await page.route('**/api/v1/data-exchange/patients/import**', route => route.fulfill({
    json: { code: 200, data: { ...patientPreview, patientWarnings } },
  }))
  await page.goto('/data-exchange?dataset=patients')
  const panel = page.locator('.dataset-card:visible').first()
  await panel.locator('input[type=file]').setInputFiles({ name: 'synthetic.csv', mimeType: 'text/csv', buffer: Buffer.from('synthetic') })
  await panel.getByRole('button', { name: '校验文件', exact: true }).click()
  await expect(panel.getByRole('alert')).toContainText('入院日期与时间跨日 1 行 · 上架号超过 8 位 1 行（仅保留来源）')
  await expect(panel.getByRole('button', { name: '确认导入', exact: true })).toBeEnabled()
})
