import type { Locator, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
})

async function tabTo(page: Page, target: Locator) {
  await expect(target).toBeVisible()
  for (let step = 0; step < 40; step++) {
    if (await target.evaluate(element => element === document.activeElement)) {
      return
    }
    await page.keyboard.press('Tab')
  }
  await expect(target).toBeFocused()
}

for (const mode of ['side', 'head'] as const) {
  test(`${mode} 导航可以用 Tab 切换分组并打开病案扫描统计`, async ({ page }) => {
    await page.addInitScript((menuMode) => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ menu: { mode: menuMode } }))
    }, mode)
    await page.goto('/users')

    await expect.poll(() => page.locator('.topbar-container').evaluate((toolbar) => {
      const workArea = toolbar.closest('.main-container')!.getBoundingClientRect()
      const bar = toolbar.getBoundingClientRect()
      return Math.max(Math.abs(workArea.left - bar.left), Math.abs(workArea.right - bar.right))
    })).toBeLessThanOrEqual(2)
    const group = page.getByRole('navigation', { name: '主导航' }).getByRole('button', { name: '业务', exact: true })
    await tabTo(page, group)
    await expect(group).toHaveCSS('outline-style', 'solid')
    await page.keyboard.press(mode === 'side' ? 'Enter' : 'Space')
    await expect(group).toHaveAttribute('aria-pressed', 'true')

    const statistics = page.getByRole('link', { name: '病案扫描统计', exact: true })
    await tabTo(page, statistics)
    await page.keyboard.press('Enter')
    await expect(page).toHaveURL(/\/statistics$/)
    await expect(statistics).toHaveAttribute('aria-current', 'page')
    const views = page.getByRole('radiogroup', { name: '病案扫描视图' })
    await views.getByRole('radio', { name: '统计概览' }).press('ArrowRight')
    await expect(page).toHaveURL(/\/records$/)
    await expect(views.getByRole('radio', { name: '扫描页数据' })).toBeFocused()
    await expect(statistics).toHaveAttribute('aria-current', 'page')
    await expect(group).toHaveAttribute('aria-pressed', 'true')
  })
}

test('单侧栏分组选中态、键盘焦点与旧浏览器展开降级', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ menu: { mode: 'single' } }))
    const supports = CSS.supports.bind(CSS)
    CSS.supports = (...args: [string, string?]) => args[0] === 'height' && args[1] === 'calc-size(auto, size)'
      ? false
      : args[1] === undefined ? supports(args[0]) : supports(args[0], args[1])
  })
  await page.goto('/users')
  const group = page.getByRole('button', { name: '系统', exact: true })
  const users = page.getByRole('link', { name: '用户管理', exact: true })
  await expect(users).toBeVisible()
  await tabTo(page, group)
  await expect(group).toHaveAttribute('aria-expanded', 'true')
  await page.keyboard.press('Enter')
  await expect(group).toHaveAttribute('aria-expanded', 'false')
  await expect(users).toBeHidden()
  await page.keyboard.press('Space')
  await expect(group).toHaveAttribute('aria-expanded', 'true')
  await tabTo(page, users)
})

test('收起侧栏的浮层支持键盘进入、退出及鼠标悬停', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme: 'dark' },
      menu: { mode: 'single' },
    }))
  })
  await page.goto('/users')
  await expect(page.locator('html')).toHaveClass(/\bdark\b/)
  const collapse = page.getByRole('button', { name: '收起侧边栏', exact: true })
  await tabTo(page, collapse)
  await page.keyboard.press('Enter')
  await expect(page.locator('.sub-sidebar-container')).toHaveClass(/\bis-collapse\b/)
  const group = page.getByRole('button', { name: '系统', exact: true })
  const users = page.getByRole('link', { name: '用户管理', exact: true })
  await tabTo(page, group)
  await expect(group).toHaveAttribute('aria-expanded', 'false')
  await page.keyboard.press('Space')
  await expect(group).toHaveAttribute('aria-expanded', 'true')
  await expect(users).toBeFocused()
  await expect(users).toHaveCSS('outline-style', 'solid')
  const popup = page.locator('.saas-popup-menu:visible')
  await expect.poll(() => popup.evaluate((el) => {
    const outer = el.getBoundingClientRect()
    const row = el.querySelector('.menu-item-container')!
    const inner = row.getBoundingClientRect()
    const inset = inner.left - outer.left
    const radius = Number.parseFloat(getComputedStyle(el).borderTopLeftRadius)
    const rowRadius = Number.parseFloat(getComputedStyle(row).borderTopLeftRadius)
    return { inset: Math.round(inset), delta: Math.round(Math.abs(rowRadius - Math.max(0, radius - inset))) }
  })).toEqual({ inset: 5, delta: 0 })
  await page.keyboard.press('Escape')
  await expect(group).toBeFocused()
  await expect(group).toHaveAttribute('aria-expanded', 'false')
  await expect(users).toBeHidden()

  await group.hover()
  await expect(users).toBeVisible()
  await users.hover()
  await expect(users).toBeVisible()
  await page.mouse.move(800, 450)
  await expect(users).toBeHidden()
})

test('移动侧栏关闭后退出 Tab 顺序，Escape 将焦点交回工具栏', async ({ page }) => {
  await page.setViewportSize({ width: 720, height: 900 })
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      layout: { enableMobileAdaptation: true },
      menu: { mode: 'side' },
    }))
  })
  await page.goto('/users')
  const sidebar = page.locator('#mrr-sidebar')
  const toggle = page.getByRole('button', { name: '切换侧栏导航' })
  await expect(sidebar).toBeHidden()
  await page.keyboard.press('Tab')
  expect(await sidebar.evaluate(element => element.contains(document.activeElement))).toBe(false)
  await tabTo(page, toggle)
  await page.keyboard.press('Enter')
  await expect(toggle).toHaveAttribute('aria-expanded', 'true')
  const group = sidebar.getByRole('button', { name: '业务', exact: true })
  await tabTo(page, group)
  await page.keyboard.press('Space')
  await expect(group).toHaveAttribute('aria-pressed', 'true')
  await page.keyboard.press('Escape')
  await expect(sidebar).toBeHidden()
  await expect(toggle).toBeFocused()
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
})

test('首个键盘入口直达主内容，不更改地址或调起侧栏', async ({ page }) => {
  await page.goto('/users')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  const skip = page.getByRole('link', { name: '跳至主内容' })
  await expect(skip).toBeVisible()
  await page.keyboard.press('Tab')
  await expect(skip).toBeFocused()
  await expect(skip).toBeInViewport()
  await page.keyboard.press('Enter')
  const main = page.getByRole('main')
  await expect(main).toBeFocused()
  await expect(page).toHaveURL(/\/users$/)
  await page.keyboard.press('Tab')
  expect(await main.evaluate(element => element.contains(document.activeElement))).toBe(true)
})

test('展开移动侧栏时切回桌面，页面恢复滚动', async ({ page }) => {
  await page.setViewportSize({ width: 720, height: 700 })
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      layout: { enableMobileAdaptation: true },
      menu: { mode: 'side' },
    }))
  })
  await page.goto('/users')
  const toggle = page.getByRole('button', { name: '切换侧栏导航' })
  await toggle.click()
  await expect(page.locator('body')).toHaveClass(/\boverflow-hidden\b/)
  await page.setViewportSize({ width: 1440, height: 700 })
  await expect(toggle).toBeHidden()
  await expect(page.locator('body')).not.toHaveClass(/\boverflow-hidden\b/)
  // 其他界面已持有的锁不能被抽屉关闭时释放。
  await page.setViewportSize({ width: 720, height: 700 })
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
  await page.locator('body').evaluate(body => body.classList.add('overflow-hidden'))
  await toggle.click()
  await expect(toggle).toHaveAttribute('aria-expanded', 'true')
  await page.getByRole('button', { name: '关闭侧栏导航' }).click()
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
  await expect(page.locator('body')).toHaveClass(/\boverflow-hidden\b/)
  await page.locator('body').evaluate(body => body.classList.remove('overflow-hidden'))
})
