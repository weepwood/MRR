import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 次要及提示文字的表面对比度`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ palette, scheme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { themePalette: palette, colorScheme: scheme, enableMotion: false }, menu: { mode: 'single' } })), { palette, scheme })
      await page.goto('/')
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
      const results = await page.evaluate(() => {
        const canvas = document.createElement('canvas')
        canvas.width = canvas.height = 1
        const ctx = canvas.getContext('2d')!
        const probe = document.createElement('span')
        document.body.append(probe)
        try {
          const read = (token: string) => {
            probe.style.color = `var(${token})`
            ctx.clearRect(0, 0, 1, 1)
            ctx.fillStyle = getComputedStyle(probe).color
            ctx.fillRect(0, 0, 1, 1)
            return [...ctx.getImageData(0, 0, 1, 1).data]
          }
          const lum = (rgb: number[]) => rgb.slice(0, 3).map(v => v / 255).map(v => v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4).reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0)
          const pairs = ['--text-secondary', '--text-tertiary', '--text-hint'].flatMap(text =>
            ['--mrr-card', '--mrr-background', '--mrr-popover', '--mrr-secondary', '--mrr-muted'].map(surface => ({ text, surface })),
          )
          for (const surface of ['--mrr-card', '--mrr-tone-primary-soft']) {
            pairs.push({ text: '--mrr-tone-primary-ink', surface })
          }
          if (document.documentElement.classList.contains('dark')) {
            for (const surface of ['--mrr-card', '--mrr-popover', '--mrr-muted']) {
              pairs.push({ text: '--mrr-destructive', surface })
            }
          }
          return pairs.map(({ text, surface }) => {
            const fg = read(text)
            const bg = read(surface)
            const a = fg[3] / 255
            const l1 = lum(fg.slice(0, 3).map((v, i) => v * a + bg[i] * (1 - a)))
            const l2 = lum(bg)
            return { text, surface, ratio: (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05) }
          })
        }
        finally { probe.remove() }
      })
      await test.info().attach('contrast-samples', { body: JSON.stringify(results, null, 2), contentType: 'application/json' })
      expect(results.filter(x => x.ratio < 4.5), JSON.stringify(results)).toEqual([])
    })
  }
}
