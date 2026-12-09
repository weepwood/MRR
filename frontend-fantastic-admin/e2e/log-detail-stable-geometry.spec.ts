import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const [palette, scheme, width, height] of [
  ['mrr', 'light', 1440, 900],
  ['mrr', 'dark', 390, 844],
  ['gr8r', 'light', 1366, 768],
  ['gr8r', 'dark', 375, 700],
] as const) {
  test(`${palette}/${scheme} ${width}x${height} 日志详情加载、失败、重试及成功保持弹窗几何`, async ({ page }, info) => {
    await isolateLocalVisualSettings(page)
    await page.setViewportSize({ width, height })
    await page.addInitScript(({ palette, scheme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { themePalette: palette, colorScheme: scheme, enableMotion: true },
      layout: { enableMobileAdaptation: true },
    })), { palette, scheme })
    const data = { id: 101, requestId: 'synthetic-geometry-101', username: 'synthetic', method: 'GET', responseStatus: 200, requestUri: `/synthetic/${'x'.repeat(240)}`, requestBody: 'synthetic\n'.repeat(80), userAgent: 'synthetic agent' }
    await page.route('**/api/v1/logs/search?*', route => route.fulfill({ json: { code: 200, data: { list: [data], total: 1, page: 1, size: 20 } } }))
    let releaseFailure!: () => void
    let releaseSuccess!: () => void
    const failureGate = new Promise<void>((resolve) => { releaseFailure = resolve })
    const successGate = new Promise<void>((resolve) => { releaseSuccess = resolve })
    let requests = 0
    await page.route('**/api/v1/logs/101', async (route) => {
      if (++requests === 1) {
        await failureGate
        await route.fulfill({ status: 503, json: { code: 503, message: 'synthetic failure' } })
      }
      else {
        await successGate
        await route.fulfill({ json: { code: 200, data } })
      }
    })
    await page.goto('/logs')
    if (width <= 760) {
      await page.locator('.mrr-data-table-panel__content').getByRole('button', { name: '更多操作', exact: true }).first().click()
      await page.getByRole('menuitem', { name: '查看详情', exact: true }).click()
    }
    else {
      await page.getByRole('button', { name: '查看详情', exact: true }).first().click()
    }
    const dialog = page.getByRole('dialog', { name: '接口访问审计详情' })
    const shell = dialog.locator('.el-dialog')
    const measure = async () => {
      const rect = await shell.boundingBox()
      expect(rect).not.toBeNull()
      return rect!
    }
    await expect(dialog.getByRole('status', { name: '内容加载中' })).toBeVisible()
    await expect(page.locator('.el-overlay:visible.dialog-fade-enter-active')).toHaveCount(0)
    const loading = await measure()
    releaseFailure()
    await expect(dialog.getByText('无法读取访问日志详情，请重试')).toBeVisible()
    const failed = await measure()
    await expect(dialog.locator('.el-descriptions')).toHaveCount(0)
    await dialog.getByRole('button', { name: '重试', exact: true }).click()
    await expect(dialog.getByRole('status', { name: '内容加载中' })).toBeVisible()
    const retrying = await measure()
    releaseSuccess()
    await expect(dialog.getByText('synthetic-geometry-101', { exact: true })).toBeVisible()
    const loaded = await measure()
    const metrics = { loading, failed, retrying, loaded }
    await info.attach('dialog-geometry', { body: JSON.stringify(metrics), contentType: 'application/json' })
    for (const rect of [failed, retrying, loaded]) {
      for (const key of ['x', 'y', 'width', 'height'] as const) {
        expect(Math.abs(rect[key] - loading[key]), `${key}: ${JSON.stringify(metrics)}`).toBeLessThanOrEqual(1)
      }
    }
    expect(loaded.y).toBeGreaterThanOrEqual(0)
    expect(loaded.y + loaded.height).toBeLessThanOrEqual(height + 1)
    const body = dialog.locator('.el-dialog__body')
    await expect.poll(() => body.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
    await body.evaluate((el) => { el.scrollTop = el.scrollHeight })
    await expect(dialog.getByText('User-Agent', { exact: true })).toBeInViewport()
    await expect(dialog.locator('.el-dialog__headerbtn')).toBeInViewport()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
    expect(requests).toBe(2)
  })
}
