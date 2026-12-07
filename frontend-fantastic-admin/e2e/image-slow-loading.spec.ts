import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

const reply = (data: unknown) => ({ code: 200, message: 'success', data })

const TINY_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==',
  'base64',
)

/** 影像地址由门闸控制放行：模拟慢速网络下图片迟迟未返回。 */
async function gateImageRoute(page: import('@playwright/test').Page, image = 'scan-1.png') {
  let release: (() => void) | undefined
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  let requested = 0
  await page.route(`**/mock/${image}`, async (route) => {
    requested++
    await gate
    await route.fulfill({ status: 200, contentType: 'image/png', body: TINY_PNG })
  })
  return { release: () => release!(), requested: () => requested }
}

async function mockArchivePage(page: import('@playwright/test').Page, count = 1) {
  const images = Array.from({ length: count }, (_, index) => ({
    id: 93001 + index,
    brxh: 'BR-93001',
    bah: '00009301',
    sjh: '',
    filename: `synthetic-${index + 1}.png`,
    btype: 3,
    pages: index + 1,
    uploadFlag: 1,
    img_url: `/mock/scan-${index + 1}.png`,
  }))
  await page.route('**/api/v1/img/search?**', route => route.fulfill({ json: reply(images) }))
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({
    json: reply({ bah: '00009301', name: '合成患者', department: '合成科室' }),
  }))
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: reply([]) }))
}

test('慢速网络：预览图未就绪时显示加载占位与提示，就绪后自动退场', async ({ page }) => {
  const { release, requested } = await gateImageRoute(page)
  try {
    await mockArchivePage(page)
    await page.goto('/archive?bah=00009301')
    const img = page.locator('.inline-image-reader img.preview-image').first()
    const tip = page.locator('.img-loading-tip').first()
    await expect.poll(requested).toBeGreaterThan(0)
    await expect(tip).toBeVisible()
    await expect(tip).toContainText('影像加载中')
    await expect(img).not.toHaveClass(/is-loaded/)
    release()
    await expect(img).toHaveClass(/is-loaded/)
    await expect.poll(() => img.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(1)
    await expect(tip).toBeHidden()
  }
  finally { release() }
})

test('慢速网络：缩略图静态占位保持尺寸，就绪后打标且无布局跳动', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: true } })))
  const { release, requested } = await gateImageRoute(page)
  try {
    await mockArchivePage(page)
    await page.goto('/archive?bah=00009301')
    await expect(page.locator('html')).toHaveAttribute('data-motion', 'on')
    expect(await page.evaluate(() => matchMedia('(prefers-reduced-motion: reduce)').matches)).toBe(false)
    const thumbImg = page.locator('.thumb-item img').first()
    const card = page.locator('.thumb-item').first()
    await expect.poll(requested).toBeGreaterThan(0)
    await expect(thumbImg).toBeVisible()
    await expect(thumbImg).not.toHaveClass(/is-loaded/)
    const geometry = () => card.evaluate((el) => {
      const img = el.querySelector('img')!
      const style = getComputedStyle(img)
      const box = img.getBoundingClientRect()
      const frame = el.getBoundingClientRect()
      return { width: box.width, height: box.height, cardHeight: frame.height, background: style.backgroundColor, gradient: style.backgroundImage, animation: style.animationName, fit: style.objectFit, decoded: img.naturalWidth }
    })
    const before = await geometry()
    expect(before.decoded).toBe(0)
    expect(before.width).toBeGreaterThan(0)
    expect(Math.abs(before.height / before.width - 1.414)).toBeLessThan(0.02)
    expect(before.background).not.toBe('rgba(0, 0, 0, 0)')
    expect(before.gradient).toBe('none')
    expect(before.animation).toBe('none')
    expect(before.fit).toBe('contain')
    release()
    await expect(thumbImg).toHaveClass(/is-loaded/)
    await expect.poll(() => thumbImg.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(1)
    const after = await geometry()
    expect(Math.abs(after.width - before.width)).toBeLessThanOrEqual(1)
    expect(Math.abs(after.height - before.height)).toBeLessThanOrEqual(1)
    expect(Math.abs(after.cardHeight - before.cardHeight)).toBeLessThanOrEqual(1)
    expect(after.animation).toBe('none')
    expect(after.gradient).toBe('none')
    expect(after.fit).toBe('contain')
  }
  finally { release() }
})

test('慢速网络：从已加载影像切到下一张时恢复加载提示', async ({ page }) => {
  await page.route('**/mock/scan-1.png', route => route.fulfill({ status: 200, contentType: 'image/png', body: TINY_PNG }))
  const { release, requested } = await gateImageRoute(page, 'scan-2.png')

  try {
    await mockArchivePage(page, 3)
    await page.goto('/archive?bah=00009301')
    const img = page.locator('.single-stage img.preview-image')
    const tip = page.locator('.single-stage .img-loading-tip')
    await expect(img).toHaveClass(/is-loaded/)
    await expect(tip).toBeHidden()

    await page.locator('.thumb-item').nth(1).click()
    await expect(img).toHaveAttribute('src', /scan-2\.png/)
    await expect.poll(requested).toBeGreaterThan(0)
    await expect(img).not.toHaveClass(/is-loaded/, { timeout: 3000 })
    await expect(tip).toBeVisible()
    const viewport = page.locator('.inline-image-viewport')
    await expect(page.locator('.mrr-inline-toolbar').getByRole('button', { name: '放大影像' })).toBeDisabled()
    await viewport.hover()
    await page.mouse.wheel(0, 1200)
    await expect(img).toHaveAttribute('src', /scan-2\.png/)
    await page.keyboard.down('Shift')
    await page.mouse.wheel(0, -1200)
    await page.keyboard.up('Shift')
    await expect(img).toHaveAttribute('src', /scan-2\.png/)

    release()
    await expect(img).toHaveClass(/is-loaded/)
    await expect(tip).toBeHidden()
  }
  finally {
    release()
  }
})
