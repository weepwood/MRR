import type { Locator, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { expectReadable } from './helpers/text-contrast'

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
  for (const palette of ['mrr', 'gr8r'] as const) {
    for (const theme of ['light', 'dark'] as const) {
      test(`${mode} ${palette}/${theme} 主导航名称完整，常态、悬停和选中文字可读`, async ({ page }) => {
        await page.addInitScript(({ mode, palette, theme }) => {
          localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
            app: { themePalette: palette, colorScheme: theme, enableMotion: false },
            menu: { mode },
            layout: { enableMobileAdaptation: true },
          }))
        }, { mode, palette, theme })
        await page.setViewportSize({ width: 1024, height: 900 })
        await page.goto('/patients')
        await expect(page.getByRole('heading', { level: 1, name: '患者管理' })).toBeVisible()
        await expect(page.locator('body')).toHaveAttribute('data-menu-mode', mode)
        await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
        await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(theme === 'dark')
        const navigation = page.getByRole('navigation', { name: '主导航', exact: true })
        const group = navigation.getByRole('button', { name: '数据治理', exact: true })
        const caption = group.getByText('数据治理', { exact: true })
        const selected = navigation.getByRole('button', { name: '业务', exact: true })
        for (const width of [1024, 320]) {
          if (width === 320) {
            await page.setViewportSize({ width, height: 760 })
            await page.getByRole('button', { name: '切换侧栏导航' }).click()
          }
          await page.mouse.move(width - 1, 1)
          await expect(group).toHaveAttribute('aria-pressed', 'false')
          await expect(selected).toHaveAttribute('aria-pressed', 'true')
          await expectReadable(selected.getByText('业务', { exact: true }))
          await expectReadable(caption)
          expect.soft(await group.evaluate(el => getComputedStyle(el).backgroundColor)).toBe('rgba(0, 0, 0, 0)')
          // 按实际文字测量，避免无障碍名称完整但按钮上只显示“数据…”。
          const size = await caption.evaluate((el) => {
            const range = document.createRange()
            range.selectNodeContents(el)
            return { text: range.getBoundingClientRect().width, available: el.getBoundingClientRect().width }
          })
          expect.soft(size.text, `${width}px 主导航应显示完整分组名称`).toBeLessThanOrEqual(size.available)
          await group.hover()
          await expect(group).not.toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
          await expectReadable(caption)
        }
      })
    }
  }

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

for (const mode of ['single', 'side', 'head'] as const) {
  test.describe(`${mode} 移动侧栏`, () => {
    test.beforeEach(async ({ page }) => {
      await page.setViewportSize({ width: 390, height: 844 })
      await page.addInitScript((mode) => {
        localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
          layout: { enableMobileAdaptation: true },
          menu: { mode },
        }))
      }, mode)
      await page.goto('/users')
    })

    test('点击后键盘接管，Escape 和遮罩都能关闭并还回焦点', async ({ page }) => {
      const toggle = page.getByRole('button', { name: '切换侧栏导航' })
      const sidebar = page.locator('#mrr-sidebar')
      await toggle.click()
      await expect(sidebar).toBeVisible()
      await expect(sidebar.locator('.mrr-navigation-control:focus')).toHaveCount(1)
      await page.keyboard.press('Escape')
      await expect(sidebar).toBeHidden()
      await expect(toggle).toBeFocused()
      await toggle.click()
      await page.getByRole('button', { name: '关闭侧栏导航' }).click({ position: { x: 375, y: 200 } })
      await expect(sidebar).toBeHidden()
      await expect(toggle).toBeFocused()
      await expect(page.locator('body')).not.toHaveClass(/\boverflow-hidden\b/)
    })

    test('窄屏和桌面切换时保留导航焦点，不抢筛选输入框', async ({ page }) => {
      const toggle = page.getByRole('button', { name: '切换侧栏导航' })
      const drawer = page.locator('#mrr-sidebar')
      const desktop = mode === 'head' ? page.locator('.header-container') : drawer
      const keyword = page.locator('.users-filter-bar').getByRole('textbox', { name: '关键词', exact: true })
      await toggle.press('Enter')
      await expect(drawer.locator('.mrr-navigation-control:focus')).toBeVisible()
      await page.setViewportSize({ width: 1440, height: 900 })
      await expect(toggle).toBeHidden()
      await expect(desktop.locator('.mrr-navigation-control:focus')).toBeVisible()
      await page.setViewportSize({ width: 390, height: 844 })
      await expect(toggle).toBeFocused()
      await expect(drawer).toBeHidden()
      await keyword.fill('sample')
      for (const width of [1440, 390]) {
        await page.setViewportSize({ width, height: 844 })
        await expect(page.locator('body')).toHaveAttribute('data-mode', width === 390 ? 'mobile' : 'pc')
        await expect(keyword).toBeFocused()
        await expect(keyword).toHaveValue('sample')
      }
    })

    test('双向 Tab 留在可见菜单，切回桌面后解除循环', async ({ page }) => {
      const toggle = page.getByRole('button', { name: '切换侧栏导航' })
      const sidebar = page.locator('#mrr-sidebar')
      await toggle.press('Enter')
      const first = sidebar.getByRole('link').first()
      await first.focus()
      // 使用原生 Tab 验证起点本身不会被浏览器跳过。
      await page.keyboard.press('Tab')
      await page.keyboard.press('Shift+Tab')
      await expect(first).toBeFocused()
      await page.keyboard.press('Shift+Tab')
      await expect(first).not.toBeFocused()
      expect(await sidebar.evaluate(el => el.contains(document.activeElement))).toBe(true)
      await page.keyboard.press('Tab')
      await expect(first).toBeFocused()
      await page.setViewportSize({ width: 1440, height: 900 })
      await expect(toggle).toBeHidden()
      // 桌面单侧栏的折叠按钮排在首页链接之前，从真实 Tab 顺序确认首尾边界。
      const skip = page.getByRole('link', { name: '跳至主内容' })
      await skip.focus()
      await page.keyboard.press('Tab')
      const desktopMenu = mode === 'head' ? page.locator('.header-container') : sidebar
      expect(await desktopMenu.evaluate(el => el.contains(document.activeElement))).toBe(true)
      await page.keyboard.press('Shift+Tab')
      await expect(skip).toBeFocused()
    })
  })
}
