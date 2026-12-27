import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1920, height: 1080 })
})

async function expectPair(left: Locator, right: Locator, sideBySide: boolean) {
  await expect(left).toBeVisible()
  await expect(right).toBeVisible()
  await expect.poll(async () => {
    const a = await left.boundingBox()
    const b = await right.boundingBox()
    if (!a || !b) { return false }
    return sideBySide
      ? Math.abs(a.y - b.y) <= 1 && a.x + a.width < b.x && b.width >= 300
      : a.y + a.height < b.y
  }).toBe(true)
}

test('角色摘要在宽屏同行对照，展开管理员详情保留完整行', async ({ page }) => {
  await page.goto('/permissions')
  const admin = page.locator('.role-card.admin')
  const rest = page.locator('.role-card:not(.admin)')
  await expect(rest).toHaveCount(2)
  await expectPair(admin, rest.first(), true)
  await expectPair(rest.first(), rest.last(), true)
  const toggle = admin.locator('.role-expand-toggle')
  await toggle.press('Enter')
  await expect(admin.locator('.permission-groups')).toBeVisible()
  await expectPair(admin, rest.first(), false)
  await expectPair(rest.first(), rest.last(), true)
  await toggle.press('Enter')
  await expect(toggle).toBeFocused()
  await page.setViewportSize({ width: 390, height: 844 })
  await expectPair(admin, rest.first(), false)
  await expectPair(rest.first(), rest.last(), false)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
})

test('导入模板和文件选择区左右对照，主操作与注意事项在首屏', async ({ page }) => {
  await page.goto('/data-exchange')
  const panel = page.locator('.dataset-card:visible')
  const fields = panel.locator('.mrr-field-grid')
  const upload = panel.locator('.el-upload-dragger')
  await expectPair(fields, upload, true)
  await expect(panel.getByText('先校验，后写入。')).toBeInViewport()
  await expect(panel.locator('.action-row')).toBeInViewport({ ratio: 1 })
  await expect(panel.getByRole('button', { name: '确认导入' })).toBeDisabled()
  await page.setViewportSize({ width: 1024, height: 768 })
  await expectPair(fields, upload, false)
  await page.setViewportSize({ width: 390, height: 844 })
  await expectPair(fields, upload, false)
  expect(await panel.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
})

test('监控按质量与样本、可用性与容量横向对照，表格完整，收窄恢复单列', async ({ page }) => {
  await page.goto('/monitoring')
  const cards = page.locator('.mrr-section-card')
  const quality = cards.filter({ has: page.locator('.quality-summary') })
  const samples = page.locator('#monitor-issues')
  const status = page.getByRole('region', { name: '服务可用性状态' })
  const storage = cards.filter({ hasText: '数据库占用最大的表' })
  await expectPair(quality, samples, true)
  await status.scrollIntoViewIfNeeded()
  await expect(status.locator('.mrr-stat-strip')).toBeVisible()
  await expectPair(status, storage, true)
  for (const panel of [quality, samples, storage]) {
    const table = panel.locator('.el-table__body-wrapper .el-scrollbar__wrap')
    await expect.poll(() => table.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  }
  await page.setViewportSize({ width: 1280, height: 900 })
  await expectPair(quality, samples, false)
  await expectPair(status, storage, false)
  await page.setViewportSize({ width: 2560, height: 1440 })
  await expectPair(quality, samples, true)
  await expectPair(status, storage, true)
})

test('运维概览在宽屏并列故障入口与运行状态，键盘跳转后网关两侧可见', async ({ page }) => {
  await page.goto('/operations-center')
  const overview = page.locator('.overview-dashboard')
  const card = (name: string) => overview.locator('.mrr-section-card').filter({ has: page.getByText(name, { exact: true }) })
  const runtime = card('后端运行')
  const links = card('故障排查入口')
  const gateway = page.getByRole('region', { name: '网关诊断区' })
  const configuration = card('Nginx 配置检查')
  const status = card('Nginx 运行观察与脱敏日志')
  const nas = card('NAS 节点运行状态')
  const network = card('网络影像来源')
  await expectPair(overview.locator('#operations-issues'), runtime, true)
  await expectPair(runtime, links, true)
  await expect(card('导出任务状态')).toBeInViewport({ ratio: 1 })
  await expect(overview.locator('.history-charts canvas').first()).toBeVisible()
  await links.getByRole('button', { name: /网关诊断/ }).press('Enter')
  await expect(gateway).toBeFocused()
  await expectPair(configuration, status, true)
  await expect(configuration).toBeInViewport({ ratio: 1 })
  await expect(status).toBeInViewport({ ratio: 1 })
  await expectPair(nas, network, true)
  await expectPair(card('存储异常事件'), card('影像下发与访问日志分区'), true)
  await page.setViewportSize({ width: 1440, height: 900 })
  await expectPair(runtime, links, false)
  await expectPair(configuration, status, false)
  await expectPair(nas, network, false)
  await expect(gateway).toBeFocused()
  await page.setViewportSize({ width: 2560, height: 1440 })
  await expectPair(runtime, links, true)
  await expectPair(configuration, status, true)
  await expect(gateway).toBeFocused()
  expect(await overview.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
})
