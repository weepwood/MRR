import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { settleGeometry } from './helpers/settled-geometry'

async function openFilters(page: Page, path: string) {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      layout: { enableMobileAdaptation: true },
      app: { enableMotion: false },
    }))
  })
  await page.goto(path)
  if (path === '/statistics-detail') {
    await page.getByRole('button', { name: /高级筛选/ }).click()
  }
}

const ranges = [
  { path: '/statistics-archives', endpoint: '/api/v1/statistics', label: '归档日期' },
  { path: '/statistics-detail', endpoint: '/api/v1/statistics', label: '归档日期' },
  { path: '/data-exchange?dataset=statistics', endpoint: '/api/v1/data-exchange/statistics/export/csv', label: '日期' },
  { path: '/data-exchange?dataset=archives', endpoint: '/api/v1/data-exchange/archives/export/csv', label: '日期' },
  { path: '/logs', endpoint: '/api/v1/logs/search', label: '访问时间' },
  { path: '/audit-images', endpoint: '/api/v1/logs/audit/images', label: '访问时间' },
]

for (const { path, endpoint, label } of ranges) {
  test(`${path} 选好日期后仍能辨认字段、起止端和完整取值`, async ({ page }) => {
    await openFilters(page, path)
    const withTime = label === '访问时间'
    const exporting = path.startsWith('/data-exchange')
    const submitted: (string | null)[][] = []
    page.on('request', (req) => {
      const url = new URL(req.url())
      if (url.pathname.endsWith(endpoint)) {
        const fields = withTime ? ['startTime', 'endTime'] : ['startDate', 'endDate']
        submitted.push(fields.map(field => url.searchParams.get(field)))
      }
    })
    const bar = page.locator('.mrr-filter-bar:visible').filter({ has: page.locator('.el-date-editor') })
    const editor = bar.locator('.el-date-editor')
    const inputs = editor.locator('.el-range-input')
    await inputs.first().click()
    const popup = page.locator('.el-picker__popper:visible')
    await popup.locator('.is-left td.available:not(.prev-month):not(.next-month)').nth(3).click()
    await popup.locator('.is-right td.available:not(.prev-month):not(.next-month)').nth(7).click()
    if (withTime) {
      await popup.getByRole('button', { name: '确定', exact: true }).click()
    }
    await expect(popup).toBeHidden()
    await expect(inputs.first()).toHaveValue(/-04(?: |$)/)
    await expect(inputs.last()).toHaveValue(/-08(?: |$)/)
    const values = await inputs.evaluateAll(fields => fields.map(field => (field as HTMLInputElement).value))
    async function exportCsv() {
      const [download] = await Promise.all([
        page.waitForEvent('download'),
        bar.getByRole('button', { name: '导出 CSV', exact: true }).click(),
      ])
      expect(await download.failure()).toBeNull()
    }
    if (exporting) {
      await exportCsv()
    }
    else if (path !== '/statistics-archives') {
      await bar.getByRole('button', { name: '查询', exact: true }).click()
    }
    // 病案数据在日期 change 时自动检索。其余页面仍由原有命令显式提交。
    await expect.poll(() => submitted.at(-1)).toEqual(values)
    const caption = bar.locator('label:visible:not(.sr-only)').filter({ hasText: label })
    await expect(caption).toBeVisible({ timeout: 3000 })
    await expect.soft(inputs.first()).toHaveAccessibleName(new RegExp(`${label}\\s*开始`), { timeout: 1500 })
    await expect.soft(inputs.last()).toHaveAccessibleName(new RegExp(`${label}\\s*结束`), { timeout: 1500 })
    for (const width of [1440, 760, 390, 375, 361, 360, 320]) {
      await page.setViewportSize({ width, height: 900 })
      await expect.poll(() => editor.evaluate(el => Array.from(el.querySelectorAll('input')).map((input) => {
        const box = input.getBoundingClientRect()
        const parent = el.getBoundingClientRect()
        return input.value && input.scrollWidth <= input.clientWidth + 1 && box.left >= parent.left && box.right <= parent.right
      })), { message: `${width}px 起止值均可完整阅读`, timeout: 3000 }).toEqual([true, true])
      await expect(inputs.first()).toHaveValue(values[0])
      await expect(inputs.last()).toHaveValue(values[1])
    }
    await caption.click()
    await expect(inputs.first()).toBeFocused()
    await page.keyboard.press('Escape')
    await expect(popup).toBeHidden()
    submitted.length = 0
    await bar.getByRole('button', { name: '重置', exact: true }).click()
    if (exporting) { await exportCsv() }
    await expect.poll(() => submitted.at(-1)).toEqual([null, null])
    await expect(inputs.first()).toHaveValue('')
    await expect(inputs.last()).toHaveValue('')
    await expect(caption).toBeVisible()
  })
}

test('统计明细切换排序后保留字段名，窄屏完整显示较长选项', async ({ page }) => {
  await openFilters(page, '/statistics-detail')
  const sort = page.getByRole('combobox', { name: '排序方式' })
  const field = page.locator('.el-select').filter({ has: sort })
  await field.locator('.el-select__wrapper').click({ timeout: 6000 })
  await page.getByRole('option', { name: '按归档日期升序' }).click({ timeout: 6000 })
  const label = field.locator('label').filter({ hasText: '排序' })
  await expect(label).toBeVisible({ timeout: 2000 })
  for (const width of [1440, 375, 320]) {
    await page.setViewportSize({ width, height: 900 })
    const selected = field.getByText('按归档日期升序', { exact: true })
    await expect(selected).toBeVisible()
    // 内联 span 的 clientWidth 可以是 0，真正裁切文字的是选中项容器。
    await expect.poll(() => selected.evaluate((el) => {
      const item = el.closest('.el-select__selected-item')!
      const range = document.createRange()
      range.selectNodeContents(el)
      const text = range.getBoundingClientRect()
      const bounds = item.getBoundingClientRect()
      return text.width > 0 && text.left >= bounds.left && text.right <= bounds.right
    }), { message: `${width}px 应显示完整排序值` }).toBe(true)
  }
  await label.click()
  await expect(sort).toBeFocused()
})

for (const path of ['/statistics-archives', '/logs']) {
  test(`${path} 小屏键盘经过日期两端时不被面板挡住，支持主动展开和取消`, async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 568 })
    await openFilters(page, path)
    const input = page.locator('.el-date-editor .el-range-input')
    const popup = page.locator('.el-picker__popper:visible')
    // 等待路由和控件就绪，从实际上一字段按 Tab 进入日期范围。
    const previous = page.locator(path === '/logs' ? '#logs-keyword' : '#statistics-list-type')
    await expect(previous).toBeVisible()
    await expect(input.first()).toBeVisible()
    await settleGeometry(page.locator('body'))
    await previous.press('Tab')
    await expect(input.first()).toBeFocused()
    await settleGeometry(page.locator('body'))
    await expect(popup).toBeHidden({ timeout: 2000 })
    await page.keyboard.press('Tab')
    await expect(input.last()).toBeFocused()
    await settleGeometry(page.locator('body'))
    await expect(popup).toBeHidden({ timeout: 2000 })
    await page.keyboard.press('Enter')
    await expect(popup).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(popup).toBeHidden()
    await expect(input.last()).toBeFocused()
    await expect(input.first()).toHaveValue('')
    await expect(input.last()).toHaveValue('')
    await input.first().click()
    await expect(popup).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(popup).toBeHidden()
  })
}
