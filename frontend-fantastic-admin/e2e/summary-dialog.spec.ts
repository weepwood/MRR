import { expect, test } from '@playwright/test'
import { prepareVisualPage } from './helpers/ui-page-review'

const pages = [
  ['users', '/users', '账号数据概览', '本页账号数'],
  ['patients', '/patients', '患者数据概览', '仅姓名相同的疑似组'],
  ['archive-boxes', '/archive-boxes', '装箱数据概览', '本页装箱记录'],
  ['statistics-detail', '/statistics-detail', '统计明细概览', '本页登记记录数'],
  ['operations-center', '/operations-center', '存储事件概览', '最近展示的事件数'],
  ['tasks', '/operations-center?tab=tasks', '后台任务概览', '列表匹配任务'],
  ['diagnostics', '/operations-center?tab=diagnostics', '全面体检概览', '体检时运行模式'],
] as const

for (const [key, path, title, label] of pages) {
  test(`${key} 仅按需显示数据，关闭后归还焦点`, async ({ page }) => {
    test.setTimeout(90000)
    const errors = await prepareVisualPage(page, process.env.MODE === 'dark' ? 'dark' : 'light', process.env.PALETTE === 'gr8r' ? 'gr8r' : 'mrr', 'card')
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(path)
    const trigger = page.getByRole('button', { name: `查看${title}`, exact: true })
    if (key === 'diagnostics') {
      await expect(trigger).toHaveCount(0)
      await page.getByRole('button', { name: '开始全面体检', exact: true }).click()
      await expect(page.locator('.diagnostic-list')).toBeVisible()
    }
    await expect(trigger).toBeVisible()
    if (key === 'patients' || key === 'users' || key === 'archive-boxes' || key === 'tasks') {
      await expect(page.locator('.el-table__row:visible').first()).toBeVisible()
    }
    if (key === 'statistics-detail') { await expect(page.locator('.archive-folder-card').first()).toBeVisible() }
    const dialog = page.getByRole('dialog', { name: title })
    const writes: string[] = []
    page.on('request', (r) => {
      if (r.url().includes('/api/') && r.method() !== 'GET') { writes.push(r.method()) }
    })
    for (const width of [1440, 390, 760, 320]) {
      await page.setViewportSize({ width, height: 900 })
      await expect(dialog).toHaveCount(0)
      await expect(page.locator('.mrr-page-header .mrr-metric-card')).toHaveCount(0)
      if (process.env.MRR_SUMMARY_SHOTS && [1440, 390].includes(width)) {
        await page.mouse.move(0, 0)
        await page.locator('h1').first().click()
        await page.waitForTimeout(400)
        await page.screenshot({ path: `${process.env.MRR_SUMMARY_SHOTS}/${key}-${width}.png`, animations: 'disabled' })
      }
      await trigger.press('Enter')
      await expect(dialog).toBeVisible()
      await expect(dialog.getByText(label, { exact: true })).toBeVisible()
      await expect(dialog.locator('.mrr-summary-content')).toHaveAttribute('aria-busy', 'false')
      await expect(dialog.locator('.mrr-metric-card')).toHaveCount(key === 'operations-center' ? 4 : 6)
      await expect.poll(() => dialog.evaluate((el) => {
        const r = el.getBoundingClientRect()
        return r.left >= -1 && r.right <= innerWidth + 1 && r.top >= -1 && r.bottom <= innerHeight + 1
          && [...el.querySelectorAll('.mrr-dialog-body, .mrr-metric-card, .mrr-metric-card__heading, .mrr-metric-card__value')].every(node => node.scrollWidth <= node.clientWidth + 1)
      })).toBe(true)
      if (process.env.MRR_SUMMARY_SHOTS && [1440, 390].includes(width)) {
        await page.waitForTimeout(350)
        await page.screenshot({ path: `${process.env.MRR_SUMMARY_SHOTS}/${key}-open-${width}.png`, animations: 'disabled' })
      }
      if (width === 390) { await dialog.locator('.el-dialog__headerbtn').click() }
      else if (width === 760) { await page.mouse.click(2, 2) }
      else { await page.keyboard.press('Escape') }
      await expect(dialog).toHaveCount(0)
      await expect(trigger).toBeFocused()
    }
    expect(writes).toEqual([])
    expect(errors).toEqual([])
  })
}

test('用户概览缺少总数时不借用本页条数，重复打开不再查询', async ({ page }) => {
  let reads = 0
  await page.route('**/api/v1/auth/users?**', async (route) => {
    reads++
    await route.fulfill({ json: { code: 200, data: { list: [{ id: 41, username: 'demo', status: 'active' }] } } })
  })
  await page.goto('/users')
  await expect(page.locator('.user-identity')).toHaveCount(1)
  const trigger = page.getByRole('button', { name: '查看账号数据概览' })
  const dialog = page.getByRole('dialog', { name: '账号数据概览' })
  for (let i = 0; i < 2; i++) {
    await trigger.click()
    await expect(dialog.locator('.mrr-metric-card__value')).toHaveText(['未知', '1', '0', '1', '0', '0'])
    await page.keyboard.press('Escape')
    await expect(trigger).toBeFocused()
    await expect(dialog).toBeHidden()
  }
  expect(reads).toBe(1)
})
