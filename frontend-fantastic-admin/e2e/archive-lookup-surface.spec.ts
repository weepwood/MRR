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
  await expect(card.locator('.search-hint')).toHaveClass(/\bsr-only\b/)
  await expect(card.locator('.archive-title__icon')).toBeVisible()
  await expect(history).toContainText('暂无查询记录')
  await expect(history).toContainText('最近 10 次成功查询')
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

test('默认 Mock 最近查询展示十条可打开的记录，剩余历史可在全部记录查看', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/archive')
  const recent = page.locator('.archive-empty-recent')
  const rows = recent.locator('.recent-lookups__item')
  await expect(rows).toHaveCount(10)
  await expect(recent.locator('.archive-history-empty')).toHaveCount(0)
  await recent.getByRole('button', { name: '全部记录', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '查询记录' })
  await expect(dialog.getByRole('button', { name: /成功查询/ })).toContainText('12')
  await expect(dialog.getByRole('button', { name: /失败查询/ })).toContainText('2')
  await dialog.locator('.el-dialog__headerbtn').click()
  await rows.last().click()
  await expect(page.locator('.preview-stage img.preview-image')).toBeVisible()
})
