import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const timing of ['目录已就绪', '目录后到', '等待时手动滚动', '等待时移开焦点'] as const) {
  test(`影像核对短目录靠近视口底部，${timing}`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { themePalette: 'mrr', colorScheme: 'light', enableMotion: false },
      layout: { enableMobileAdaptation: true },
    })))
    await page.setViewportSize({ width: 390, height: 900 })
    const url = '**/api/v1/system/data-relations/archives/1/scans?*'
    let release!: () => void
    const held = new Promise<void>((resolve) => { release = resolve })
    const delayed = timing !== '目录已就绪'
    if (delayed) {
      await page.route(url, async (route) => {
        await held
        await route.continue()
      })
    }
    await page.goto('/archive-workbench')
    const input = page.getByRole('textbox', { name: '病案查询值' })
    await input.fill('26070000')
    const requested = page.waitForRequest(url)
    await input.press('Enter')
    await requested

    const nav = page.getByRole('navigation', { name: '病案详情分区' })
    const shortcut = nav.getByRole('button', { name: '影像核对', exact: true })
    const records = nav.getByRole('button', { name: '病案资料', exact: true })
    const section = page.getByRole('region', { name: '影像核对分区' })
    const rows = section.getByRole('group', { name: '有效影像列表' }).getByRole('button')
    if (!delayed) { await expect(rows).toHaveCount(2) }
    await records.press('Enter')
    await expect(page.getByRole('region', { name: '记录观测概况' })).toBeVisible()
    await shortcut.focus()
    // 只给目录留约 205px，足以容纳加载状态，完整两行内容需要约 250px。
    await page.locator('.archive-section-stage').evaluate(el => window.scrollBy(0, el.getBoundingClientRect().top - (innerHeight - 205)))
    await shortcut.press('Enter')
    await expect(section).toBeFocused()
    if (delayed) { await expect(rows).toHaveCount(0) }
    if (timing === '等待时手动滚动') { await page.evaluate(() => window.scrollBy(0, -80)) }
    if (timing === '等待时移开焦点') { await records.focus() }
    const before = await page.evaluate(() => scrollY)
    release()
    await expect(rows).toHaveCount(2)
    if (timing === '等待时手动滚动' || timing === '等待时移开焦点') {
      await page.evaluate(async () => {
        for (let i = 0; i < 3; i++) { await new Promise(requestAnimationFrame) }
      })
      expect(Math.abs(await page.evaluate(() => scrollY) - before)).toBeLessThanOrEqual(1)
      await expect(timing === '等待时手动滚动' ? section : records).toBeFocused()
    }
    else {
      await expect(section).toBeInViewport({ ratio: 0.99 })
      await expect(section).toBeFocused()
    }
  })
}
