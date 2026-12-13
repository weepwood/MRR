import type { Route } from '@playwright/test'
import { expect, test } from '@playwright/test'

const cases = [
  { route: '/nginx-browser', path: '样例目录/', image: '示例图标.png', text: '存储说明.txt', excerpt: 'MRR 文件浏览演示数据' },
  { route: '/oss-browser', path: '0012/00123456-00789124/', image: '0001.jpg', text: '病案目录说明.txt', excerpt: 'OSS 文件浏览演示数据' },
]

for (const fixture of cases) {
  test(`${fixture.route} 选中文件即在详情内预览图片和文本`, async ({ page }) => {
    await page.goto(fixture.route)
    const address = page.getByRole('textbox', { name: '目录路径' })
    await address.fill(fixture.path)
    await address.press('Enter')

    const files = page.getByRole('table', { name: '文件列表' })
    await files.getByRole('button', { name: fixture.image, exact: true }).click()
    const details = page.getByRole('complementary', { name: '文件详情' })
    const preview = details.getByRole('region', { name: '内容预览' })
    const image = preview.getByRole('img', { name: fixture.image })
    await expect(image).toBeVisible()
    await expect.poll(() => image.evaluate((node: HTMLImageElement) => node.naturalWidth)).toBeGreaterThan(0)
    await preview.getByRole('button', { name: /查看大图/ }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByRole('img', { name: fixture.image })).toBeVisible()
    await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
    expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
    await expect(dialog.locator('.el-dialog__footer')).toHaveCount(0)
    // The nested image viewer is still available above the shared dialog.
    await dialog.getByRole('img', { name: fixture.image }).click()
    const viewer = page.locator('.el-image-viewer__wrapper')
    await expect(viewer).toBeVisible()
    await viewer.locator('.el-image-viewer__close').click()
    await expect(viewer).toBeHidden()
    await expect(dialog.getByRole('img', { name: fixture.image })).toBeVisible()
    await dialog.locator('.el-dialog__headerbtn').click()
    await expect(dialog).toBeHidden()

    await files.getByRole('button', { name: fixture.text, exact: true }).click()
    await expect(preview).toContainText(fixture.excerpt)
    const text = preview.locator('pre')
    await text.click()
    await expect(text).toBeFocused()
    await expect(text).toHaveCSS('outline-style', 'none')
    await page.keyboard.press('Tab')
    await page.keyboard.press('Shift+Tab')
    await expect(text).toBeFocused()
    await expect(text).toHaveCSS('outline-width', '1px')
    await expect(preview.locator('pre > *')).toHaveCount(0)
    await expect(preview.getByRole('img')).toHaveCount(0)
    await expect(page.getByRole('dialog')).toHaveCount(0)
  })
}

test('切换到文本后，迟到的 OSS 图片签名不会覆盖当前预览', async ({ page }) => {
  let pending: Route | undefined
  await page.route('**/api/v1/oss/browser/url?*', async (route) => {
    const key = new URL(route.request().url()).searchParams.get('key')
    if (key?.endsWith('0001.jpg')) {
      pending = route
    }
    else {
      await route.fallback()
    }
  })
  await page.goto('/oss-browser')
  const address = page.getByRole('textbox', { name: '目录路径' })
  await address.fill(cases[1].path)
  await address.press('Enter')
  await page.getByRole('button', { name: cases[1].image, exact: true }).click()
  await expect.poll(() => Boolean(pending)).toBe(true)
  const cancelled = page.waitForEvent('requestfailed', { predicate: request => request.url().includes('0001.jpg') })
  await page.getByRole('button', { name: cases[1].text, exact: true }).click()
  await cancelled
  await pending!.fulfill({ json: { code: 200, data: { ossUrl: '/pwa/icon-512.png' } } }).catch(() => {})
  const preview = page.getByRole('region', { name: '内容预览' })
  await expect(preview).toContainText('<示例>')
  await expect(preview.getByRole('img')).toHaveCount(0)
})

test('Nginx 实际响应超过文本预览预算时显示提示', async ({ page }) => {
  await page.route('**/api/v1/nginx-browser/file?*', route => route.fulfill({
    contentType: 'text/plain; charset=utf-8',
    body: 'a'.repeat(128 * 1024 + 1),
  }))
  await page.goto('/nginx-browser')
  const address = page.getByRole('textbox', { name: '目录路径' })
  await address.fill(cases[0].path)
  await address.press('Enter')
  await page.getByRole('button', { name: cases[0].text, exact: true }).click()
  const preview = page.getByRole('region', { name: '内容预览' })
  await expect(preview).toContainText('文件超出预览上限')
  await expect(preview.locator('pre')).toHaveCount(0)
})

test('图片加载完成前后预览区与详情栏高度不变', async ({ page }) => {
  let release: (() => void) | undefined
  const gate = new Promise<void>(resolve => release = resolve)
  await page.route('**/api/v1/nginx-browser/file?*', async (route) => {
    await gate
    await route.fallback()
  })

  await page.goto('/nginx-browser')
  const address = page.getByRole('textbox', { name: '目录路径' })
  await address.fill(cases[0].path)
  await address.press('Enter')
  await page.getByRole('button', { name: cases[0].image, exact: true }).click()

  const details = page.getByRole('complementary', { name: '文件详情' })
  const preview = details.getByRole('region', { name: '内容预览' })
  await expect(preview).toContainText('正在读取文件')
  const loading = { preview: await preview.boundingBox(), details: await details.boundingBox() }
  expect(loading.preview).not.toBeNull()
  expect(loading.details).not.toBeNull()

  release!()
  const image = preview.getByRole('img', { name: cases[0].image })
  await expect(image).toBeVisible()
  await expect.poll(() => image.evaluate((node: HTMLImageElement) => node.naturalWidth)).toBeGreaterThan(0)
  const loaded = { preview: await preview.boundingBox(), details: await details.boundingBox() }
  expect(loaded.preview).not.toBeNull()
  expect(loaded.details).not.toBeNull()

  // 占位态与图片态必须共用同一个盒子高度，否则整页会被顶起来再落回，
  // 用户看到的就是「加载完成后高度闪烁」。
  expect(Math.abs(loaded.preview!.height - loading.preview!.height)).toBeLessThan(1)
  expect(Math.abs(loaded.details!.height - loading.details!.height)).toBeLessThan(1)
})

test('文本预览与图片预览共用同一高度，切换文件不带动详情栏抖动', async ({ page }) => {
  await page.goto('/nginx-browser')
  const address = page.getByRole('textbox', { name: '目录路径' })
  await address.fill(cases[0].path)
  await address.press('Enter')
  const files = page.getByRole('table', { name: '文件列表' })
  const details = page.getByRole('complementary', { name: '文件详情' })

  await files.getByRole('button', { name: cases[0].image, exact: true }).click()
  const preview = details.getByRole('region', { name: '内容预览' })
  await expect(preview.getByRole('img', { name: cases[0].image })).toBeVisible()
  const imageHeight = (await preview.boundingBox())!.height

  await files.getByRole('button', { name: cases[0].text, exact: true }).click()
  await expect(preview).toContainText(cases[0].excerpt)
  const textHeight = (await preview.boundingBox())!.height

  expect(Math.abs(textHeight - imageHeight)).toBeLessThan(1)
})

for (const fixture of cases) {
  test(`${fixture.route} 本页概览随筛选更新且关闭详情后焦点归位`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(fixture.route)
    const address = page.getByRole('textbox', { name: '目录路径' })
    await address.fill(fixture.path)
    await address.press('Enter')
    const entry = page.getByRole('button', { name: fixture.image, exact: true })
    await expect(entry).toBeVisible()
    const browser = page.locator('.storage-browser')
    if (process.env.MRR_STORAGE_SHOTS) {
      await browser.screenshot({ path: testInfo.outputPath('overview.png') })
    }
    const overview = page.getByRole('region', { name: '本页概览' })
    await expect(overview).toBeVisible()
    await page.getByRole('textbox', { name: '筛选当前页' }).fill(fixture.image)
    await expect(overview).toContainText('匹配 1 项')
    await expect(overview.getByText('图片', { exact: true }).locator('..')).toContainText('1')
    await entry.click()
    const details = page.getByRole('complementary', { name: '文件详情' })
    await expect(details.getByRole('img', { name: fixture.image })).toBeVisible()
    await expect(overview).toHaveCount(0)
    await expect(details.getByRole('button', { name: '复制路径' })).toBeInViewport()
    await expect(details.getByRole('button', { name: fixture.route === '/oss-browser' ? '新窗口打开' : '下载', exact: true })).toBeInViewport({ ratio: 1 })
    if (process.env.MRR_STORAGE_SHOTS) {
      await browser.screenshot({ path: testInfo.outputPath('selected.png') })
    }
    await details.getByRole('button', { name: '关闭详情' }).click()
    await expect(entry).toBeFocused()
    await expect(entry).toHaveAttribute('aria-pressed', 'false')
    await expect(details.getByRole('img')).toHaveCount(0)
    await page.getByRole('radiogroup', { name: '显示方式' }).getByText('图标', { exact: true }).click()
    for (const width of [1100, 760, 390]) {
      await page.setViewportSize({ width, height: 840 })
      await expect.poll(() => browser.evaluate(el => el.scrollWidth <= el.clientWidth + 1 && el.getBoundingClientRect().right <= innerWidth + 1)).toBe(true)
      await expect(entry).toBeVisible()
    }
    if (process.env.MRR_STORAGE_SHOTS) {
      await browser.screenshot({ path: testInfo.outputPath('mobile.png') })
    }
  })
}
