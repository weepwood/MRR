import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { firstBah, prepareReader } from './helpers/reader-sample'
import { trackResizeErrors } from './helpers/resize-errors'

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

for (const total of [100, 600]) {
  test(`${total} 张单列目录远跳和返回有界，焦点与选页使用原下标`, async ({ page }) => {
    await open(page, total)
    const root = strip(page)
    const rows = root.locator('.thumb-item')
    const count = () => rows.count()
    await expect(modes(page)).toBeVisible()
    await card(page, 1).focus()
    const initialHeight = await root.evaluate(el => el.scrollHeight)
    await page.keyboard.press('End')
    await visible(page, total)
    expect(await count()).toBeLessThanOrEqual(21)
    await expect(card(page, total)).toBeFocused()
    await expect.poll(() => root.locator('.thumb-media img').count()).toBeLessThan(12)
    await expect.poll(() => card(page, total).locator('img').first().evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
    expect(Math.abs(await root.evaluate(el => el.scrollHeight) - initialHeight)).toBeLessThanOrEqual(1)
    await page.keyboard.press('Enter')
    await expect(check(page, total)).toHaveAttribute('aria-checked', 'true')
    await page.keyboard.press('Home')
    await visible(page, 1)
    await expect(card(page, 1)).toBeFocused()
    expect(await count()).toBeLessThanOrEqual(21)
    await expect(card(page, total)).toHaveCount(0)
    await page.keyboard.press('End')
    await visible(page, total)
    await expect(check(page, total)).toHaveAttribute('aria-checked', 'true')
    await expect(check(page, total - 1)).toHaveAttribute('aria-checked', 'false')
    await page.keyboard.press('Shift+Enter')
    await expect(page.locator('.archive-selection-count')).toHaveText('已选 0 张')
  })
}

test('侧栏独立滚动保留焦点且不误翻页，原位置的勾选仍指向同一张', async ({ page }) => {
  await open(page, 600)
  const root = strip(page)
  await check(page, 1).focus()
  await root.evaluate((el) => { el.scrollTop = el.scrollHeight })
  await expect(card(page, 600)).toBeInViewport()
  await expect(check(page, 1)).toBeFocused()
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 600 张')
  await page.keyboard.press('Enter')
  await expect(check(page, 1)).toHaveAttribute('aria-checked', 'true')
  await expect(check(page, 600)).toHaveAttribute('aria-checked', 'false')
  await card(page, 600).focus()
  await visible(page, 600)
  await expect(card(page, 1)).toHaveCount(0)
  await page.keyboard.press('Home')
  await visible(page, 1)
  await expect(check(page, 1)).toHaveAttribute('aria-checked', 'true')
})

test('初始链接定位与连续翻页不依赖前段卡片，越过窗口仍可范围选择和撤销', async ({ page }) => {
  await open(page, 600, 382)
  const root = strip(page)
  expect(await root.locator('.thumb-item').count()).toBeLessThanOrEqual(21)
  await card(page, 382).focus()
  for (let n = 383; n <= 403; n++) {
    await page.keyboard.press('ArrowRight')
    await visible(page, n)
    await expect(card(page, n)).toBeFocused()
  }
  await card(page, 403).click({ modifiers: ['Control'] })
  await page.locator('.preview-panel').press('End')
  await visible(page, 600)
  await card(page, 600).click({ modifiers: ['Shift'] })
  await expect(page.locator('.archive-selection-count')).toHaveText('已选 198 张')
  await page.locator('.preview-panel').press('Control+z')
  await expect(page.locator('.archive-selection-count')).toHaveText('已选 1 张')
  await expect(check(page, 600)).toHaveAttribute('aria-checked', 'false')
  expect(await root.locator('.thumb-item').count()).toBeLessThanOrEqual(21)
})

test('末页跨单列和窄屏多列往返仍跟随当前影像，恢复单列后释放卡片', async ({ page }) => {
  await open(page, 600, 600)
  const root = strip(page)
  await page.setViewportSize({ width: 730, height: 850 })
  await expect.poll(() => root.evaluate((el) => {
    const active = el.querySelector('.thumb-item.active')?.getBoundingClientRect()
    const r = el.getBoundingClientRect()
    return !!active && active.top < r.bottom && active.bottom > r.top && active.width < r.width / 2
  })).toBe(true)
  await expect(card(page, 600)).toHaveAttribute('aria-current', 'true')
  await page.setViewportSize({ width: 1366, height: 750 })
  await visible(page, 600)
  await expect.poll(() => root.locator('.thumb-item').count()).toBeLessThanOrEqual(21)
  await page.locator('.preview-panel').press('Home')
  await visible(page, 1)
})

test('大档案桌面和窄屏往返时不触发尺寸通知循环，不丢失当前位置和选页', async ({ page }) => {
  const errors = await trackResizeErrors(page)
  await open(page, 600, 59)
  await check(page, 59).click()
  for (const width of [375, 1280, 375, 730, 375, 1366]) {
    await page.setViewportSize({ width, height: 900 })
    await page.evaluate(async () => {
      for (let frame = 0; frame < 5; frame++) { await new Promise(requestAnimationFrame) }
    })
    await expect(card(page, 59)).toHaveAttribute('aria-current', 'true')
    await expect(check(page, 59)).toHaveAttribute('aria-checked', 'true')
    await expect(page.locator('.archive-selection-count')).toHaveText('已选 1 张')
    await expect.poll(() => strip(page).evaluate((el) => {
      const active = el.querySelector('.thumb-item.active')?.getBoundingClientRect()
      const viewport = el.getBoundingClientRect()
      return !!active && active.top < viewport.bottom && active.bottom > viewport.top
    })).toBe(true)
    if (width > 1000) {
      await visible(page, 59)
      await expect.poll(() => strip(page).locator('.thumb-item').count()).toBeLessThanOrEqual(21)
    }
  }
  expect(errors).toEqual([])
})

test('不同高度的缩略图保留逐批加载，不能套用等高行定位', async ({ page }) => {
  await open(page, 100)
  await page.addStyleTag({ content: '.thumb-strip.thumb .thumb-item:nth-child(even){padding-bottom:40px !important}' })
  await expect(strip(page).locator('.load-hint')).toBeVisible()
  await page.locator('.preview-panel').press('End')
  await visible(page, 100)
  await expect(strip(page).locator('.thumb-item')).toHaveCount(100)
  await page.locator('.preview-panel').press('Home')
  await visible(page, 1)
})

test('同数量的分类切换后继续使用新分类的行和影像，远跳不恢复旧目录', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1366, height: 768 })
  await page.goto('/archive?bah=00800999')
  const tabs = page.locator('button.type-tab:enabled')
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await tabs.nth(4).click()
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 150 张')
  await visible(page, 1)
  for (const index of [1, 2, 3, 4]) {
    await tabs.nth(index).click()
    await expect(page.locator('.archive-image-position')).toHaveText('1 / 150 张')
    await visible(page, 1)
    await page.locator('.preview-panel').press('End')
    await visible(page, 150)
    expect(await strip(page).locator('.thumb-item').count()).toBeLessThanOrEqual(21)
    const active = card(page, 150)
    const label = (await tabs.nth(index).locator('.type-tab-label').textContent())?.trim() ?? ''
    expect(label).toBeTruthy()
    await expect(active.locator('small')).toHaveText(label)
    await expect.poll(() => active.locator('.thumb-media img').first().evaluate((el: HTMLImageElement) => {
      const current = document.querySelector<HTMLImageElement>('.preview-image.is-loaded')
      return el.naturalWidth > 0 && el.src === current?.src
    })).toBe(true)
  }
})

test('本地偏好为列表时首次打开远页不先渲染整批缩略图', async ({ page }) => {
  await page.addInitScript((key) => {
    localStorage.setItem(key, JSON.stringify({ archiveViewMode: 'list' }))
    const observer = new MutationObserver(() => {
      if (document.querySelector('.thumb-strip.thumb .thumb-item')) {
        document.documentElement.dataset.unexpectedThumb = 'yes'
        observer.disconnect()
      }
    })
    observer.observe(document, { childList: true, subtree: true })
  }, prefs)
  await page.goto('/archive?bah=00800999&page=576')
  await expect(strip(page)).toHaveClass(/is-virtual/)
  await visible(page, 576)
  expect(await page.evaluate(() => document.documentElement.dataset.unexpectedThumb)).toBeUndefined()
})

test('筛选后不足百张，在非首批页切换目录仍能定位原图', async ({ page }) => {
  await open(page, 100)
  await page.locator('button.type-tab:enabled').filter({ hasText: '97' }).click()
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 97 张')
  await page.locator('.preview-panel').press('End')
  await visible(page, 97)
  await check(page, 97).click()
  for (const name of ['列表', '缩略图']) {
    await modes(page).getByText(name, { exact: true }).click()
    await visible(page, 97)
    await expect(check(page, 97)).toHaveAttribute('aria-checked', 'true')
  }
})
