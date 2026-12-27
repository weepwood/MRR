import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('帮助入口读取失败只保留实时 API，重试期间不展示默认地址，恢复后按配置区分入口', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 390, height: 844 })
  let attempts = 0
  let resume!: () => void
  const pending = new Promise<void>((resolve) => { resume = resolve })
  await page.route('**/api/v1/public/config/documentation', async (route) => {
    attempts++
    if (attempts === 1) {
      await route.fulfill({ json: { code: 500, message: '模拟内部错误' } })
      return
    }
    await pending
    await route.fulfill({ json: { code: 200, data: {
      documentationUserGuideUrl: '/manual/',
      documentationDeveloperUrl: '',
      documentationOperationsUrl: '/ops/',
    } } })
  })
  await page.goto('/help')
  const entries = page.getByRole('region', { name: '文档入口' })
  const failure = page.getByRole('alert').filter({ hasText: '文档链接加载失败' })
  await expect(failure).toBeVisible()
  await expect(page.getByText('模拟内部错误')).toHaveCount(0)
  await expect(entries.getByRole('button')).toHaveCount(1)
  await expect(entries.getByRole('button', { name: /打开文档.*实时 API 文档/ })).toBeEnabled()

  try {
    await failure.getByRole('button', { name: '重试' }).press('Enter')
    await expect.poll(() => attempts).toBe(2)
    await expect(page.getByRole('status', { name: '内容加载中' })).toBeVisible()
    await expect(entries.getByRole('button')).toHaveCount(1)
    await expect(failure).toHaveCount(0)
  }
  finally { resume() }
  await expect(entries.getByRole('button', { name: /打开文档.*用户使用手册/ })).toBeFocused()
  await expect(entries.getByRole('button', { name: /打开文档.*运维指南/ })).toBeEnabled()
  await expect(entries.getByRole('button', { name: '未配置', exact: true })).toBeDisabled()
  await expect(entries.getByRole('button')).toHaveCount(4)
  expect(attempts).toBe(2)
})

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 帮助文档统一卡面，只有不可用操作禁用`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.route('**/api/v1/public/config/documentation', route => route.fulfill({ json: { code: 200, data: { documentationUserGuideUrl: '', documentationDeveloperUrl: '', documentationOperationsUrl: '' } } }))
      await page.addInitScript(({ palette, scheme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { themePalette: palette, colorScheme: scheme, enableMotion: false }, layout: { enableMobileAdaptation: true } })), { palette, scheme })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/help')
      const cards = page.getByRole('region', { name: '文档入口' }).locator('.documentation-card')
      await expect(cards).toHaveCount(4)
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
      await expect(cards.getByRole('button', { name: '未配置', exact: true })).toHaveCount(3)
      for (const button of await cards.getByRole('button', { name: '未配置', exact: true }).all()) { await expect(button).toBeDisabled() }
      await expect(cards.getByRole('button', { name: '打开文档' })).toBeEnabled()
      for (const width of [1440, 390, 320]) {
        await page.setViewportSize({ width, height: 900 })
        await expect.poll(() => cards.evaluateAll(els => els.every((el) => {
          const probe = document.createElement('span')
          probe.style.backgroundColor = 'var(--mrr-card)'
          el.append(probe)
          const style = getComputedStyle(el)
          const expected = getComputedStyle(probe).backgroundColor
          probe.remove()
          const button = el.querySelector('button')!.getBoundingClientRect()
          const b = el.getBoundingClientRect()
          return el.classList.contains('mrr-section-card') && style.backgroundColor === expected && style.opacity === '1' && button.left >= b.left - 1 && button.right <= b.right + 1
        }))).toBe(true)
        await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
      }
    })
  }
}
