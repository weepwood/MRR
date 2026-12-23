import { readFile } from 'node:fs/promises'
import { expect, test } from '@playwright/test'

test('数据交换模板及当前患者合成CSV实际下载', async ({ page }) => {
  await page.goto('/data-exchange?dataset=patients')
  const template = page.getByRole('button', { name: '下载模板', exact: true })
  await expect(template).toBeVisible()
  const [templateDownload] = await Promise.all([page.waitForEvent('download'), template.click()])
  expect(templateDownload.suggestedFilename()).toBe('mrr-demo-patients-template.csv')
  expect(await readFile((await templateDownload.path())!, 'utf8')).toBe('\uFEFFbah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh\r\n')
  const [download] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: '导出 CSV', exact: true }).click()])
  const csv = await readFile((await download.path())!, 'utf8')
  expect(csv).toContain('26070000,演示患者甲,,')
  expect(csv.split('\r\n')).toHaveLength(34)
  expect(csv).not.toContain('00000020000101')
})

test('审计页面导出真实合成明细而非JSON成功消息', async ({ page }) => {
  await page.goto('/audit-images')
  const button = page.getByRole('button', { name: '导出当前明细', exact: true })
  await expect(button).toBeEnabled()
  const [download] = await Promise.all([page.waitForEvent('download'), button.click()])
  expect(download.suggestedFilename()).toBe('mrr-demo-image-audit.csv')
  const csv = await readFile((await download.path())!, 'utf8')
  expect(csv).toContain('id,username,auditAction,auditTarget,responseStatus,accessTime,executeTime')
  expect(csv.split('\r\n')).toHaveLength(74)
})

for (const [dataset, field, term, expected] of [
  ['patients', '病案号 / 姓名 / 身份证号 / 科室', ' demo-bed-32 ', 'DEMO-BED-32'],
  ['statistics', '上架号', ' 0090000001 ', '90000001'],
  ['archive-boxes', '上架号', ' 0090000001 ', '90000001'],
]) {
  test(`条件导出 ${dataset} 只下载命中的一条合成记录`, async ({ page }) => {
    await page.goto(`/data-exchange?dataset=${dataset}`)
    await page.getByRole('textbox', { name: field, exact: true }).fill(term)
    if (dataset === 'archive-boxes') {
      await page.getByRole('textbox', { name: '综合关键字' }).fill('normal')
      await page.getByRole('textbox', { name: '箱号', exact: true }).fill('box-00')
    }
    const [download] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: '导出 CSV', exact: true }).click()])
    const csv = await readFile(await download.path(), 'utf8')
    expect(csv.trim().split(/\r?\n/)).toHaveLength(2)
    expect(csv).toContain(expected)
  })
}

test('审计排行导出保留已查询的关键词并精确选择用户或目标', async ({ page }) => {
  await page.goto('/audit-images')
  const input = page.locator('#audit-keyword')
  await input.fill('10.10.0.20')
  const analytics = page.waitForResponse(r => r.url().includes('/audit/images/analytics?') && r.url().includes('10.10.0.20'))
  await input.press('Enter')
  await analytics
  await expect(page.getByRole('button', { name: '导出访问人员', exact: true })).toHaveCount(1)
  await input.fill('10.10.0.21')
  for (const name of ['导出访问人员', '导出访问明细']) {
    const [download] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name, exact: true }).click(),
    ])
    const lines = (await readFile(await download.path(), 'utf8')).trim().split(/\r?\n/)
    expect(lines).toHaveLength(2)
    expect(lines[1]).toMatch(/^1,[^,]+,LIST,26070000,/)
  }
})
