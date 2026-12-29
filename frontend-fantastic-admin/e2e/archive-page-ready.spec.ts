import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, prepareReader } from './helpers/reader-sample'
import { keepReaderToolbarVisible } from './helpers/reading-settings'

const current = (page: Page) => page.locator('.inline-image-viewport img.preview-image')
const selection = (page: Page) => page.locator('.archive-selection-count')

async function startReading(page: Page) {
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await expect(current(page)).toHaveClass(/is-loaded/)
  // 启动时影像可能先加载完，等阅读区真正可见、获焦后再发送快捷键。
  const reader = page.locator('.preview-panel')
  await expect(reader).toBeVisible()
  await reader.focus()
  await expect(reader).toBeFocused()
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
  await keepReaderToolbarVisible(page)
  let fail = true
  await prepareReader(page)
  await page.route('**/reader-sample/*-1.svg', route => fail ? route.fulfill({ status: 503, body: '' }) : route.fallback())
  await startReading(page)
  await page.keyboard.press('ArrowRight')
  const retry = page.getByRole('button', { name: '重试当前影像' })
  await expect(retry).toBeVisible()
  await page.keyboard.press('Enter')
  await expect(selection(page)).toHaveText('已选 0 张')
  await page.keyboard.press('Space')
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await expect(page.getByRole('combobox', { name: '影像分类' })).toBeDisabled()
  fail = false
  await retry.click()
  await expect(current(page)).toHaveClass(/is-loaded/)
  await expect(selection(page)).toHaveText('已选 0 张')
  await page.keyboard.press('Enter')
  await expect(selection(page)).toHaveText('已选 1 张')
})

test('连续浏览只按当前页判断，失败页重试成功后恢复按键和分类', async ({ page }) => {
  let fail = true
  await prepareReader(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archivePreviewMode: 'scroll' })))
  await page.route('**/reader-sample/*-1.svg', route => fail ? route.fulfill({ status: 503, body: '' }) : route.fallback())
  const first = holdRequest()
  await page.route('**/reader-sample/*-0.svg', async (route) => {
    await first.ready
    await route.fallback()
  })
  const panel = page.locator('.preview-panel')
  const category = panel.getByRole('combobox', { name: '影像分类' })
  const retry = panel.getByRole('button', { name: '重试当前影像' })
  try {
    await page.goto(`/archive?bah=${firstBah}&page=2`, { waitUntil: 'domcontentloaded' })
    await expect(page.locator('.archive-download-all')).toBeEnabled()
    await expect(retry).toBeVisible()
  }
  finally { first.release() }
  // 上一页的原图撑开占位页，当前失败页的重试操作仍要可见。
  await expect(panel.locator('.continuous-page').first().locator('img')).toHaveClass(/is-loaded/)
  await expect(retry).toBeInViewport()
  await panel.press('Enter')
  await expect(selection(page)).toHaveText('已选 0 张')
  await expect(category).toBeDisabled()
  fail = false
  await retry.press('Enter')
  await expect(category).toBeEnabled()
  await page.keyboard.press('Enter')
  await expect(page.locator('.thumb-check').nth(1)).toHaveAttribute('aria-checked', 'true')
  await expect(selection(page)).toHaveText('已选 1 张')
})

test('退出全屏时目录焦点与当前影像一致，Tab 勾选和后续聚焦不回到旧页', async ({ page }) => {
  await prepareReader(page)
  await startReading(page)
  const thumbs = page.locator('.thumb-item')
  await thumbs.first().press('Space')
  const viewer = page.locator('.el-image-viewer__wrapper')
  await viewer.press('ArrowRight')
  await expect(viewer.locator('.viewer-progress')).toHaveText('2 / 6')
  await page.keyboard.press('Escape')
  await expect(thumbs.nth(1)).toBeFocused()
  await page.keyboard.press('Tab')
  const check = thumbs.nth(1).getByRole('checkbox')
  await expect(check).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(check).toHaveAttribute('aria-checked', 'true')
  await expect(thumbs.first().getByRole('checkbox')).toHaveAttribute('aria-checked', 'false')
  await thumbs.nth(4).focus()
  await expect(current(page)).toHaveAttribute('src', /-4\.svg$/)
})

test('全屏失败后用鼠标重试当前页，恢复前不能选页、改分类或切换尺寸', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  let fail = true
  await prepareReader(page)
  await page.route('**/reader-sample/*-1.svg', route => fail ? route.fulfill({ status: 404, body: '' }) : route.fallback())
  await startReading(page)
  await page.keyboard.press('Space')
  const viewer = page.locator('.el-image-viewer__wrapper')
  await viewer.press('ArrowRight')
  const retry = viewer.getByRole('button', { name: '重试当前影像' })
  await expect(retry).toBeVisible()
  await viewer.press('Enter')
  await expect(selection(page)).toHaveText('已选 0 张')
  await expect(viewer.locator('.viewer-selection-action')).toBeDisabled()
  await expect(viewer.getByRole('combobox', { name: '影像分类' })).toBeDisabled()
  const original = viewer.getByRole('button', { name: '按原始尺寸查看' })
  await expect(original).toBeDisabled()
  // 提示被鼠标悬停时会暂停消失计时，不能挡住恢复后的尺寸切换按钮。
  const notice = page.locator('.el-message').filter({ hasText: '尚未就绪' })
  await expect(notice).toBeVisible()
  const toolbar = await viewer.locator('.mrr-floating-viewer-toolbar').boundingBox()
  expect(await notice.evaluate(el => el.offsetTop)).toBeGreaterThanOrEqual(toolbar!.y + toolbar!.height)
  fail = false
  await retry.click()
  await expect(viewer.locator('.el-image-viewer__img')).toHaveAttribute('src', /-1\.svg$/)
  await expect(original).toBeEnabled()
  await expect(viewer.getByRole('combobox', { name: '影像分类' })).toBeEnabled()
  await expect(selection(page)).toHaveText('已选 0 张')
  await page.keyboard.press('Enter')
  await expect(page.locator('.thumb-check').nth(1)).toHaveAttribute('aria-checked', 'true')
  await original.click()
  await expect(viewer.locator('.el-image-viewer__img')).toHaveCSS('max-height', 'none')
  await viewer.getByRole('button', { name: '适应窗口' }).click()
  await expect(viewer.locator('.el-image-viewer__img')).toHaveCSS('max-height', '100%')
  await page.mouse.click(10, 100)
  await expect(viewer).toBeHidden()
})

test('平铺与全屏均按当前原图就绪状态选页，迟到的旧图不能解除限制', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  const gate = holdRequest()
  await prepareReader(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' })))
  await page.route('**/reader-sample/*-1.svg', async (route) => {
    await gate.ready
    await route.fallback()
  })
  try {
    await page.goto(`/archive?bah=${firstBah}`)
    await expect(page.getByRole('button', { name: '全选当前类型' })).toBeEnabled()
    const cards = page.locator('.archive-wall-card')
    await cards.nth(1).press('Enter')
    await expect(cards.nth(1)).toHaveAttribute('aria-pressed', 'false')
    await expect(cards.first().locator('img')).toHaveClass(/is-loaded/)
    await cards.first().press('Space')
    const viewer = page.locator('.el-image-viewer__wrapper')
    await expect(viewer.getByRole('button', { name: '放大', exact: true })).toBeEnabled()
    await viewer.evaluate((el) => {
      for (const key of ['ArrowRight', 'Enter']) {
        el.dispatchEvent(new KeyboardEvent('keydown', { key, code: key, bubbles: true, cancelable: true }))
      }
    })
    await expect(viewer.locator('.el-image-viewer__img')).toHaveAttribute('src', /-1\.svg$/)
    await expect(cards.first()).toHaveAttribute('aria-pressed', 'false')
    await viewer.press('Enter')
    await expect(cards.nth(1)).toHaveAttribute('aria-pressed', 'false')
    await viewer.press('ArrowRight')
    await expect(viewer.locator('.viewer-progress')).toHaveText('3 / 6')
    await expect(viewer.getByRole('button', { name: '放大', exact: true })).toBeEnabled()
    gate.release()
    await expect(cards.nth(1).locator('img')).toHaveClass(/is-loaded/)
    await viewer.press('Enter')
    await expect(cards.nth(2)).toHaveAttribute('aria-pressed', 'true')
    await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 1 张')
  }
  finally { gate.release() }
})

test('缩略图失败只标记同一原图，筛出该图再返回时可重新显示', async ({ page }) => {
  await prepareReader(page)
  let unavailable = true
  await page.route('**/reader-sample/*-1.svg', route => unavailable
    ? route.fulfill({ status: 404, body: '' })
    : route.fallback())
  await startReading(page)
  const tabs = page.locator('button.type-tab:enabled')
  const cards = page.locator('.thumb-item')
  const failed = cards.nth(1).getByRole('img', { name: '第 2 张影像加载失败' })
  await expect(failed).toBeVisible()
  unavailable = false
  await tabs.nth(1).click()
  await expect(cards).toHaveCount(3)
  await expect(failed).toBeVisible()
  await tabs.nth(2).click()
  const second = cards.nth(1).locator('.thumb-media img')
  await expect(second).toHaveAttribute('src', /-4\.svg$/)
  await expect(second).toHaveClass(/is-loaded/)
  await tabs.first().click()
  await expect(cards).toHaveCount(6)
  await expect(second).toHaveAttribute('src', /-1\.svg$/)
  await expect(second).toHaveClass(/is-loaded/)
  await expect(selection(page)).toHaveText('已选 0 张')
})
