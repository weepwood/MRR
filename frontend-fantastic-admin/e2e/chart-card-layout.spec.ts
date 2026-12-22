import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => { await isolateLocalVisualSettings(page) })

for (const theme of ['light', 'dark'] as const) {
  test(`${theme} 图表卡跟随全局圆角并完整呈现窄屏说明`, async ({ page }) => {
    await page.addInitScript((colorScheme) => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        app: { colorScheme, radius: 1.25, pageTitleStyle: 'card' },
        layout: { enableMobileAdaptation: true },
      }))
    }, theme)
    await page.goto('/statistics')
    const card = page.locator('.mrr-chart-card')
    await expect(card).toBeVisible()

    for (const width of [1440, 768, 375]) {
      await page.setViewportSize({ width, height: 1000 })
      await expect(card).toHaveCSS('border-radius', '20px')
      await expect(card.getByRole('heading', { name: '扫描趋势', level: 2 })).toBeVisible()
      const infoButton = card.getByRole('button', { name: '查看扫描趋势说明' })
      await expect(infoButton).toBeVisible()
      await expect(infoButton).toHaveAttribute('aria-description', /柱形展示扫描页数，折线展示扫描记录数/)
      await infoButton.click()
      const description = page.locator('.mrr-info-tip-content').filter({ hasText: '柱形展示扫描页数，折线展示扫描记录数' })
      await expect(description).toBeVisible()
      await expect(description).toHaveCSS('white-space', 'normal')
      await expect.poll(() => description.evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
      await page.keyboard.press('Escape')
      await expect(card.getByText(/共 \d+ 个统计日/)).toBeVisible()
      await expect.poll(() => card.evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
      await expect(card.locator('canvas').first()).toBeVisible()
    }

    await page.goto('/audit-images')
    const auditCards = page.locator('.mrr-chart-card')
    await expect(auditCards).toHaveCount(2)
    for (const width of [1440, 375]) {
      await page.setViewportSize({ width, height: 1000 })
      for (const title of ['每日访问次数', '访问类型分布']) {
        await expect(page.getByRole('heading', { name: title, level: 2 })).toBeVisible()
      }
      await expect.poll(() => auditCards.evaluateAll(elements => elements.every(element => element.scrollWidth <= element.clientWidth + 1))).toBe(true)
      await expect(auditCards.first()).toHaveCSS('border-radius', '20px')
    }
  })
}

test('脱敏访问目标在排行和明细使用同一简写，导出使用原目标与已查询条件', async ({ page }) => {
  const auditTarget = 'hmac:v1:1234abcd5678ffff'
  await page.route('**/api/v1/logs/audit/images**', async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/export')) {
      await route.fulfill({ contentType: 'text/csv', body: 'synthetic' })
      return
    }
    const data = url.pathname.endsWith('/analytics')
      ? { totalAccesses: 1, topTargets: [{ label: auditTarget, count: 1 }], trend: [{ date: '2026-07-01', count: 1 }], actionDistribution: [{ label: 'LIST', count: 1 }] }
      : { list: [{ id: 1, auditTarget, auditAction: 'LIST' }], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.setViewportSize({ width: 1440, height: 960 })
  await page.goto('/audit-images')
  const keyword = page.locator('#audit-keyword')
  await keyword.fill('draft')
  await expect(page.locator('.draft-notice')).toBeVisible()
  await expect(page.getByText('脱敏目标 · 1234abcd', { exact: true })).toHaveCount(2)
  await expect(page.getByText(/^(hmac|v1)$/)).toHaveCount(0)
  const request = page.waitForRequest(req => req.url().includes('/audit/images/export'))
  await page.getByRole('button', { name: '导出访问人员' }).click()
  const params = new URL((await request).url()).searchParams
  expect(params.get('keyword')).toBeNull()
  expect(params.get('value')).toBe(auditTarget)
})
