import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

const directories = [
  { name: '系统设置', route: '/settings?section=archive', selector: '.settings-sidebar' },
  { name: 'UI 组件', route: '/ui-components', selector: '.gallery-directory' },
] as const

for (const { name, route, selector } of directories) {
  for (const mode of ['static', 'fixed', 'sticky'] as const) {
    test(`${name}目录仅与可见顶栏保留紧凑间距（${mode}）`, async ({ page }) => {
      await page.setViewportSize({ width: 1440, height: 800 })
      await isolateLocalVisualSettings(page)
      await page.addInitScript(mode => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        app: { colorScheme: 'light', enableMotion: false },
        menu: { mode: 'single' },
        topbar: { mode },
        tabbar: { enable: mode === 'fixed' },
        toolbar: { enable: true },
        layout: { enableMobileAdaptation: true },
      })), mode)
      await page.goto(route)
      const directory = page.locator(selector)
      const topbar = page.locator(`.topbar-${mode}`)
      await expect(directory).toHaveCSS('position', 'sticky')
      await expect(topbar).toBeVisible()
      const standardGap = await directory.evaluate(el => Number.parseFloat(getComputedStyle(el.closest('.mrr-page-shell')!).rowGap))
      expect(standardGap).toBeGreaterThan(0)
      const initialTop = (await directory.boundingBox())!.y
      await expect(initialTop).toBeGreaterThan(96)
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollHeight - window.innerHeight)).toBeGreaterThan(240)
      await page.evaluate(() => window.scrollTo(0, 220))
      await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(220)
      // scrollY 同步变化，顶栏依赖异步 scroll 事件。先确认向下滚动已被处理，再反向滚动。
      if (mode === 'sticky') { await expect(topbar).toHaveClass(/\bhide\b/) }
      const gap = () => directory.evaluate((el, mode) => {
        const bottom = document.querySelector(`.topbar-${mode}`)!.getBoundingClientRect().bottom
        return el.getBoundingClientRect().top - Math.max(0, bottom)
      }, mode)
      await expect.poll(async () => Math.abs(await gap() - standardGap)).toBeLessThanOrEqual(1)
      if (mode === 'sticky') {
        await page.evaluate(() => window.scrollTo(0, 180))
        await expect(topbar).not.toHaveClass(/\bhide\b/)
        await expect.poll(async () => Math.abs(await gap() - standardGap)).toBeLessThanOrEqual(1)
      }
      await page.evaluate(() => window.scrollTo(0, 0))
      await expect.poll(async () => Math.abs((await directory.boundingBox())!.y - initialTop)).toBeLessThanOrEqual(1)
      await page.setViewportSize({ width: 760, height: 800 })
      await expect(directory).toHaveCSS('position', 'static')
    })
  }
}
