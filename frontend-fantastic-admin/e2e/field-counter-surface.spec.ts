import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

async function assertTransparentCounter(field: Locator) {
  const root = field.locator('xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " el-input ") or contains(concat(" ", normalize-space(@class), " "), " el-textarea ")][1]')
  const counter = root.locator('.el-input__count')
  await expect(counter).toBeVisible()
  await expect(counter).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
  const inner = counter.locator('.el-input__count-inner')
  if (await inner.count()) {
    await expect(inner).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
  }
  return counter
}

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const theme of ['light', 'dark'] as const) {
    test(`${palette}/${theme} 字数计数与字段表面一致`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { colorScheme: theme, themePalette: palette, enableMotion: false }, menu: { mode: 'single' } })), { palette, theme })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/settings?section=system')
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(theme === 'dark')
      if (palette === 'gr8r') { await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', 'gr8r') }
      else { await expect(page.locator('html')).not.toHaveAttribute('data-mrr-palette', 'gr8r') }
      const name = page.getByRole('textbox', { name: '系统名称', exact: true })
      await expect(name).toBeEnabled()
      await page.mouse.move(0, 0)
      await assertTransparentCounter(name)
      await name.hover()
      await assertTransparentCounter(name)
      await name.focus()
      const count = await assertTransparentCounter(name)
      await name.fill('合成测试名称')
      await expect(count).toHaveText('6 / 60')
      const note = page.getByRole('textbox', { name: '系统简介', exact: true })
      await note.fill('合成说明'.repeat(45))
      const noteCount = await assertTransparentCounter(note)
      await expect(noteCount).toHaveText('180 / 200')
      await expect(noteCount).toHaveClass(/is-outside/)
      for (const width of [1440, 390]) {
        await page.setViewportSize({ width, height: 900 })
        await expect.poll(async () => {
          const a = await note.boundingBox()
          const b = await noteCount.boundingBox()
          return !!a && !!b && b.y >= a.y + a.height - 1 && b.x >= a.x - 1 && b.x + b.width <= a.x + a.width + 1
        }).toBe(true)
      }
      await page.goto('/settings?section=login-support')
      const help = page.getByRole('textbox', { name: '管理员提示', exact: true })
      await expect(help).toBeVisible()
      await assertTransparentCounter(help)
    })
  }
}
