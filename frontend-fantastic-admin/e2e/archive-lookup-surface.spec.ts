import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('居中检索入口层级清晰，空历史与窄屏布局不影响查询', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/archive')
  const card = page.locator('.archive-workspace.is-empty .archive-sidebar')
  const heading = card.getByRole('heading', { name: '住院病案' })
  const query = card.getByRole('button', { name: '查询', exact: true })
  const history = card.locator('.archive-history-empty')
  const idCard = card.locator('input[name="archive-id-card"]')
  await expect(heading).toBeVisible()
  await expect(card.locator('.archive-title__icon')).toBeVisible()
  await expect(history).toContainText('暂无查询记录')
  await expect(history).toContainText('最近 5 次成功查询')
  await expect(card.getByRole('button', { name: '全部记录', exact: true })).toBeVisible()
  for (const width of [1440, 1100, 760, 390]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(async () => {
      const rect = await card.boundingBox()
      return Boolean(rect && rect.x >= 0 && rect.x + rect.width <= width + 1)
    }).toBe(true)
    await expect.poll(() => card.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    const field = (await idCard.boundingBox())!
    const button = (await query.boundingBox())!
    if (width === 390) {
      expect(button.y).toBeGreaterThanOrEqual(field.y + field.height)
    }
    else {
      expect(Math.abs(button.y + button.height - field.y - field.height)).toBeLessThanOrEqual(3)
    }
    await page.screenshot({ path: info.outputPath(`lookup-${width}.png`) })
  }
  await card.getByRole('button', { name: '全部记录', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '查询记录' })).toBeVisible()
})
