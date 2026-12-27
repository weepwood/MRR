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

test('固定 Mock 最近查询展示十条可打开的记录，剩余历史可在全部记录查看', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const fixture = Array.from({ length: 14 }, (_, i) => ({
    id: i + 1,
    bah: i === 9 ? '00800003' : String(810001 + i).padStart(8, '0'),
    sjh: '',
    success: i < 12,
    imageCount: i < 12 ? 8 : 0,
    queryCount: i < 12 ? 1 : 0,
    favorite: false,
    searchedAt: new Date(Date.now() - i * 60_000).toISOString(),
  }))
  // Shared mock history is mutated by other workers. Keep this display contract deterministic
  // while allowing the clicked history entry to exercise the real demo lookup.
  await page.route('**/api/v1/archive-search-history**', route => route.request().method() === 'GET'
    ? route.fulfill({ json: { code: 200, data: fixture } })
    : route.fallback())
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
  await expect(page.locator('.inline-image-viewport img.preview-image')).toBeVisible()
})

test('病案顶部图标工具栏紧凑对齐，设置入口随阅读布局切换', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/archive?bah=00800003')
  const header = page.locator('.archive-header')
  const next = header.getByRole('button', { name: '查下一份', exact: true })
  const refresh = header.getByRole('button', { name: '刷新', exact: true })
  const recent = header.getByRole('button', { name: '最近查询', exact: true })
  const settings = header.getByRole('button', { name: '更多显示设置', exact: true })
  const position = header.locator('.archive-image-position')
  const dialog = page.locator('.archive-reading-settings-dialog')
  await expect(position).toContainText('1 / 8 张')
  const patient = page.locator('.patient-card')
  await expect(patient.locator('.patient-field--name .field-value')).toHaveCSS('font-weight', '650')
  await expect(patient.locator('.patient-field--record-number .field-value')).toHaveCSS('font-weight', '400')
  await expect(patient.locator('.patient-field--admission-time .field-value')).toHaveCSS('font-variant-numeric', 'tabular-nums')
  await expect(patient.locator('.patient-field--department .field-value')).toHaveCSS('font-weight', '400')
  await expect(header.locator('.archive-heading-action')).toHaveCount(4)
  await expect(page.getByRole('button', { name: '更多显示设置', exact: true })).toHaveCount(1)
  for (const button of [next, refresh, recent, settings]) {
    await expect(button).toBeVisible()
    await expect(button).toHaveText('')
    await expect(button).toHaveAttribute('title', /.+/)
  }
  await expect(recent).toHaveAttribute('title', /最近查询（\d+ 条成功查询）/)
  for (const width of [1440, 1100, 760, 390]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(async () => {
      const boxes = await header.locator('.archive-heading-action, .archive-title, .archive-image-position').evaluateAll(els => els.map((el) => {
        const { x, y, width, height } = el.getBoundingClientRect()
        return { x, center: y + height / 2, width }
      }))
      return Math.max(...boxes.map(b => b.center)) - Math.min(...boxes.map(b => b.center)) <= 1
        && await header.evaluate(el => el.scrollWidth <= el.clientWidth + 1)
    }).toBe(true)
    await expect.poll(async () => (await refresh.boundingBox())!.width).toBeCloseTo(28, 0)
    expect((await recent.boundingBox())!.width).toBeCloseTo(28, 0)
    expect((await settings.boundingBox())!.width).toBeCloseTo(28, 0)
  }
  await page.setViewportSize({ width: 1440, height: 900 })
  await header.screenshot({ path: info.outputPath('archive-header-icons.png'), animations: 'disabled' })
  await recent.click()
  await expect(page.locator('.history-panel')).toBeVisible()
  await expect(page.locator('.history-heading-copy')).toContainText(/\d+ 条成功查询/)
  await recent.click()
  await expect(page.locator('.history-panel')).toBeHidden()
  await settings.press('Enter')
  await expect(dialog).toBeVisible()
  await dialog.getByRole('radio', { name: '全景平铺', exact: true }).press('Space')
  await expect(dialog).toBeVisible()
  const wallSettings = page.locator('.archive-wall-toolbar').getByRole('button', { name: '更多显示设置', exact: true })
  await expect(wallSettings).toBeVisible()
  await dialog.getByRole('button', { name: '完成', exact: true }).click()
  await wallSettings.click()
  await expect(dialog).toBeVisible()
  await dialog.getByRole('radio', { name: '标准浏览', exact: true }).press('Space')
  await dialog.getByRole('button', { name: '完成', exact: true }).click()
  await expect(settings).toBeVisible()
  await refresh.click()
  await expect(position).toContainText('1 / 8 张')
  await page.goto('/archive')
  await expect(header.getByRole('button', { name: '更多显示设置', exact: true })).toBeVisible()
  await expect(next).toHaveCount(0)
  await expect(refresh).toHaveCount(0)
  await expect(recent).toHaveCount(0)
})
