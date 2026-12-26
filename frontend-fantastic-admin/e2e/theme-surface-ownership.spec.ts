import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

// Read rendered sRGB channels, including modern color() computed values.
// The canvas conversion is local and uses only generated color samples.
for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 搜索表面跟随主色与可读空态`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ scheme, palette }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { colorScheme: scheme, themePalette: palette, themeColor: '#C2410C', enableMotion: false }, menu: { mode: 'single' } })), { scheme, palette })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/')
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
      await page.getByRole('button', { name: /^搜索/ }).click()
      const dialog = page.getByRole('dialog', { name: '导航搜索' })
      const search = dialog.getByRole('textbox', { name: '搜索页面' })
      await expect(search).toBeFocused()
      await expect(page.locator('.el-overlay.mrr-vscode-search-overlay:visible')).toHaveCSS('background-color', 'rgba(15, 23, 42, 0.28)')
      await search.fill('yx')
      const selected = dialog.locator('.mrr-nav-slider')
      await expect(dialog.getByRole('option', { selected: true })).toHaveCount(1)
      await expect(selected).toBeVisible()
      const problems: string[] = []
      const paint = await selected.evaluate((el) => {
        const probe = document.createElement('span')
        probe.style.backgroundColor = 'var(--mrr-tone-primary-soft)'
        probe.style.borderColor = 'var(--mrr-tone-primary-border)'
        el.append(probe)
        const actual = getComputedStyle(el, '::before')
        const target = getComputedStyle(probe)
        const result = { actual: actual.backgroundColor, expected: target.backgroundColor, border: actual.borderTopColor, expectedBorder: target.borderTopColor }
        probe.remove()
        return result
      })
      if (paint.actual !== paint.expected || paint.border !== paint.expectedBorder) { problems.push(`selected surface: ${JSON.stringify(paint)}`) }
      await search.fill('zzzzzz')
      const empty = dialog.getByText('没有找到你想要的', { exact: true })
      await expect(empty).toBeVisible()
      const ratio = await empty.evaluate((el) => {
        const ctx = document.createElement('canvas').getContext('2d')!
        const read = (value: string) => {
          ctx.clearRect(0, 0, 1, 1)
          ctx.fillStyle = value
          ctx.fillRect(0, 0, 1, 1)
          return [...ctx.getImageData(0, 0, 1, 1).data]
        }
        const bg = read(getComputedStyle(el.closest('.mrr-nav-results')!).backgroundColor)
        const fg = read(getComputedStyle(el).color)
        const alpha = fg[3] / 255
        const lum = (rgb: number[]) => rgb.slice(0, 3).map(v => v / 255).map(v => v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4).reduce((s, v, i) => s + v * [0.2126, 0.7152, 0.0722][i], 0)
        const a = lum(fg.slice(0, 3).map((v, i) => v * alpha + bg[i] * (1 - alpha)))
        const b = lum(bg)
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05)
      })
      test.info().annotations.push({ type: 'empty-contrast', description: `${ratio.toFixed(2)}:1` })
      if (ratio < 4.5) { problems.push(`empty contrast: ${ratio.toFixed(2)}:1`) }
      expect(problems, problems.join('\n')).toEqual([])
    })
  }
}
