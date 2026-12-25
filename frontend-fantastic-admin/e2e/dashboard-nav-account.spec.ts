import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

for (const [palette, theme] of [['mrr', 'light'], ['mrr', 'dark'], ['gr8r', 'light'], ['gr8r', 'dark']] as const) {
  test(`${palette}/${theme} 账户入口、等高导航卡片与原有菜单`, async ({ page }, info) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { themePalette: palette, colorScheme: theme, enableMotion: false },
      menu: { mode: 'single', enableSubMenuCollapseButton: true },
      layout: { enableMobileAdaptation: true },
    })), { palette, theme })
    const requested: string[] = []
    page.on('request', req => requested.push(new URL(req.url()).pathname))
    await page.goto('/')
    const card = (id: string) => page.locator(`[data-widget-id="${id}"]`)
    await expect(card('archive').locator('.home-lookup')).toBeVisible()
    const archive = card('archive')
    await page.mouse.move(0, 0)
    const initialBorder = await archive.evaluate(el => getComputedStyle(el).borderColor)
    await archive.hover()
    await expect(archive).toHaveCSS('border-color', initialBorder)
    await expect(archive).toHaveCSS('box-shadow', 'none')
    await expect.poll(() => archive.evaluate((el) => {
      const s = getComputedStyle(el)
      const probe = document.createElement('div')
      probe.style.borderRadius = 'var(--mrr-radius-card)'
      el.appendChild(probe)
      const expected = getComputedStyle(probe).borderRadius
      probe.remove()
      return s.borderRadius === expected
    })).toBe(true)
    await card('statistics').hover()
    await expect(card('statistics').locator('.dashboard-widget__arrow')).toHaveCSS('transform', 'none')

    const account = page.locator('.account-area .account-trigger')
    await expect(account).toHaveAttribute('data-variant', 'sidebar')
    await expect(account).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
    const geometry = await account.evaluate((el) => {
      const avatar = el.querySelector('.mrr-account-avatar')!.getBoundingClientRect()
      const rect = el.getBoundingClientRect()
      const parent = el.closest('.account-area')!.getBoundingClientRect()
      return { height: rect.height, avatar: avatar.width, left: rect.left - parent.left, right: parent.right - rect.right }
    })
    expect(geometry.height).toBe(40)
    expect(geometry.avatar).toBe(28)
    expect(geometry.left).toBeLessThanOrEqual(12)
    expect(geometry.right).toBeLessThanOrEqual(12)
    for (const width of [1920, 1440, 1024, 768, 760, 375]) {
      await page.setViewportSize({ width, height: 900 })
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width + 1)
      for (const id of ['statistics', 'monitoring']) {
        await expect(card(id)).toHaveAttribute('role', 'link')
        await expect(card(id).locator('.dashboard-widget__content')).toHaveCount(0)
      }
      if (width > 760) {
        // 窗口改变后等 ResizeObserver 同步行高，在同一帧检查网格、卡片与页头。
        await expect.poll(() => page.evaluate(() => {
          const header = document.querySelector('.dashboard-header')!.getBoundingClientRect().height
          const grid = document.querySelector('.dashboard-grid')!
          const rows = getComputedStyle(grid).gridTemplateRows.split(' ').map(Number.parseFloat)
          const cards = Array.from(document.querySelectorAll('.dashboard-widget:not(.is-action)'), el => el.getBoundingClientRect().height)
          if (!cards.length || !rows.length || header <= 0) { return Number.POSITIVE_INFINITY }
          return Math.max(
            Math.max(...rows) - Math.min(...rows),
            Math.max(...cards) - Math.min(...cards),
            ...cards.map(height => Math.abs(height - header)),
          )
        })).toBeLessThanOrEqual(1)
      }
      await page.screenshot({ path: info.outputPath(`home-${width}.png`), fullPage: true })
    }
    expect(requested.some(p => /\/api\/v1\/(?:statistics\/summary|system\/health)$/.test(p))).toBe(false)
    await page.setViewportSize({ width: 1440, height: 900 })
    // Resize is committed in requestAnimationFrame. A hidden mobile drawer cannot receive focus.
    await expect(page.locator('body')).toHaveAttribute('data-mode', 'pc')
    await expect(account).toHaveAttribute('data-variant', 'sidebar')
    await expect(account).toBeVisible()
    await account.focus()
    await expect(account).toBeFocused()
    await account.press('Enter')
    const menu = page.locator('.mrr-account-menu:visible')
    await expect(menu.getByRole('menuitem', { name: '个人设置' })).toBeVisible()
    await page.screenshot({ path: info.outputPath('account-menu.png') })
    await page.keyboard.press('Escape')
    await expect(menu).toBeHidden()
    await expect(account).toBeFocused()
    await card('statistics').focus()
    await card('statistics').press('Enter')
    await expect(page).toHaveURL(/\/statistics$/)
    await page.goto('/')
    await card('monitoring').click()
    await expect(page).toHaveURL(/\/monitoring$/)
  })
}

test('旧指标配置不再撑高两张导航卡，其他偏好保留', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/')
  await page.locator('.dashboard-header').hover()
  await page.getByRole('button', { name: '管理模块' }).click()
  const manager = page.getByRole('dialog', { name: '管理小组件' })
  await manager.locator('.widget-manager-item').filter({ hasText: '病案扫描统计' }).getByRole('button', { name: '编辑' }).click()
  await page.getByRole('dialog', { name: '编辑小组件' }).getByRole('button', { name: '保存', exact: true }).click()
  await manager.getByRole('button', { name: '完成', exact: true }).click()
  await page.evaluate(() => {
    const key = Object.keys(localStorage).find(k => k.startsWith('MRR-ADMIN:dashboard-widgets:') && !k.endsWith(':appearance'))!
    const items = JSON.parse(localStorage.getItem(key)!)
    for (const item of items) {
      if (item.id === 'statistics') { Object.assign(item, { title: '自定义扫描统计', metricKeys: ['records'], color: 'pink' }) }
      if (item.id === 'monitoring') { Object.assign(item, { metricKeys: ['database'] }) }
    }
    localStorage.setItem(key, JSON.stringify(items))
  })
  await page.reload()
  const stats = page.locator('[data-widget-id="statistics"]')
  await expect(stats).toContainText('自定义扫描统计')
  await expect(stats).toHaveAttribute('role', 'link')
  await expect(stats.locator('.dashboard-widget__content')).toHaveCount(0)
  await expect(page.locator('[data-widget-id="monitoring"] .dashboard-widget__content')).toHaveCount(0)
})

test('长用户名使页头说明换行时，卡片行高跟随页头实测高度', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: false }, layout: { enableMobileAdaptation: true } })))
  await page.route('**/api/v1/auth/me', async (route) => {
    const response = await route.fetch()
    const body = await response.json()
    body.data = { ...body.data, displayName: '信息科病案统计与档案管理工作组值班管理员'.repeat(3) }
    await route.fulfill({ response, json: body })
  })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/')
  await expect(page.locator('.dashboard-header')).toContainText('值班管理员')
  const measure = () => page.evaluate(() => ({
    header: document.querySelector('.dashboard-header')!.getBoundingClientRect().height,
    cards: [...document.querySelectorAll('.dashboard-widget:not(.is-action)')].map(el => el.getBoundingClientRect().height),
  }))
  // 页头说明换成两行后高于默认单行卡片态（90.4px）；网格行高跟随实测页头，而不是停在令牌默认值。
  await expect.poll(async () => (await measure()).header).toBeGreaterThan(100)
  await expect.poll(async () => {
    const { header, cards } = await measure()
    return cards.length > 0 && cards.every(card => Math.abs(card - header) <= 1)
  }).toBe(true)
})

test('plain 页头样式不套用卡片行高节奏', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { themePalette: 'mrr', colorScheme: 'light', enableMotion: false, pageTitleStyle: 'plain' },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/')
  await expect(page.locator('html')).toHaveAttribute('data-page-title-style', 'plain')
  await expect(page.locator('[data-widget-id="archive"] .home-lookup')).toBeVisible()
  const metrics = await page.evaluate(() => ({
    header: document.querySelector('.dashboard-header')!.getBoundingClientRect().height,
    rows: getComputedStyle(document.querySelector('.dashboard-grid')!).gridTemplateRows.split(' ').map(Number.parseFloat),
  }))
  // plain 页头不是卡片（实测约 68px）；卡片回到内容高度与 84px 下限，不再与页头强行等高。
  expect(metrics.header).toBeLessThan(80)
  expect(metrics.rows.length).toBeGreaterThan(0)
  expect(metrics.rows.every(row => row >= 83.5 && Math.abs(row - metrics.header) > 8)).toBe(true)
})
