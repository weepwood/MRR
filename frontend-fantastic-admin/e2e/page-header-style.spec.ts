import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { expectSegmentLabels } from './helpers/settled-geometry'
import { visitVisualRoute } from './helpers/visual-route'

test.beforeEach(async ({ page }) => { await isolateLocalVisualSettings(page) })

test.describe('页面标题统一风格', () => {
  test('风格一字号对齐装箱管理并覆盖设置、帮助和用户页面', async ({ page }) => {
    test.setTimeout(120_000)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.addInitScript(() => {
      const storageKey = 'MRR-ADMIN:app-settings'
      if (!localStorage.getItem(storageKey)) {
        localStorage.setItem(storageKey, JSON.stringify({
          app: {
            enablePermission: false,
            pageTitleStyle: 'plain',
            radius: 0.75,
          },
        }))
      }
    })

    await page.goto('/archive-boxes', { waitUntil: 'domcontentloaded' })
    const archiveTitle = page.getByRole('heading', { name: '档案装箱管理' })
    await expect(archiveTitle).toBeVisible({ timeout: 20_000 })
    const archiveTitleSize = await archiveTitle.evaluate(node => window.getComputedStyle(node).fontSize)
    expect(archiveTitleSize).toBe('22px')

    await page.goto('/records', { waitUntil: 'domcontentloaded' })
    const recordsTitle = page.getByRole('heading', { name: '扫描页数据' })
    await expect(recordsTitle).toBeVisible({ timeout: 20_000 })
    expect(await recordsTitle.evaluate(node => window.getComputedStyle(node).fontSize)).toBe(archiveTitleSize)

    await page.goto('/settings', { waitUntil: 'domcontentloaded' })
    const settingsHeader = page.locator('.settings-page > .mrr-page-header')
    const settingsTitle = page.getByRole('heading', { name: '系统设置' })
    await expect(settingsHeader).toBeVisible({ timeout: 20_000 })
    await expect(settingsTitle).toBeVisible()
    expect(await settingsTitle.evaluate(node => window.getComputedStyle(node).fontSize)).toBe(archiveTitleSize)
    // 页头图标原本一直由全局规则隐藏，属于死标记，已从模板移除。
    expect(await settingsHeader.locator('.header-icon').count()).toBe(0)
    // 装饰性英文眉标题已从业务页移除，保留中文主标题。
    await expect(settingsHeader.locator('.mrr-page-header__eyebrow')).toHaveCount(0)
    expect(await settingsHeader.evaluate(node => window.getComputedStyle(node).backgroundImage)).toBe('none')

    await page.goto('/help', { waitUntil: 'domcontentloaded' })
    const helpHeader = page.locator('.help-center > .mrr-page-header')
    const helpTitle = page.getByRole('heading', { name: '帮助与文档' })
    await expect(helpHeader).toBeVisible({ timeout: 20_000 })
    await expect(page.getByText('MRR DOCUMENTATION', { exact: true })).toHaveCount(0)
    expect(await helpTitle.evaluate(node => window.getComputedStyle(node).fontSize)).toBe(archiveTitleSize)
    expect(await helpHeader.evaluate(node => window.getComputedStyle(node).backgroundImage)).toBe('none')

    await page.goto('/users', { waitUntil: 'domcontentloaded' })
    const usersTitle = page.getByRole('heading', { name: '用户管理' })
    await expect(usersTitle).toBeVisible({ timeout: 20_000 })
    await expect(page.getByText('User Management', { exact: true })).toHaveCount(0)
    await expect(page.locator('.mrr-page-header__icon')).toHaveCount(0)
    expect(await usersTitle.evaluate(node => window.getComputedStyle(node).fontSize)).toBe(archiveTitleSize)

    // 回归保护：这两个页面的标题被包裹在 `.title-line` 等额外层级中，
    // 旧实现依赖 `:has(> :first-child > h1/h2)` 反向识别页头，因此无法命中，
    // 标题字号长期偏离统一规范（实测 25px / 26px，字重 400）。
    // 改为显式类选择器后必须与装箱管理页保持一致。
    for (const path of ['/operations-center', '/nginx-browser']) {
      await page.goto(path, { waitUntil: 'domcontentloaded' })
      const title = page.locator('.mrr-page-header h1').first()
      await expect(title).toBeVisible({ timeout: 20_000 })
      expect(await title.evaluate(node => window.getComputedStyle(node).fontSize)).toBe(archiveTitleSize)
    }

    await page.evaluate(() => {
      const storageKey = 'MRR-ADMIN:app-settings'
      const rawSettings = localStorage.getItem(storageKey)
      const savedSettings = rawSettings ? JSON.parse(rawSettings) : { app: {} }
      savedSettings.app = { ...savedSettings.app, pageTitleStyle: 'card' }
      localStorage.setItem(storageKey, JSON.stringify(savedSettings))
    })

    for (const target of [
      { path: '/settings', selector: '.settings-page > .mrr-page-header' },
      { path: '/help', selector: '.help-center > .mrr-page-header' },
      { path: '/operations-center', selector: '.mrr-page-header' },
      { path: '/nginx-browser', selector: '.mrr-page-header' },
    ]) {
      await page.goto(target.path, { waitUntil: 'domcontentloaded' })
      await expect(page.locator('html')).toHaveAttribute('data-page-title-style', 'card')
      const header = page.locator(target.selector)
      await expect(header).toBeVisible({ timeout: 20_000 })
      const style = await header.evaluate((node) => {
        const style = window.getComputedStyle(node)
        return { backgroundImage: style.backgroundImage, backgroundColor: style.backgroundColor, borderWidth: style.borderTopWidth, borderStyle: style.borderTopStyle, borderRadius: Number.parseFloat(style.borderRadius), boxShadow: style.boxShadow }
      })
      expect(style.backgroundImage).toBe('none')
      expect(style.backgroundColor).not.toBe('rgba(0, 0, 0, 0)')
      expect(style.borderWidth).toBe('1px')
      expect(style.borderStyle).toBe('solid')
      expect(style.borderRadius).toBeGreaterThan(0)
      expect(style.boxShadow).toBe('none')
    }
  })
})

const businessRoutes = [
  '/',
  '/users',
  '/permissions',
  '/settings',
  '/help',
  '/records',
  '/patients',
  '/ocr-batches',
  '/statistics',
  '/statistics-archives',
  '/statistics-detail',
  '/archive-boxes',
  '/oss-migration',
  '/oss-browser',
  '/data-exchange',
  '/data-relations',
  '/archive-workbench',
  '/operations-center',
  '/database-browse',
  '/logs',
  '/runtime-errors',
  '/audit-images',
  '/monitoring',
  '/response-analysis',
  '/auth-test',
  '/nginx-browser',
  '/ui-components',
]

test('所有后台页头采用相同尺寸和左右边界', async ({ page }, testInfo) => {
  test.setTimeout(240_000)
  await page.setViewportSize({ width: 2400, height: 1000 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { pageTitleStyle: 'card', colorScheme: 'light', enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  const measure = async () => {
    const header = page.locator('.mrr-page-header').first()
    await expect(header).toBeVisible()
    await expect(header.locator('h1')).toBeVisible()
    return header.evaluate((el) => {
      const css = getComputedStyle(el)
      const rect = el.getBoundingClientRect()
      const title = el.querySelector('h1')!
      const description = el.querySelector('.mrr-page-header__description')!
      return {
        x: rect.x,
        width: rect.width,
        height: rect.height,
        titleSize: getComputedStyle(title).fontSize,
        descriptionSize: getComputedStyle(description).fontSize,
        paddingTop: css.paddingTop,
        paddingBottom: css.paddingBottom,
        paddingLeft: css.paddingLeft,
        paddingRight: css.paddingRight,
        radius: css.borderRadius,
        shellWidth: el.closest('.mrr-page-shell')?.getBoundingClientRect().width ?? 0,
        overflow: el.scrollWidth > el.clientWidth + 1,
        // 页头右侧操作区（工作区切换等）必须与左侧标题区垂直居中，不能贴顶对齐。
        asideAlignment: (() => {
          const main = el.querySelector('.mrr-page-header__main')
          const aside = el.querySelector('.mrr-page-header__aside')
          if (!main || !aside) { return null }
          const mainRect = main.getBoundingClientRect()
          const asideRect = aside.getBoundingClientRect()
          if (!asideRect.width || !asideRect.height) { return null }
          return {
            sameRow: asideRect.top < mainRect.bottom && mainRect.top < asideRect.bottom,
            centerDelta: Math.abs((mainRect.top + mainRect.height / 2) - (asideRect.top + asideRect.height / 2)),
          }
        })(),
      }
    })
  }
  await visitVisualRoute(page, '/users')
  const baseline = await measure()
  expect(baseline.titleSize).toBe('22px')
  expect(baseline.descriptionSize).toBe('13px')
  expect(baseline.paddingTop).toBe('16px')
  for (const path of businessRoutes) {
    await visitVisualRoute(page, path)
    await expect(page.locator('html')).toHaveAttribute('data-page-title-style', 'card')
    const actual = await measure()
    expect(actual.titleSize, path).toBe(baseline.titleSize)
    expect(actual.descriptionSize, path).toBe(baseline.descriptionSize)
    expect(actual.paddingTop, path).toBe(baseline.paddingTop)
    expect(actual.paddingBottom, path).toBe(baseline.paddingBottom)
    expect(actual.paddingLeft, path).toBe(baseline.paddingLeft)
    expect(actual.paddingRight, path).toBe(baseline.paddingRight)
    expect(actual.radius, path).toBe(baseline.radius)
    expect(Math.abs(actual.width - actual.shellWidth), path).toBeLessThanOrEqual(1)
    // 帮助文档保留调整前的双列上限，页头和卡片仍需同宽、居中。
    const width = path === '/help' ? Math.min(1720, baseline.width) : baseline.width
    const left = baseline.x + (baseline.width - width) / 2
    expect(Math.abs(actual.width - width), path).toBeLessThanOrEqual(1)
    expect(Math.abs(actual.x - left), path).toBeLessThanOrEqual(1)
    expect(actual.overflow, path).toBe(false)
    if (actual.asideAlignment) {
      expect(actual.asideAlignment.sameRow, path).toBe(true)
      expect(actual.asideAlignment.centerDelta, path).toBeLessThanOrEqual(1)
    }
    await testInfo.attach(`header-geometry-${path.replace(/\//g, '_')}`, { body: JSON.stringify(actual), contentType: 'application/json' })
  }
})

for (const style of ['plain', 'card']) {
  test(`${style} 窄屏页头操作和标题左对齐，工作区切换优先`, async ({ page }) => {
    await page.addInitScript(style => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { pageTitleStyle: style, enableMotion: false },
      menu: { mode: 'single' },
      layout: { enableMobileAdaptation: true },
    })), style)
    await page.setViewportSize({ width: 390, height: 844 })
    for (const [path, title, workspace] of [['/logs', '日志管理', false], ['/records', '扫描页数据', true]] as const) {
      await page.goto(path)
      const header = page.locator('.mrr-page-header')
      await expect(header.getByRole('heading', { name: title, level: 1 })).toBeVisible()
      const measure = () => header.evaluate((el) => {
        const h1 = el.querySelector('h1')!.getBoundingClientRect()
        const actions = el.querySelector('.mrr-page-header__aside')!
        const first = Array.from(actions.children).find(node => node.getBoundingClientRect().width > 0)!
        const rect = first.getBoundingClientRect()
        return { aligned: Math.abs(rect.left - h1.left) <= 1, before: rect.bottom <= h1.top }
      })
      await expect.poll(measure).toEqual({ aligned: true, before: workspace })
      await expect(page.locator('.toolbar-leading [aria-current=page]')).toHaveText(title)
    }
    await page.setViewportSize({ width: 1440, height: 900 })
    await expect(page.getByRole('navigation', { name: '面包屑导航' })).toBeVisible()
    await expect(page.locator('.toolbar-leading [aria-current=page]')).toHaveCount(1)
  })
}

for (const style of ['plain', 'card']) {
  test(`${style} 运维工作区切换在窄屏标题上方，任务操作留在说明下方`, async ({ page }) => {
    await page.addInitScript(style => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { pageTitleStyle: style, enableMotion: false },
      layout: { enableMobileAdaptation: true },
    })), style)
    await page.goto('/operations-center')
    const header = page.locator('.mrr-page-header')
    const workspace = header.locator('[data-workspace-switch="operations"]')
    await expect(header.getByRole('button', { name: '刷新看板' })).toBeEnabled()
    await expect(header.getByRole('button', { name: '查看存储事件概览' })).toBeVisible()
    const positions = () => header.evaluate((el) => {
      const workspace = el.querySelector('[data-workspace-switch]')!.getBoundingClientRect()
      const title = el.querySelector('h1')!.getBoundingClientRect()
      const description = el.querySelector('.mrr-page-header__description')!.getBoundingClientRect()
      const summary = el.querySelector('.mrr-summary-trigger')!.getBoundingClientRect()
      const actions = Array.from(el.querySelectorAll('.mrr-page-header__aside button'), node => node.getBoundingClientRect())
      return {
        count: actions.length,
        beside: summary.left >= title.right && summary.top < title.bottom && summary.bottom > title.top,
        before: workspace.bottom <= title.top && Math.abs(workspace.left - title.left) <= 1,
        after: actions.every(rect => rect.top >= description.bottom),
        aligned: [workspace, ...actions].every(rect => rect.top < description.bottom && rect.bottom > title.top),
        overflow: el.scrollWidth > el.clientWidth + 1,
      }
    })
    for (const width of [1440, 760, 390, 320, 1440]) {
      await page.setViewportSize({ width, height: 900 })
      await expect.poll(positions).toEqual({ count: 3, beside: true, before: width <= 760, after: width <= 760, aligned: width > 760, overflow: false })
    }
    await page.setViewportSize({ width: 390, height: 844 })
    await workspace.getByText('维护操作').click()
    await expect(page.getByRole('tab', { name: '维护模式' })).toHaveAttribute('aria-selected', 'true')
    await expect(header.getByRole('button')).toHaveCount(0)
    await expect(workspace).toBeVisible()
  })
}

test('最窄工作区切换仍能完整读出三个视图并用键盘切换', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { enableMotion: false, pageTitleStyle: 'card' },
      layout: { enableMobileAdaptation: true },
    }))
  })
  await page.setViewportSize({ width: 320, height: 900 })
  await page.goto('/statistics-archives')
  const views = page.getByRole('radiogroup', { name: '病案扫描视图' })
  for (const width of [320, 390, 760, 1440, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expectSegmentLabels(views, width, ['统计概览', '扫描页数据', '病案数据'])
  }
  await views.getByRole('radio', { name: '病案数据' }).press('ArrowLeft')
  await expect(page).toHaveURL(/\/records$/)
  await expect(views.getByRole('radio', { name: '扫描页数据' })).toBeChecked()
})
