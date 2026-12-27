import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { firstBah, prepareReader } from './helpers/reader-sample'

const prefs = 'MRR-ADMIN:archive-local-preferences'
const strip = (page: Page) => page.locator('.thumb-strip')
const modes = (page: Page) => page.getByRole('radiogroup', { name: '影像目录视图' })
const card = (page: Page, n: number) => strip(page).getByRole('button', { name: new RegExp(`^第 ${n} 张影像，`) })
const check = (page: Page, n: number) => strip(page).getByRole('checkbox', { name: `勾选第 ${n} 张影像`, exact: true })
async function visible(page: Page, n: number) {
  const item = card(page, n)
  await expect(item).toHaveAttribute('aria-current', 'true')
  await expect.poll(() => item.evaluate((el) => {
    const root = el.closest('.thumb-strip')!.getBoundingClientRect()
    const rect = el.getBoundingClientRect()
    return rect.top >= root.top - 1 && rect.bottom <= root.bottom + 1
  })).toBe(true)
  await expect(page.locator('.inline-image-viewport img.preview-image.is-loaded')).toHaveAttribute('alt', `第 ${n} 张影像`)
}

async function open(page: Page, total: number, n = 1) {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1366, height: 768 })
  await prepareReader(page, { count: total })
  await page.goto(`/archive?bah=${firstBah}&page=${n}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await visible(page, n)
}

test('长目录直切列表和缩略图，当前原图和勾选保持并复用显示偏好', async ({ page }) => {
  await open(page, 600, 576)
  await check(page, 576).click()
  let fetched = 0
  page.on('request', (request) => {
    if (request.url().endsWith('-575.svg') || request.url().includes('/img/search?')) { fetched++ }
  })
  await modes(page).getByText('列表', { exact: true }).click()
  await expect(strip(page)).toHaveClass(/is-virtual/)
  await visible(page, 576)
  await expect(check(page, 576)).toHaveAttribute('aria-checked', 'true')
  expect(await page.evaluate(key => JSON.parse(localStorage.getItem(key)!).archiveViewMode, prefs)).toBe('list')
  expect(fetched).toBe(0)
  await modes(page).getByText('缩略图', { exact: true }).click()
  await expect(strip(page)).toHaveClass(/\bthumb\b/)
  await visible(page, 576)
  await expect(check(page, 576)).toHaveAttribute('aria-checked', 'true')
  await expect(page.locator('.archive-selection-count')).toHaveText('已选 1 张')
  await modes(page).getByText('列表', { exact: true }).click()
  await page.reload()
  await expect(strip(page)).toHaveClass(/is-virtual/)
  await visible(page, 576)
  await expect(modes(page)).toBeVisible()
})

test('99 张保留原目录与滚动加载，不增加切换栏', async ({ page }) => {
  await open(page, 99)
  await expect(modes(page)).toHaveCount(0)
  await expect(strip(page).locator('.thumb-item')).toHaveCount(20)
  await page.locator('.preview-panel').press('End')
  await visible(page, 99)
  await expect(strip(page).locator('.thumb-item')).toHaveCount(99)
})
