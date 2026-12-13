import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const palette of ['mrr', 'gr8r']) {
  for (const scheme of ['light', 'dark']) {
    test(`独立页面在 ${palette}/${scheme} 下使用主题卡片且不横向溢出`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.emulateMedia({ reducedMotion: 'reduce' })
      await page.addInitScript(({ palette, scheme }) => {
        localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
          app: { themePalette: palette, colorScheme: scheme, enableMotion: false },
        }))
      }, { palette, scheme })
      await page.setViewportSize({ width: 390, height: 844 })
      const root = page.locator('html')
      for (const [url, selector] of [['/status', '.state-panel'], ['/idcard', '.search-card'], ['', '.left-top']]) {
        if (url) {
          await page.goto(url)
        }
        else {
          await page.getByRole('textbox', { name: '患者身份证号' }).fill('000000200001010001')
          await page.getByRole('button', { name: '查询病案' }).click()
          await expect(page.locator('.thumb-item')).toHaveCount(14)
        }
        const card = page.locator(selector)
        await expect(card).toBeVisible()
        await expect(root).toHaveAttribute('data-mrr-palette', palette)
        await expect.poll(() => root.evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
        await expect.poll(() => root.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
        const colors = await card.evaluate((el) => {
          const probe = document.createElement('span')
          probe.style.backgroundColor = 'var(--mrr-card)'
          el.append(probe)
          const expected = getComputedStyle(probe).backgroundColor
          probe.remove()
          return { expected, actual: getComputedStyle(el).backgroundColor }
        })
        expect(colors.actual).toBe(colors.expected)
        expect(colors.actual).not.toBe('rgba(0, 0, 0, 0)')
      }
    })
  }
}
