import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, prepareReader } from './helpers/reader-sample'

const current = (page: Page) => page.locator('.inline-image-viewport img.preview-image')
const selection = (page: Page) => page.locator('.archive-selection-count')

async function startReading(page: Page) {
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await expect(current(page)).toHaveClass(/is-loaded/)
  await page.locator('.preview-panel').focus()
}

test('原图未就绪时回车不选页，不排队，保留手动勾选和明确取消', async ({ page }) => {
  const gate = holdRequest()
  await prepareReader(page)
  await page.route('**/reader-sample/*-1.svg', async (route) => {
    await gate.ready
    await route.fallback()
  })
  try {
    await startReading(page)
    await page.keyboard.press('ArrowRight')
    await expect(current(page)).toHaveAttribute('src', /-1\.svg$/)
    expect(await current(page).evaluate((img: HTMLImageElement) => img.naturalWidth)).toBe(0)
    await page.keyboard.press('Enter')
    await expect(selection(page)).toHaveText('已选 0 张')
    await expect(page.locator('.inline-image-viewport .img-loading-tip')).toHaveText('第 2 张影像加载中…')
    await expect(page.getByText('第 2 张影像尚未就绪，请看清后再按回车')).toBeVisible()
    await expect(page.getByRole('button', { name: /打印选中页面/ })).toBeDisabled()
    const checkbox = page.locator('.thumb-check').nth(1)
    await checkbox.click()
    await expect(checkbox).toHaveAttribute('aria-checked', 'true')
    await page.locator('.preview-panel').focus()
    await page.keyboard.press('Shift+Enter')
    await expect(checkbox).toHaveAttribute('aria-checked', 'false')
    await page.keyboard.press('Enter')
    gate.release()
    await expect(current(page)).toHaveClass(/is-loaded/)
    await expect(checkbox).toHaveAttribute('aria-checked', 'false')
    await page.keyboard.press('Enter')
    await expect(checkbox).toHaveAttribute('aria-checked', 'true')
    await expect(selection(page)).toHaveText('已选 1 张')
  }
  finally { gate.release() }
})

test('同一轮快速翻页和回车不能沿用旧页就绪状态，迟到的影像不能切回或勾选', async ({ page }) => {
  const gate = holdRequest()
  const sent = holdRequest()
  await prepareReader(page)
  await page.route('**/reader-sample/*-1.svg', async (route) => {
    sent.release()
    await gate.ready
    await route.fallback()
  })
  try {
    await startReading(page)
    await page.locator('.preview-panel').evaluate((el) => {
      for (const key of ['ArrowRight', 'Enter']) {
        el.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }))
      }
    })
    await sent.ready
    await expect(current(page)).toHaveAttribute('src', /-1\.svg$/)
    await expect(selection(page)).toHaveText('已选 0 张')
    await page.keyboard.press('ArrowRight')
    await expect(current(page)).toHaveAttribute('src', /-2\.svg$/)
    await expect(current(page)).toHaveClass(/is-loaded/)
    const late = page.waitForResponse(r => r.url().endsWith('-1.svg'))
    gate.release()
    await (await late).finished()
    await expect(current(page)).toHaveAttribute('src', /-2\.svg$/)
    await page.keyboard.press('Enter')
    await expect(page.locator('.thumb-check').nth(2)).toHaveAttribute('aria-checked', 'true')
    await expect(selection(page)).toHaveText('已选 1 张')
  }
  finally { gate.release() }
})

test('加载失败时拒绝回车选页，原图重试成功后才接受下一次按键', async ({ page }) => {
  let fail = true
  await prepareReader(page)
  await page.route('**/reader-sample/*-1.svg', route => fail ? route.fulfill({ status: 503, body: '' }) : route.fallback())
  await startReading(page)
  await page.keyboard.press('ArrowRight')
  const retry = page.getByRole('button', { name: '重试当前影像' })
  await expect(retry).toBeVisible()
  await page.keyboard.press('Enter')
  await expect(selection(page)).toHaveText('已选 0 张')
  fail = false
  await retry.click()
  await expect(current(page)).toHaveClass(/is-loaded/)
  await expect(selection(page)).toHaveText('已选 0 张')
  await page.locator('.preview-panel').press('Enter')
  await expect(selection(page)).toHaveText('已选 1 张')
})
