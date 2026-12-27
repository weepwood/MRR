import { expect, test } from '@playwright/test'
import { settleGeometry } from './helpers/settled-geometry'
import { prepareVisualPage } from './helpers/ui-page-review'

test('统计明细通过日期快捷项筛选整年并支持重置', async ({ page }) => {
  await page.goto('/statistics-archives')
  await expect(page.getByPlaceholder('全部年份')).toHaveCount(0)
  const start = page.getByPlaceholder('开始日期')
  const end = page.getByPlaceholder('结束日期')
  await start.click()
  const year = await page.evaluate(() => new Date().getFullYear())
  const request = page.waitForRequest((req) => {
    const url = new URL(req.url())
    return url.pathname.endsWith('/api/v1/statistics')
      && url.searchParams.get('startDate') === `${year}-01-01`
      && url.searchParams.get('endDate') === `${year}-12-31`
      && url.searchParams.get('page') === '1'
  })
  await page.locator('.el-picker-panel__shortcut:visible').and(page.getByRole('button', { name: `${year} 年`, exact: true })).click()
  await request
  await expect(start).toHaveValue(`${year}-01-01`)
  await expect(end).toHaveValue(`${year}-12-31`)
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(start).toHaveValue('')
  await expect(end).toHaveValue('')
})

test('年份快捷项与双月日历互不遮挡，跨过窄屏断点仍能选择整年', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.goto('/statistics-archives')
  const start = page.getByPlaceholder('开始日期')
  const end = page.getByPlaceholder('结束日期')
  const popup = page.locator('.el-picker__popper:visible')
  const year = await page.evaluate(() => new Date().getFullYear())
  const shortcuts = popup.locator('.el-picker-panel__shortcut')
  for (const [width, height] of [[1366, 768], [768, 1024], [761, 720], [390, 844], [375, 667], [320, 568]]) {
    await page.setViewportSize({ width, height })
    await start.click()
    await expect(shortcuts).toHaveText([0, 1, 2].map(offset => `${year - offset} 年`))
    await settleGeometry(popup)
    const result = await popup.evaluate((el) => {
      const rect = el.getBoundingClientRect()
      const months = Array.from(el.querySelectorAll('.el-date-range-picker__content'), (panel) => {
        const header = panel.querySelector('.el-date-range-picker__header')!
        const label = document.createRange()
        label.selectNodeContents(header.querySelector('div')!)
        const text = label.getBoundingClientRect()
        const table = panel.querySelector('.el-date-table')!.getBoundingClientRect()
        return text.width > 0 && text.height <= header.clientHeight && text.bottom <= table.top
      })
      return {
        inside: rect.left >= -1 && rect.right <= innerWidth + 1 && rect.top >= -1 && rect.bottom <= innerHeight + 1,
        months,
      }
    })
    expect.soft(result, `${width}px 下月份标题不应换行压住星期，弹层边缘在屏幕内`).toEqual({ inside: true, months: [true, true] })
    if (width === 320) {
      await expect(shortcuts.last()).toBeInViewport({ ratio: 0.99 })
      await shortcuts.last().click()
      await expect(start).toHaveValue(`${year - 2}-01-01`)
      await expect(end).toHaveValue(`${year - 2}-12-31`)
    }
    else {
      await page.keyboard.press('Escape')
    }
    await expect(popup).toBeHidden()
  }
  expect(errors).toEqual([])
})
