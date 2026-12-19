import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const [palette, theme] of [['mrr', 'light'], ['mrr', 'dark'], ['gr8r', 'light'], ['gr8r', 'dark']] as const) {
  test(`${palette}/${theme} 工作台标准导航卡片与布局`, async ({ page }, info) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { themePalette: palette, colorScheme: theme, enableMotion: false },
      menu: { mode: 'single' },
      layout: { enableMobileAdaptation: true },
    })), { palette, theme })
    const requests = { stats: 0, health: 0, scan: 0 }
    page.on('request', (req) => {
      const path = new URL(req.url()).pathname
      if (path.endsWith('/api/v1/statistics/summary')) { requests.stats++ }
      if (path.endsWith('/api/v1/system/health')) { requests.health++ }
      if (path.includes('/api/v1/scan/')) { requests.scan++ }
    })
    await page.goto('/')
    const archive = page.locator('[data-widget-id="archive"]')
    const stats = page.locator('[data-widget-id="statistics"]')
    const health = page.locator('[data-widget-id="monitoring"]')
    await expect(archive.getByRole('textbox', { name: '病案号', exact: true })).toBeVisible()
    // 查询卡卡头只保留标题与操作图标，不再渲染说明小字。
    await expect(archive.locator('.dashboard-widget__description')).toHaveCount(0)
    await expect(health).toHaveAttribute('role', 'link')
    await expect(stats).toHaveAttribute('role', 'link')
    await expect(page.locator('.dashboard-data')).toHaveCount(0)
    expect(requests.health).toBe(0)
    expect(requests.stats).toBe(0)
    expect(requests.scan).toBe(0)
    for (const width of [1920, 1440, 1024, 760, 375]) {
      await page.setViewportSize({ width, height: 900 })
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width + 1)
      await page.screenshot({ path: info.outputPath(`dashboard-${width}.png`), fullPage: true })
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    await expect(archive.locator('.dashboard-widget__icon')).toHaveCSS('width', '32px')
    await expect(archive.locator('.dashboard-widget__title-row strong')).toHaveCSS('font-size', '14px')
    await page.locator('.dashboard-header').hover()
    await page.getByRole('button', { name: '管理模块' }).click()
    const manager = page.getByRole('dialog', { name: '管理小组件' })
    // 查询卡不渲染说明，编辑弹窗与预览也不再给出无法生效的说明字段。
    await manager.locator('.widget-manager-item').filter({ hasText: '影像档案袋' }).getByRole('button', { name: '编辑' }).click()
    const archiveEditor = page.getByRole('dialog', { name: '编辑小组件' })
    await expect(archiveEditor.getByText('组件说明', { exact: true })).toHaveCount(0)
    await expect(archiveEditor.getByText('模块说明', { exact: true })).toHaveCount(0)
    await expect(archiveEditor.locator('.widget-editor-preview p')).toHaveCount(0)
    await archiveEditor.getByRole('button', { name: '取消', exact: true }).click()
    await expect(manager).toBeVisible()
    const row = manager.locator('.widget-manager-item').filter({ hasText: '病案扫描统计' })
    await row.getByRole('button', { name: '编辑' }).click()
    const editor = page.getByRole('dialog', { name: '编辑小组件' })
    await editor.getByText('大', { exact: true }).click()
    await editor.getByText('模块说明', { exact: true }).click()
    await editor.getByRole('button', { name: '保存', exact: true }).click()
    await expect(stats).toHaveClass(/dashboard-widget--large/)
    await expect(stats.locator('.dashboard-widget__content')).toHaveCount(0)
    await expect(stats.locator('.dashboard-widget__description')).toHaveCount(0)
    await manager.getByRole('button', { name: '完成', exact: true }).click()
    await page.screenshot({ path: info.outputPath('large-navigation.png'), fullPage: true })
    expect(requests.stats).toBe(0)
    expect(requests.health).toBe(0)
  })
}

test('受限会话不加载不可访问的统计和系统数据', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: { id: 20, username: 'synthetic-reader', roleCode: 'OPERATOR', status: 'active', permissions: ['record:read'], mustChangePassword: false } } }))
  const requests: string[] = []
  page.on('request', req => requests.push(new URL(req.url()).pathname.replace(/^\/proxy/, '')))
  await page.goto('/')
  await expect(page.locator('[data-widget-id="archive"] .home-lookup')).toBeVisible()
  await expect(page.locator('[data-widget-id="monitoring"], [data-widget-id="statistics"]')).toHaveCount(0)
  expect(requests).not.toContain('/api/v1/statistics/summary')
  expect(requests).not.toContain('/api/v1/system/health')
})

test('可选统计明细摘要、编辑持久化与过期失败状态', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: false }, layout: { enableMobileAdaptation: true } })))
  let reads = 0
  let fail = false
  await page.route('**/api/v1/statistics/summary', async (route) => {
    reads++
    await route.fulfill({ json: fail ? { code: 500, message: '测试失败' } : { code: 200, data: { total: { totalRecords: 0, totalPages: 12 }, uniqueBAHCount: 3, byType: [{ type: '合成分类', recordCount: 0 }] } } })
  })
  await page.clock.install()
  await page.goto('/')
  const stats = page.locator('[data-widget-id="statistics"]')
  const detail = page.locator('[data-widget-id="statistics-detail"]')
  await page.locator('.dashboard-header').hover()
  await page.getByRole('button', { name: '管理模块' }).click()
  const manager = page.getByRole('dialog', { name: '管理小组件' })
  await manager.locator('.widget-manager-item').filter({ hasText: '统计明细' }).getByRole('button', { name: '编辑' }).click()
  const editor = page.getByRole('dialog', { name: '编辑小组件' })
  await editor.getByText('登记页数合计', { exact: true }).click()
  await editor.getByRole('button', { name: '保存', exact: true }).click()
  await manager.getByRole('button', { name: '完成', exact: true }).click()
  await detail.getByRole('button', { name: '读取', exact: true }).click()
  await expect(detail.getByText('12', { exact: true })).toBeVisible()
  await expect(stats.locator('.dashboard-widget__content')).toHaveCount(0)
  expect(reads).toBe(1)
  await expect(detail.getByRole('button', { name: '刷新', exact: true })).toBeDisabled()
  await page.clock.fastForward(11 * 60_000)
  await expect(detail.getByText('已过期 · 上次快照')).toBeVisible()
  fail = true
  await detail.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(detail.getByText('刷新失败 · 上次快照')).toBeVisible()
  await expect(detail.getByText('12', { exact: true })).toBeVisible()
  await page.reload()
  await expect(detail.locator('.dashboard-data')).toBeVisible()
  await expect(detail.getByText('按需读取统计摘要')).toBeVisible()
  await expect(detail.getByText('12', { exact: true })).toHaveCount(0)
})

test('查询历史可连续反向与键盘退出，查询卡支持原有键盘排序', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: true }, layout: { enableMobileAdaptation: true } })))
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: { code: 200, data: [{ id: 1, bah: '00094001', sjh: '', success: true, imageCount: 2, queryCount: 1, favorite: false, searchedAt: new Date().toISOString() }] } }))
  await page.goto('/')
  const archive = page.locator('[data-widget-id="archive"]')
  const trigger = archive.getByRole('button', { name: '最近查询' })
  const panel = page.getByRole('dialog', { name: '最近查询' })
  const geometry = () => page.locator('.dashboard-grid > article').evaluateAll(els => els.map((el) => { const card = el as HTMLElement; return [card.offsetLeft, card.offsetTop, card.offsetWidth, card.offsetHeight] }))
  await expect(page.locator('[data-widget-id="monitoring"]')).toHaveAttribute('role', 'link')
  // The former health request implicitly waited for initial page-entry motion.
  // Measure only after the grid and its ancestors finish that motion.
  await expect.poll(() => page.locator('.dashboard-grid').evaluate((el) => {
    for (let node: Element | null = el; node; node = node.parentElement) {
      if (node.getAnimations().some(animation => animation.pending || animation.playState === 'running')) { return false }
    }
    return true
  })).toBe(true)
  const before = await geometry()
  await trigger.click()
  await expect(panel.locator('.recent-lookups__item')).toHaveCount(1)
  expect(await geometry()).toEqual(before)
  await expect(panel.locator('.recent-lookups__item').first()).toBeVisible()
  await trigger.evaluate(async (node) => {
    for (let i = 0; i < 10; i++) {
      ;(node as HTMLElement).click()
      await new Promise(resolve => setTimeout(resolve, 37))
    }
  })
  await expect(trigger).toHaveAttribute('aria-expanded', 'true')
  await panel.locator('.recent-lookups__item').first().focus()
  await page.keyboard.press('Escape')
  await expect(trigger).toBeFocused()
  await expect(trigger).toHaveAttribute('aria-expanded', 'false')
  await expect(panel).toBeHidden()
  expect(await geometry()).toEqual(before)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await trigger.click()
  await expect(panel).toBeVisible()
  expect(await geometry()).toEqual(before)
  await trigger.click()
  await expect(panel).toBeHidden()
  await trigger.click()
  await expect(panel).toBeVisible()
  await page.locator('.dashboard-header h1').click()
  await expect(panel).toBeHidden()
  expect(await geometry()).toEqual(before)
  await page.locator('.dashboard-header').hover()
  await page.getByRole('button', { name: '调整布局' }).click()
  await expect(archive.getByRole('textbox', { name: '病案号', exact: true })).toBeDisabled()
  await archive.focus()
  await expect(archive).toBeFocused()
  // The original pin-group boundary remains intact.
  await archive.press('Alt+ArrowRight')
  await expect(page.locator('.dashboard-grid > article').first()).toHaveAttribute('data-widget-id', 'archive')
  await page.getByRole('button', { name: '完成调整' }).click()
  await expect(archive.getByRole('textbox', { name: '病案号', exact: true })).toBeEnabled()
})

test('窄屏最近查询浮层不改变卡片布局', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: false }, layout: { enableMobileAdaptation: true } })))
  await page.setViewportSize({ width: 375, height: 900 })
  await page.goto('/')
  await expect(page.locator('[data-widget-id="monitoring"]')).toHaveAttribute('role', 'link')
  const archive = page.locator('[data-widget-id="archive"]')
  const trigger = archive.getByRole('button', { name: '最近查询' })
  const geometry = () => page.locator('.dashboard-grid > article').evaluateAll(els => els.map((el) => { const card = el as HTMLElement; return [card.offsetLeft, card.offsetTop, card.offsetWidth, card.offsetHeight] }))
  const before = await geometry()
  await trigger.click()
  const panel = page.getByRole('dialog', { name: '最近查询' })
  await expect(panel).toBeVisible()
  await expect.poll(() => panel.evaluate((el) => {
    const bounds = el.getBoundingClientRect()
    const available = document.body.getBoundingClientRect()
    return bounds.left >= available.left && bounds.right <= available.right
  })).toBe(true)
  const bounds = (await panel.boundingBox())!
  expect(bounds.x).toBeGreaterThanOrEqual(0)
  expect(bounds.x + bounds.width).toBeLessThanOrEqual(375)
  expect(await geometry()).toEqual(before)
  await page.screenshot({ path: info.outputPath('mobile-history.png') })
  await page.keyboard.press('Escape')
  await expect(panel).toBeHidden()
  await expect(trigger).toBeFocused()
  expect(await geometry()).toEqual(before)
})

test('默认模块在桌面与中等宽度铺满网格，不留半行空列', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false, colorScheme: 'light' },
    layout: { enableMobileAdaptation: true },
  })))
  const measure = () => page.locator('.dashboard-grid > article').evaluateAll((els) => {
    if (!els.length) { return [] }
    const grid = els[0].parentElement!.getBoundingClientRect()
    return els.map((el) => {
      const rect = el.getBoundingClientRect()
      return {
        id: (el as HTMLElement).dataset.widgetId,
        left: Math.round(rect.left - grid.left),
        right: Math.round(grid.right - rect.right),
        top: Math.round(rect.top - grid.top),
        width: Math.round(rect.width),
        height: Math.round(rect.height),
      }
    })
  })
  const byId = (cards: Awaited<ReturnType<typeof measure>>, id: string) => cards.find(card => card.id === id)!

  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/')
  await expect.poll(async () => (await measure()).length).toBe(6)
  const desktop = await measure()
  // 4 列：档案袋 2×2，扫描页与审计各占 1 列，统计/明细/监控各占 2 列，三行恰好铺满。
  expect(byId(desktop, 'archive')).toMatchObject({ left: 0, top: 0 })
  expect(byId(desktop, 'records').left).toBeGreaterThan(0)
  expect(byId(desktop, 'statistics').right).toBe(0)
  const detail = byId(desktop, 'statistics-detail')
  const monitoring = byId(desktop, 'monitoring')
  expect(detail.left).toBe(0)
  expect(monitoring.right).toBe(0)
  expect(detail.top).toBe(monitoring.top)
  expect(Math.abs(detail.width - monitoring.width)).toBeLessThanOrEqual(1)
  expect(desktop.every(card => card.right >= 0 && card.left >= 0)).toBe(true)
  // 卡片高度贴合内容并与页头卡片等高：查询卡跨两行约 197px、入口卡约 90px，不再随视口高度拉伸到 360px 以上。
  expect(byId(desktop, 'archive').height).toBeLessThanOrEqual(200)
  expect(byId(desktop, 'statistics').height).toBeLessThanOrEqual(100)
  expect(byId(desktop, 'records').height).toBeLessThanOrEqual(100)

  await page.setViewportSize({ width: 1024, height: 900 })
  await expect.poll(async () => (await measure()).find(card => card.id === 'records')?.left).toBe(0)
  const medium = await measure()
  // 2 列：宽卡整行铺满，扫描页与审计并排各占一半，不再出现 3 列时的窄卡片与末行空位。
  for (const id of ['archive', 'statistics', 'statistics-detail', 'monitoring']) {
    expect(byId(medium, id), id).toMatchObject({ left: 0, right: 0 })
  }
  const records = byId(medium, 'records')
  const audit = byId(medium, 'audit-images')
  expect(records.top).toBe(audit.top)
  expect(audit.right).toBe(0)
  expect(Math.abs(records.width - audit.width)).toBeLessThanOrEqual(1)
})
