import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
})

test('短工作台的滚动范围不重复计算工具栏和标签栏', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false },
    tabbar: { enable: true },
    toolbar: { enable: true },
  })))
  await page.setViewportSize({ width: 1920, height: 1080 })
  await page.goto('/')
  await expect(page.locator('.home-lookup')).toBeVisible()
  const main = page.getByRole('main')
  await expect.poll(() => main.evaluate((el) => {
    const doc = document.documentElement
    return {
      belowBars: el.getBoundingClientRect().top > 0,
      fills: Math.abs(el.getBoundingClientRect().bottom - innerHeight) <= 1,
      noOverflow: doc.scrollHeight <= innerHeight + 1 && doc.scrollWidth <= innerWidth + 1,
    }
  })).toEqual({ belowBars: true, fills: true, noOverflow: true })
  await page.mouse.move(900, 750)
  await page.mouse.wheel(0, 500)
  await expect(page.locator('.home-lookup')).toBeInViewport()
  expect(await page.evaluate(() => scrollY)).toBe(0)
})

test('统计明细在 2K 以上可读六列，收窄恢复五列，窗口变化保留草稿', async ({ page }) => {
  await page.setViewportSize({ width: 1920, height: 1080 })
  await page.goto('/statistics-detail')
  const cards = page.locator('.archive-folder-card')
  const columns = () => cards.evaluateAll((list) => {
    const first = list[0]?.getBoundingClientRect()
    return list.filter(item => Math.abs(item.getBoundingClientRect().top - first.top) <= 1).length
  })
  await expect(cards).toHaveCount(20)
  await expect.poll(columns).toBe(5)
  const keyword = page.locator('.mrr-filter-bar input').first()
  await keyword.fill('DRAFT')
  for (const width of [2560, 3440]) {
    await page.setViewportSize({ width, height: 1440 })
    await expect.poll(columns).toBe(6)
    await expect(cards).toHaveCount(18)
    const shell = page.locator('.mrr-page-shell').first()
    await expect.poll(() => shell.evaluate((el) => {
      const main = el.closest('main')!.getBoundingClientRect()
      const rect = el.getBoundingClientRect()
      return rect.width > 1900 && rect.width <= 2160 && Math.abs(main.left + main.right - rect.left - rect.right) <= 1
        && document.documentElement.scrollWidth <= innerWidth + 1
    })).toBe(true)
    await expect(keyword).toHaveValue('DRAFT')
    expect(await cards.first().evaluate(el => el.getBoundingClientRect().width)).toBeGreaterThanOrEqual(300)
  }
  await page.setViewportSize({ width: 1920, height: 1080 })
  await expect.poll(columns).toBe(5)
  await expect(cards).toHaveCount(20)
  await expect(keyword).toHaveValue('DRAFT')
})
