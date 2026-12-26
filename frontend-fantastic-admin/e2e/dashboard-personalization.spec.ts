import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('普通模式鼠标长按排序、取消及输入框保护', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/')
  const records = page.locator('[data-widget-id="records"]')
  const stats = page.locator('[data-widget-id="statistics"]')
  const order = () => page.locator('.dashboard-grid > article').evaluateAll(els => els.map(el => (el as HTMLElement).dataset.widgetId))
  await expect(records).toHaveAttribute('role', 'link')
  await expect(stats).toHaveAttribute('role', 'link')
  const before = await order()
  // Locator hover waits for stable, hit-testable geometry before the raw pointer hold.
  await records.locator('.dashboard-widget__icon').hover()
  await page.mouse.down()
  await expect(records).toHaveClass(/is-dragging/)
  const target = (await stats.locator('.dashboard-widget__icon').boundingBox())!
  await page.mouse.move(target.x + target.width / 2, target.y + target.height / 2, { steps: 5 })
  await expect(stats).toHaveClass(/is-drag-over/)
  await expect.poll(async () => (await order()).indexOf('records')).toBeGreaterThan((await order()).indexOf('statistics'))
  await page.mouse.up()
  await expect(records).not.toHaveClass(/is-dragging/)
  expect((await order()).indexOf('records')).toBeGreaterThan((await order()).indexOf('statistics'))
  await expect(page).toHaveURL(/\/$/)
  const changed = await order()
  expect(changed).not.toEqual(before)
  await page.reload()
  await expect.poll(order).toEqual(changed)
  const field = page.getByRole('textbox', { name: '病案号', exact: true })
  await field.hover()
  await page.mouse.down()
  await page.waitForTimeout(450)
  await expect(page.locator('.dashboard-widget.is-dragging')).toHaveCount(0)
  await page.mouse.up()
  await field.fill('123456')
  await expect(field).toHaveValue('123456')
  await records.locator('.dashboard-widget__icon').hover()
  await page.mouse.down()
  await expect(records).toHaveClass(/is-dragging/)
  await page.keyboard.press('Escape')
  await page.mouse.up()
  await expect(records).not.toHaveClass(/is-dragging/)
  expect(await order()).toEqual(changed)
  await expect(page).toHaveURL(/\/$/)
})

for (const [palette, theme] of [['mrr', 'light'], ['mrr', 'dark'], ['gr8r', 'light'], ['gr8r', 'dark']] as const) {
  test(`${palette}/${theme} 独立图标底色与持久化`, async ({ page }, info) => {
    // 小组件色板跟随当前主题方案：MRR 用品牌玫粉，gr8r 用暖色方案的玫粉（rose）。
    const expectedIconColor = {
      mrr: { light: 'rgb(181, 45, 112)', dark: 'rgb(240, 147, 189)' },
      gr8r: { light: 'rgb(168, 58, 100)', dark: 'rgb(239, 154, 185)' },
    }[palette][theme]
    await isolateLocalVisualSettings(page)
    await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { themePalette: palette, colorScheme: theme, enableMotion: false },
      layout: { enableMobileAdaptation: true },
    })), { palette, theme })
    await page.goto('/')
    const card = page.locator('[data-widget-id="archive"]')
    const icon = card.locator('.dashboard-widget__icon')
    const original = await card.evaluate(el => getComputedStyle(el).backgroundColor)
    await page.locator('.dashboard-header').hover()
    await page.getByRole('button', { name: '管理模块' }).click()
    const manager = page.getByRole('dialog', { name: '管理小组件' })
    await expect(manager.locator('.mrr-dialog-shell--business')).toBeVisible()
    expect(await manager.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
    await manager.locator('.widget-manager-item').filter({ hasText: '影像档案袋' }).getByRole('button', { name: '编辑' }).click()
    const editor = page.getByRole('dialog', { name: '编辑小组件' })
    // The close guard returns from editor to manager rather than closing
    // the whole dialog. Reopen the editor to verify the retained subtree.
    await editor.locator('.el-dialog__headerbtn').click()
    await expect(manager).toBeVisible()
    await manager.locator('.widget-manager-item').filter({ hasText: '影像档案袋' }).getByRole('button', { name: '编辑' }).click()
    const size = editor.getByRole('radiogroup', { name: '组件大小', exact: true })
    await expect(size).toHaveClass(/el-segmented/)
    const initialSize = size.getByRole('radio', { checked: true })
    const initialLabel = await initialSize.evaluate(el => el.closest('label')!.textContent!.trim())
    await initialSize.focus()
    await page.keyboard.press('ArrowRight')
    await expect(initialSize).toHaveCount(1)
    await expect(size.getByRole('radio', { name: initialLabel, exact: true })).not.toBeChecked()
    await page.keyboard.press('ArrowLeft')
    await expect(size.getByRole('radio', { name: initialLabel, exact: true })).toBeChecked()
    const icons = editor.getByRole('group', { name: '图标颜色' })
    const surfaces = editor.getByRole('group', { name: '卡片底色' })
    await expect(icons.getByRole('button')).toHaveCount(12)
    await expect(surfaces.getByRole('button')).toHaveCount(12)
    await icons.getByRole('button', { name: '玫粉', exact: true }).click()
    await surfaces.getByRole('button', { name: '湖蓝', exact: true }).click()
    await expect(icons.getByRole('button', { name: '玫粉' })).toHaveAttribute('aria-pressed', 'true')
    await expect(surfaces.getByRole('button', { name: '湖蓝' })).toHaveAttribute('aria-pressed', 'true')
    await page.screenshot({ path: info.outputPath('editor.png') })
    await editor.getByRole('button', { name: '保存', exact: true }).click()
    await manager.getByRole('button', { name: '完成', exact: true }).click()
    await expect(card).toHaveClass(/dashboard-widget--color-cyan/)
    await expect.poll(() => card.evaluate(el => getComputedStyle(el).backgroundColor)).not.toBe(original)
    await expect(icon).toHaveCSS('color', expectedIconColor)
    const current = await card.evaluate(el => getComputedStyle(el).backgroundColor)
    await page.screenshot({ path: info.outputPath('home.png'), fullPage: true })
    await page.reload()
    await expect(card).toHaveCSS('background-color', current)
    await expect(icon).toHaveCSS('color', expectedIconColor)
  })
}

test.describe('触控长按', () => {
  test.use({ hasTouch: true, viewport: { width: 390, height: 900 } })
  test('真实触控事件长按换位，普通滑动不启动拖拽', async ({ page, context }) => {
    await isolateLocalVisualSettings(page)
    await page.goto('/')
    const records = page.locator('[data-widget-id="records"]')
    const stats = page.locator('[data-widget-id="statistics"]')
    await records.scrollIntoViewIfNeeded()
    const client = await context.newCDPSession(page)
    const point = async (id: typeof records) => {
      const icon = id.locator('.dashboard-widget__icon')
      // CDP 直接使用屏幕坐标，先确认入场及重排结束，触点仍命中目标卡片。
      await expect.poll(() => icon.evaluate((el) => {
        for (let node: Element | null = el; node; node = node.parentElement) {
          if (node.getAnimations().some(a => a.pending || a.playState === 'running')) { return false }
        }
        const rect = el.getBoundingClientRect()
        const hit = document.elementFromPoint(Math.round(rect.x + 15), Math.round(rect.y + 15))
        return !!hit && el.closest('[data-widget-id]')?.contains(hit)
      })).toBe(true)
      const rect = (await icon.boundingBox())!
      return { x: Math.round(rect.x + 15), y: Math.round(rect.y + 15) }
    }
    const start = await point(records)
    const end = await point(stats)
    await client.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [start] })
    await expect(records).toHaveClass(/is-dragging/)
    await client.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [end] })
    await expect(stats).toHaveClass(/is-drag-over/)
    const draft = await page.locator('.dashboard-grid > article').evaluateAll(els => els.map(el => (el as HTMLElement).dataset.widgetId))
    expect(draft.indexOf('records')).toBeGreaterThan(draft.indexOf('statistics'))
    await client.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
    await expect(records).not.toHaveClass(/is-dragging/)
    const order = await page.locator('.dashboard-grid > article').evaluateAll(els => els.map(el => (el as HTMLElement).dataset.widgetId))
    expect(order.indexOf('records')).toBeGreaterThan(order.indexOf('statistics'))
    await expect(page).toHaveURL(/\/$/)
    const next = await point(records)
    await client.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [next] })
    await client.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x: next.x, y: next.y - 80 }] })
    await page.waitForTimeout(420)
    await expect(page.locator('.dashboard-widget.is-dragging')).toHaveCount(0)
    await client.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
    await client.detach()
  })
})

test('调整布局的拖动手柄使用共享键盘提示', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/')
  await page.locator('.dashboard-header').hover()
  await page.getByRole('button', { name: '调整布局', exact: true }).click()
  const handle = page.getByRole('button', { name: '拖动小组件', exact: true }).first()
  await handle.focus()
  await expect(handle).toBeFocused()
  const tip = page.locator('.mrr-tooltip:visible').filter({ hasText: '拖动小组件' })
  await expect(tip).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(tip).toBeHidden()
  await expect(handle).toBeFocused()
  await page.getByRole('button', { name: '完成调整', exact: true }).click()
  await expect(handle).toHaveCount(0)
})
