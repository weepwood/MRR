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
  test(`${width}px 打印清单只补邻近缩略图，滑到末尾能看原图，回到开头不撤下已读图`, async ({ page }) => {
    await page.setViewportSize({ width, height: 768 })
    const { dialog, slots } = await openPrintList(page)
    const loaded = await page.locator('.thumb-media img').evaluateAll(images =>
      images.filter(el => (el as HTMLImageElement).naturalWidth > 0).map(el => el.getAttribute('src')),
    )
    const bound = await slots.evaluateAll(images => images.map(el => el.getAttribute('src')).filter(Boolean))
    await expect(slots.first()).toHaveAttribute('src', /-0\.svg$/)
    expect(bound.filter(src => !loaded.includes(src)).length).toBeLessThanOrEqual(8)
    expect(bound.length).toBeLessThan(25)
    await expect(slots.last()).not.toHaveAttribute('src', /.+/)
    await slots.last().scrollIntoViewIfNeeded()
    await expect(slots.last()).toHaveAttribute('src', /-49\.svg$/)
    await expect.poll(() => slots.last().evaluate((el: HTMLImageElement) => el.complete && el.naturalWidth > 0)).toBe(true)
    await slots.first().scrollIntoViewIfNeeded()
    await expect(slots.first()).toHaveAttribute('src', /-0\.svg$/)
    await expect(slots.last()).toHaveAttribute('src', /-49\.svg$/)
    await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
  })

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
  await expect(slots.last()).not.toHaveAttribute('src', /.+/)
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
  await expect(slots.last()).not.toHaveAttribute('src', /.+/)
  await expect(papers.last()).toHaveAttribute('src', /-49\.svg$/)
})

test('打开打印清单即沿用已读的远处影像，按选图对应来源，不按同名页值', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  await prepareReader(page, { count: 50 })
  await page.goto(`/archive?bah=${firstBah}`)
  const cards = page.locator('.thumb-item')
  const read = cards.nth(16).locator('.thumb-media img')
  await cards.nth(16).scrollIntoViewIfNeeded()
  await expect(read).toHaveClass(/is-loaded/)
  await expect(read).toHaveAttribute('src', /-16\.svg$/)
  await page.locator('.type-tabs .el-checkbox').first().click()
  await page.getByRole('button', { name: '打印选中页面（50）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
  const copy = dialog.locator('.print-thumbnail img').nth(16)
  await expect(copy).not.toBeInViewport()
  await expect(copy).toHaveAttribute('src', /-16\.svg$/)
  await expect(dialog.locator('.print-thumbnail img').last()).not.toHaveAttribute('src', /.+/)
})

test('浏览器不支持交叉观察时保留原生缩略图加载，仍可确认整组打印', async ({ page }) => {
  await page.addInitScript(() => Reflect.deleteProperty(window, 'IntersectionObserver'))
  const { slots } = await openPrintList(page)
  await expect(slots.last()).toHaveAttribute('src', /-49\.svg$/)
})

test('打印页切换和重排后清单的高亮、页码、操作目标与纸张一致', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  const { dialog, papers } = await openPrintList(page)
  const rows = dialog.locator('.print-thumbnail-row')
  const two = dialog.getByRole('radio', { name: '2 张', exact: true })
  await two.focus()
  await two.press('Space')
  await expect(two).toBeChecked()
  await rows.nth(3).locator('.print-thumbnail').click()
  const onSheet = dialog.locator('.print-thumbnail-row.on-sheet')
  await expect(onSheet).toHaveCount(2)
  await expect(onSheet.first()).toContainText('打印页 2')
  await expect(onSheet.last().locator('.print-thumbnail')).toHaveAttribute('aria-current', 'true')
  await rows.nth(3).locator('.print-drag').press('Alt+ArrowDown')
  await expect(rows.nth(4).locator('.print-thumbnail')).toHaveAttribute('aria-current', 'true')
  await expect(onSheet.first()).toContainText('打印页 3')
  await expect(papers.nth(4)).toHaveAttribute('src', /-3\.svg$/)
  await rows.nth(4).getByRole('button', { name: /移除原始影像/ }).click()
  await expect(papers.nth(4)).toHaveAttribute('src', /-5\.svg$/)
  await dialog.getByRole('button', { name: '撤销移除（1）' }).click()
  await expect(papers.nth(4)).toHaveAttribute('src', /-3\.svg$/)
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
})
