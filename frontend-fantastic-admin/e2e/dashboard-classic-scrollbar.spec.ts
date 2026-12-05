import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.use({ launchOptions: { ignoreDefaultArgs: ['--hide-scrollbars'], args: ['--disable-features=OverlayScrollbar'] } })
test('390px查询可用宽度与375px历史浮层边界', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: false } })))
  await page.setViewportSize({ width: 390, height: 900 })
  await page.goto('/')
  const lookup = page.locator('.home-lookup')
  await expect(lookup).toBeVisible()
  // Use a real native scrollbar in headless Chromium rather than simulating
  // a narrower viewport or changing the application's layout rules.
  await page.addStyleTag({ content: 'html { scrollbar-width: auto !important; overflow-y: scroll !important; }' })
  await expect.poll(() => page.evaluate(() => innerWidth - document.documentElement.clientWidth)).toBeGreaterThan(0)
  await expect.poll(() => lookup.evaluate(el => el.clientWidth)).toBeGreaterThan(320)
  await expect(lookup.getByRole('button', { name: '查询', exact: true })).toBeVisible()
  await page.setViewportSize({ width: 375, height: 900 })
  const trigger = page.getByRole('button', { name: '最近查询', exact: true })
  await trigger.click()
  const panel = page.getByRole('dialog', { name: '最近查询' })
  await expect(panel).toBeVisible()
  const geometry = () => panel.evaluate((el) => {
    const bounds = el.getBoundingClientRect()
    return { left: bounds.left, right: document.documentElement.clientWidth - bounds.right, overflow: el.scrollWidth - el.clientWidth }
  })
  await expect.poll(async () => { const g = await geometry(); return Math.min(g.left, g.right) }).toBeGreaterThanOrEqual(8)
  await expect.poll(async () => (await geometry()).overflow).toBeLessThanOrEqual(1)
  await page.setViewportSize({ width: 390, height: 900 })
  await expect.poll(async () => { const g = await geometry(); return Math.min(g.left, g.right) }).toBeGreaterThanOrEqual(8)
  await page.keyboard.press('Escape')
  await expect(panel).toBeHidden()
  await expect(trigger).toBeFocused()
})
