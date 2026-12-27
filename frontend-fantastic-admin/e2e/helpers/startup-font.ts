import type { Page } from '@playwright/test'
import { expect } from '@playwright/test'

// 让应用按实际启动预算选择系统字体。释放迟到资源后，当前文档仍须保留同一套字体。
export async function openHomeWithDelayedFonts(page: Page, beforeRelease?: () => Promise<void>) {
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  await page.route('**/fonts/*.woff2', async (route) => {
    await gate
    await route.continue()
  })
  const fontFamily = () => page.locator('#app').evaluate(el => getComputedStyle(el).getPropertyValue('--mrr-font-sans'))
  let font: string
  try {
    await page.goto('/', { waitUntil: 'commit' })
    await expect(page.locator('html')).toHaveAttribute('data-mrr-startup-font', 'system')
    await expect(page.locator('[data-app-loading]')).toHaveCount(0)
    font = await fontFamily()
    expect(font).toContain('sans-serif')
    expect(font).not.toContain('HarmonyOS Sans SC')
    await beforeRelease?.()
  }
  finally { release() }

  await page.evaluate(() => document.fonts.ready)
  await expect(page.locator('html')).toHaveAttribute('data-mrr-startup-font', 'system')
  expect(await fontFamily()).toBe(font)
}
