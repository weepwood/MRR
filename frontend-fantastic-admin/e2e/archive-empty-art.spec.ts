import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const [palette, theme] of [['mrr', 'light'], ['mrr', 'dark'], ['gr8r', 'light'], ['gr8r', 'dark']] as const) {
  test(`${palette}/${theme} 无影像占位、布局与正常结果恢复`, async ({ page }, info) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { themePalette: palette, colorScheme: theme, enableMotion: false }, layout: { enableMobileAdaptation: true } })), { palette, theme })
    let result = false
    await page.route('**/api/v1/img/search?**', route => route.fulfill({ json: { code: 200, data: result ? [{ id: 94001, bah: '94001', sjh: '', filename: 'synthetic.png', btype: 3, pages: 1, uploadFlag: 1, img_url: '/mock/scan-synthetic.png' }] : [], meta: { requestId: 'synthetic-empty', reasonCode: result ? undefined : 'NO_MATCHING_IMAGES' } } }))
    await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route(/\/mock\/scan-synthetic\.png(?:\?|$)/, route => route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="40" height="60"><rect width="40" height="60" fill="white"/></svg>' }))
    await page.goto('/archive/embed?bah=94001')
    const preview = page.locator('.archive-preview-empty')
    const thumbs = page.locator('.thumb-strip.is-empty')
    await expect(preview.getByText('未查询到影像', { exact: true })).toBeVisible()
    await expect(preview.locator('svg.archive-empty-art')).toBeVisible()
    await expect(thumbs.locator('svg.archive-empty-art--thumb')).toBeVisible()
    await expect(thumbs.locator('.empty-list')).toContainText('暂无缩略图')
    await expect(page.locator('.query-failure')).toHaveAttribute('data-tone', 'info')
    await expect(page.getByRole('button', { name: '排查本次查询' })).toBeVisible()
    await expect(page.getByRole('textbox', { name: '本次请求追踪编号' })).toHaveValue('synthetic-empty')
    await expect(page.locator('.preview-panel img,.thumb-item,.archive-bottom-actions')).toHaveCount(0)
    for (const width of [1920, 1440, 1024, 375]) {
      await page.setViewportSize({ width, height: 900 })
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width + 1)
      const bounds = await preview.evaluate((el) => {
        const box = el.getBoundingClientRect()
        const art = el.querySelector('.app-empty')!.getBoundingClientRect()
        return { dx: Math.abs(box.x + box.width / 2 - art.x - art.width / 2), dy: Math.abs(box.y + box.height / 2 - art.y - art.height / 2), width: box.width, height: box.height }
      })
      expect(bounds.dx).toBeLessThanOrEqual(2)
      expect(bounds.dy).toBeLessThanOrEqual(2)
      expect(bounds.height).toBeGreaterThan(200)
      await page.screenshot({ path: info.outputPath(`empty-${width}.png`), fullPage: true })
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    result = true
    await page.getByRole('button', { name: '重新查询', exact: true }).click()
    await expect(page.locator('.inline-image-viewport img.preview-image')).toBeVisible()
    await expect(page.locator('.archive-empty-art')).toHaveCount(0)
    await expect(page.locator('.thumb-item')).toHaveCount(1)
  })
}

test('请求异常不显示无匹配插画，加载中不提前宣称无影像', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  await page.route('**/api/v1/img/search?**', async (route) => {
    await gate
    await route.fulfill({ status: 500, json: { code: 500, message: '合成查询异常', meta: { reasonCode: 'QUERY_FAILED' } } })
  })
  try {
    await page.goto('/archive/embed?bah=94001', { waitUntil: 'domcontentloaded' })
    await expect(page.locator('.archive-preview-empty')).toHaveAttribute('aria-busy', 'true')
    await expect(page.locator('.archive-empty-art')).toHaveCount(0)
    await expect(page.locator('.thumb-strip .empty-list')).toContainText('正在查询')
    release()
    await expect(page.locator('.archive-preview-empty').getByText('查询未完成', { exact: true })).toBeVisible()
    await expect(page.locator('.archive-empty-art')).toHaveCount(0)
    await expect(page.locator('.query-failure')).toHaveAttribute('data-tone', 'danger')
    await expect(page.locator('.thumb-strip .empty-list')).toContainText('查询未完成')
    await expect(page.locator('.archive-page')).not.toContainText('暂无影像')
  }
  finally { release() }
})

test('旧接口空结果使用中性说明，重试失败时不沿用无匹配提示', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  let calls = 0
  await page.route('**/api/v1/img/search?**', async (route) => {
    calls++
    if (calls === 1) {
      await route.fulfill({ json: { code: 200, data: [] } })
      return
    }
    await route.fulfill({ status: 500, json: { code: 500, message: '合成查询异常', meta: { reasonCode: 'NO_MATCHING_IMAGES' } } })
  })
  await page.goto('/archive/embed?bah=94001')
  const notice = page.locator('.query-failure')
  await expect(notice).toHaveAttribute('data-tone', 'info')
  await expect(page.locator('.archive-preview-empty')).toContainText('未查询到影像')
  await notice.getByRole('button', { name: '重新查询', exact: true }).click()
  await expect(notice).toHaveAttribute('data-tone', 'danger')
  await expect(page.locator('.archive-preview-empty')).toContainText('查询未完成')
  await expect(page.locator('.archive-empty-art')).toHaveCount(0)
  await expect(page.locator('.archive-page')).not.toContainText('未找到匹配的扫描影像')
  expect(calls).toBe(2)
})

for (const status of [200, 503]) {
  test(`外调 ${status} 区分无影像和读取失败，不显示内部排查或导出入口`, async ({ page }) => {
    await page.route('**/api/v1/external/archive/context**', route => route.fulfill({ json: {
      code: 200,
      data: { clientId: 'synthetic', externalUserId: 'test', allowDownload: false, expiresIn: 60, cases: [{ bah: '00009301' }] },
    } }))
    await page.route('**/api/v1/external/archive/images**', route => route.fulfill({
      status,
      json: status === 200 ? { code: 200, data: [] } : { code: status, message: '合成服务暂不可用' },
    }))
    await page.goto('/archive?external=ticket&bah=00009301')
    const preview = page.locator('.archive-preview-empty')
    await expect(preview).toContainText(status === 200 ? '未查询到影像' : '查询未完成')
    await expect(page.locator('.archive-page .el-alert--error')).toHaveCount(status === 200 ? 0 : 1)
    await expect(page.locator('.thumb-strip .empty-list')).toContainText(status === 200 ? '暂无缩略图' : '查询未完成')
    await expect(page.locator('.archive-page .query-failure, .archive-bottom-actions, .thumb-item')).toHaveCount(0)
    await expect(page.getByRole('button', { name: /排查本次查询|下载全部|导出 PDF/ })).toHaveCount(0)
  })
}
