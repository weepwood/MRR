import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, prepareReader } from './helpers/reader-sample'

async function openPrintList(page: Page) {
  const count = 50
  await prepareReader(page, { count })
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.type-tabs .el-checkbox').first().click()
  await page.getByRole('button', { name: `打印选中页面（${count}）` }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const slots = dialog.locator('.print-thumbnail img')
  const papers = dialog.frameLocator('.print-paper-frame').locator('.print-page img')
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
  await expect(slots).toHaveCount(count)
  // 清单可滚动，纸张预览仍须在确认可用时核实每一张。
  const expected = Array.from({ length: count }, (_, i) => `/reader-sample/${firstBah}-${i}.svg`)
  expect(await papers.evaluateAll(images => images.map((el) => {
    const img = el as HTMLImageElement
    return img.complete && img.naturalWidth ? new URL(img.src).pathname : null
  }))).toEqual(expected)
  return { dialog, slots, papers }
}

for (const width of [1366, 390]) {
  test(`${width}px 收起清单时跳页，再展开可见并加载当前印张对应的原图`, async ({ page }) => {
    await page.setViewportSize({ width, height: 768 })
    const { dialog, slots } = await openPrintList(page)
    const toggle = dialog.getByRole('button', { name: '切换影像列表' })
    const jump = dialog.getByRole('spinbutton', { name: '跳转打印页' })
    for (const sheet of [41, 13]) {
      await toggle.click()
      await expect(dialog.locator('.print-thumbnail-list')).toBeHidden()
      await jump.fill(String(sheet))
      await jump.press('Enter')
      await expect(dialog.locator('.print-source-pages strong')).toHaveText(`选图 ${sheet} · P1`)
      await toggle.click()
      const current = slots.nth(sheet - 1)
      await expect(current).toBeInViewport({ ratio: 0.95 })
      await expect(current).toHaveAttribute('src', `/reader-sample/${firstBah}-${sheet - 1}.svg`)
      await expect.poll(() => current.evaluate((el: HTMLImageElement) => el.complete && el.naturalWidth > 0)).toBe(true)
    }
  })
}

test('反向排序、移除和撤销后，首次出现在清单的缩略图按原选图核对', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  const { dialog, slots, papers } = await openPrintList(page)
  await slots.nth(15).scrollIntoViewIfNeeded()
  await expect(slots.first()).not.toBeInViewport()
  await dialog.getByRole('button', { name: '排序', exact: true }).click()
  await page.getByText('反向顺序', { exact: true }).click()
  await expect(slots.first()).toBeInViewport({ ratio: 0.95 })
  await expect(slots.first()).toHaveAttribute('src', /-49\.svg$/)
  await expect(papers.first()).toHaveAttribute('src', /-49\.svg$/)
  await dialog.getByRole('button', { name: '移除原始影像 选图 50 · P1', exact: true }).click()
  await expect(slots.first()).toHaveAttribute('src', /-48\.svg$/)
  await expect(papers).toHaveCount(49)
  await dialog.getByRole('button', { name: '撤销移除（1）' }).click()
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
  await expect(papers).toHaveCount(50)
  await expect(slots.first()).toHaveAttribute('src', /-49\.svg$/)
  await expect(papers.last()).toHaveAttribute('src', /-0\.svg$/)
  await slots.nth(25).scrollIntoViewIfNeeded()
  await expect(slots.nth(25)).toHaveAttribute('src', /-24\.svg$/)

  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await page.getByRole('button', { name: '打印选中页面（50）' }).click()
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
  await expect(slots.first()).toHaveAttribute('src', /-0\.svg$/)
  await expect(papers.last()).toHaveAttribute('src', /-49\.svg$/)
})
