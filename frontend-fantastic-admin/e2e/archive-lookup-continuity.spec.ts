import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, nextBah, prepareReader } from './helpers/reader-sample'

const bah = '[name=archive-bah]'
const sjh = '[name=archive-sjh]'
const identity = '[name=archive-id-card]'
const field = '.patient-field--record-number'
const download = '.archive-download-all'

test('超长姓名和科室限制两行，可核对全文，切档后旧资料提示消失', async ({ page }) => {
  await prepareReader(page)
  const name = '合成姓名·阿依古丽·测试用例'.repeat(4)
  const department = `多学科联合诊疗中心${'SYNTHETICDEPARTMENT'.repeat(4)}`
  const longBah = firstBah.padStart(40, '0')
  const admissionTime = '2026-12-28 20:35:19'
  await page.route(`**/api/v1/search/patient/${firstBah}`, route => route.fulfill({
    json: { code: 200, data: [{ bah: longBah, name, department, admissionTime }] },
  }))
  await page.goto(`/archive?bah=${firstBah}`)
  const card = page.locator('.patient-card')
  await expect(card.locator('.patient-field--name .field-value')).toHaveText(name)
  for (const width of [1366, 768, 320]) {
    await page.setViewportSize({ width, height: 768 })
    expect(await card.locator('.field-value').evaluateAll(values => values.every(el =>
      el.scrollWidth <= el.clientWidth + 1 && el.clientHeight <= 2 * Number.parseFloat(getComputedStyle(el).lineHeight) + 1))).toBe(true)
    const date = card.locator('.patient-field--admission-time .admission-date')
    await expect(date).toHaveText('2026-12-28')
    await date.hover()
    await expect(page.locator('.mrr-tooltip:visible')).toHaveText(admissionTime)
    await page.keyboard.press('Escape')
    await expect(card.locator('.patient-field--record-number .field-value')).toHaveText(longBah)
  }
  const full = page.locator('.mrr-info-tip-content:visible')
  await card.getByRole('button', { name: '查看完整姓名' }).focus()
  await expect(full).toHaveText(name)
  await page.keyboard.press('Escape')
  await expect(full).toBeHidden()
  await card.getByRole('button', { name: '查看完整病案号' }).focus()
  await expect(full).toHaveText(longBah)
  await card.getByRole('button', { name: '病案号', exact: true }).click()
  await expect(full).toBeHidden()
  await expect(card.getByRole('button', { name: '查看完整病案号' })).toHaveCount(0)
  await card.getByRole('button', { name: '上架号', exact: true }).click()
  await card.getByRole('button', { name: '查看完整科室' }).click()
  await expect(full).toHaveText(department)
  await page.locator(bah).fill(nextBah)
  await page.locator(bah).press('Enter')
  await expect(card.locator('.patient-field--record-number .field-value')).toHaveText(nextBah)
  await expect(card.locator('.mrr-info-tip')).toHaveCount(0)
  await expect(full).toHaveCount(0)
})

test('换号草稿不覆盖资料卡，恢复后仍在原页并保留选择', async ({ page }) => {
  const queries = await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}&page=3`)
  await expect(page.locator(download)).toBeEnabled()
  await page.locator('.thumb-check').nth(2).click()
  await page.locator(field).getByRole('button').click()
  const number = page.locator(`${field} .field-value`)
  await expect(number).toHaveText(/^[–—-]$/)
  await page.locator(bah).fill(nextBah)
  await page.locator(sjh).fill('00990088')
  await expect(number).toHaveText(/^[–—-]$/)
  const outputs = page.locator('.archive-selection-actions .el-button, .archive-download-all')
  await expect(outputs).toHaveCount(4)
  for (const button of await outputs.all()) {
    await expect(button).toBeDisabled()
  }
  const notice = page.locator('.archive-lookup-notice')
  await expect(notice.getByRole('status')).toContainText('仍显示上次结果')
  await notice.getByRole('button', { name: '恢复条件' }).press('Enter')
  await expect(notice).toBeHidden()
  await expect(page.locator(bah)).toHaveValue(firstBah)
  await expect(page.locator(sjh)).toHaveValue('')
  await expect(page.locator('.thumb-item.active .thumb-check')).toHaveAttribute('aria-checked', 'true')
  await expect(page.locator(download)).toBeEnabled()
  await page.locator(bah).press('Enter')
  await expect(page.locator('.archive-image-position')).toHaveText('3 / 6 张')
  await expect(page.locator('.archive-selection-count')).toHaveText(/已选\s*1\s*张/)
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect.poll(() => queries.length).toBe(2)
  await expect(page.locator(download)).toBeEnabled()
  await expect(page.locator('.archive-selection-count')).toHaveText(/已选\s*0\s*张/)
  expect(queries.map(q => Number(q.get('bah')))).toEqual([9401, 9401])
})

test('低位病案附加的上架号未参与查询时不得填入显示结果', async ({ page }) => {
  const queries = await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}&sjh=00990088`)
  await expect(page.locator(download)).toBeEnabled()
  expect(queries[0].has('sjh')).toBe(false)
  await page.locator(field).getByRole('button').click()
  await expect(page.locator(`${field} .field-value`)).toHaveText(/^[–—-]$/)
})

test('普通编号查询允许在途换号，重复提交和组合输入不抢占查询', async ({ page }) => {
  const gate = holdRequest()
  const queries = await prepareReader(page, { slowImages: gate.ready })
  try {
    await page.goto('/archive')
    const input = page.locator(bah)
    await input.fill(firstBah)
    await input.press('Enter')
    await expect.poll(() => queries.length).toBe(1)
    for (let i = 0; i < 10; i++) { await input.press('Enter') }
    await input.fill('9401')
    await input.press('Enter')
    await input.fill(nextBah)
    await input.dispatchEvent('keyup', { key: 'Enter', isComposing: true })
    await expect(page.locator('.search-card button.el-button')).toBeEnabled()
    expect(queries).toHaveLength(1)
    await input.press('Enter')
    await expect(page.locator(`${field} .field-value`)).toHaveText(nextBah)
    gate.release()
    await expect(page.locator(download)).toBeEnabled()
    expect(new URL(page.url()).searchParams.get('bah')).toBe(nextBah)
    await expect(page.locator('.thumb-item.active img').first()).toHaveAttribute('src', /9402-0\.svg/)
    expect(queries.map(q => Number(q.get('bah')))).toEqual([9401, 9402])
  }
  finally {
    gate.release()
  }
})

test('资料核对期间允许翻页，勾选、批选和输出统一等待', async ({ page }) => {
  const gate = holdRequest()
  await prepareReader(page, { slowPatient: gate.ready })
  try {
    await page.goto(`/archive?bah=${firstBah}`)
    const cards = page.locator('.thumb-item')
    await expect(cards).toHaveCount(6)
    await expect(page.locator('.archive-bottom-actions')).toContainText('正在核对病案')
    await expect(page.locator(download)).toBeDisabled()
    await expect(page.locator('.type-tabs input').first()).toBeDisabled()
    await expect(page.locator('.thumb-check').first()).toHaveAttribute('aria-disabled', 'true')
    await cards.nth(2).locator('.thumb-media').click({ modifiers: ['Control'] })
    await page.keyboard.press('Enter')
    await expect(page.locator('.archive-selection-count')).toHaveText(/已选\s*0\s*张/)
    await expect(cards.nth(2)).toHaveClass(/active/)
    gate.release()
    await expect(page.locator(download)).toBeEnabled()
    await expect(page).toHaveURL(/page=3/)
    await page.locator('.type-tabs .el-checkbox').first().click()
    await expect(page.locator('.archive-selection-count')).toHaveText(/已选\s*6\s*张/)
  }
  finally {
    gate.release()
  }
})

test('身份证查询后清除明文，再编辑号码不改变关联住院高亮', async ({ page }) => {
  await page.goto('/archive/embed')
  await page.locator(identity).fill('000000200001010001')
  await page.locator(identity).press('Enter')
  const current = page.locator('.case-item[aria-current=true]')
  await expect(current).toHaveCount(1)
  await expect(page.locator(download)).toBeEnabled()
  await expect(page.locator(identity)).toHaveValue('')
  const name = await current.textContent()
  expect(name).toBeTruthy()
  await page.locator(identity).fill('000000200001010002')
  await expect(page.locator(download)).toBeDisabled()
  await page.locator(bah).fill(nextBah)
  await expect(current).toHaveText(name!)
  await page.getByRole('button', { name: '恢复条件' }).click()
  await expect(page.locator(identity)).toHaveValue('')
  await expect(page.locator(download)).toBeEnabled()
  expect(page.url()).not.toContain('00000020000101')
})
