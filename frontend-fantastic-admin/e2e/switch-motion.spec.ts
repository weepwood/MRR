import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

const curve = 'cubic-bezier(0.32, 0, 0.24, 1)'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { colorScheme: 'light', enableMotion: true },
    menu: { mode: 'single', subMenuCollapse: false },
    toolbar: { colorScheme: true },
    tabbar: { enable: true },
  })))
  await page.setViewportSize({ width: 1440, height: 900 })
})

test('展厅分段、页签和开关使用同一短程曲线，关闭动效后保留选中状态', async ({ page }) => {
  await page.goto('/ui-components')
  const segment = page.locator('.el-segmented').filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) })
  const track = page.locator('.mrr-segmented-tabs .el-tabs__nav').first()
  await expect(track).toHaveAttribute('data-indicator-ready', '')
  const indicator = segment.locator('.el-segmented__item-selected')
  const thumb = page.locator('.el-switch__action').first()
  for (const control of [indicator, track, thumb]) {
    await expect.poll(() => control.evaluate((el) => {
      const style = getComputedStyle(el, el.matches('.el-tabs__nav') ? '::before' : null)
      return [style.transitionDuration.split(', ')[0], style.transitionTimingFunction]
    })).toEqual(['0.18s', expect.stringContaining(curve)])
  }
  const target = segment.getByRole('radio', { name: '不隐藏', exact: true })
  await segment.getByText('不隐藏', { exact: true }).click()
  await expect(target).toBeChecked()
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect(indicator).toHaveCSS('transition-duration', '0s')
  await segment.getByText('隐藏', { exact: true }).click()
  await expect(segment.getByRole('radio', { name: '隐藏', exact: true })).toBeChecked()
})

test('业务页的导航指示线、侧栏和路由标签同步切换', async ({ page }) => {
  await page.goto('/patients')
  const nav = page.locator('#mrr-sub-navigation')
  const current = nav.getByRole('link', { name: '患者管理', exact: true })
  await expect(current).toHaveAttribute('aria-current', 'page')
  const tabs = page.locator('.tabbar .tab-container')
  await expect(tabs).toHaveAttribute('data-indicator-ready', '')
  await expect.poll(() => tabs.evaluate(el => getComputedStyle(el, '::before').transitionTimingFunction)).toContain(curve)
  expect(await current.evaluate(el => getComputedStyle(el, '::after').transitionTimingFunction)).toContain(curve)
  for (const selector of ['.sidebar-container', '.main-container', '.menu-inline-branch']) {
    await expect.poll(() => page.locator(selector).first().evaluate(el => getComputedStyle(el).transitionTimingFunction)).toContain(curve)
  }
})

test('工具栏明暗主题切换按双向曲线展开，减少动态效果时直接切换', async ({ page }) => {
  await page.goto('/users')
  const dark = page.getByRole('button', { name: '切换为暗色主题' })
  await expect(dark).toBeVisible()
  const root = page.locator('html')
  await root.evaluate((el) => {
    const animate = el.animate.bind(el)
    el.animate = (frames, options) => {
      const animation = animate(frames, options)
      const timing = animation.effect!.getTiming()
      el.setAttribute('data-sampled-motion', JSON.stringify([timing.duration, timing.easing]))
      return animation
    }
  })
  await dark.click()
  await expect(root).toHaveClass(/\bdark\b/)
  await expect(root).toHaveAttribute('data-sampled-motion', JSON.stringify([220, curve]))
  await expect.poll(() => root.evaluate(el => el.getAnimations().length)).toBe(0)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await root.evaluate(el => el.removeAttribute('data-sampled-motion'))
  await page.getByRole('button', { name: '切换为亮色主题' }).click()
  await expect(root).not.toHaveClass(/\bdark\b/)
  await expect(root).not.toHaveAttribute('data-sampled-motion')
})

test('浏览器缺少视图过渡 API 时可直接切换明暗主题', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(document, 'startViewTransition', { value: undefined })
  })
  await page.goto('/users')
  await page.getByRole('button', { name: '切换为暗色主题' }).click()
  await expect(page.locator('html')).toHaveClass(/\bdark\b/)
  await page.getByRole('button', { name: '切换为亮色主题' }).click()
  await expect(page.locator('html')).not.toHaveClass(/\bdark\b/)
})

test('连续点击明暗切换不会留下未处理的取消异常', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/users')
  const toggle = page.getByRole('button', { name: '切换为暗色主题' })
  const count = await toggle.evaluate(async (el: HTMLButtonElement) => {
    const start = document.startViewTransition.bind(document)
    const finished: Promise<void>[] = []
    document.startViewTransition = (update) => {
      const transition = start(update)
      finished.push(transition.finished)
      return transition
    }
    el.click()
    el.click()
    await Promise.all(finished)
    return finished.length
  })
  expect(count).toBe(2)
  await expect(page.getByRole('button', { name: '切换为暗色主题' })).toBeVisible()
  expect(errors).toEqual([])
})

test('档案袋编号和图标同步切换，关闭动画仍可切回', async ({ page }) => {
  await page.goto('/archive?bah=00800003')
  const field = page.locator('.patient-field--record-number')
  const icon = field.locator('.field-switch-icon')
  const value = field.locator('.field-value')
  await field.getByRole('button', { name: '病案号' }).click()
  await expect(field.getByRole('button', { name: '上架号' })).toBeVisible()
  await expect(icon).toHaveCSS('transition-timing-function', curve)
  expect(await value.evaluate(el => getComputedStyle(el).animationTimingFunction)).toBe(curve)
  await page.locator('html').evaluate(el => el.dataset.motion = 'off')
  await expect(icon).toHaveCSS('transform', 'matrix(-1, 0, 0, -1, 0, 0)')
  await field.getByRole('button', { name: '上架号' }).click()
  await expect(field.getByRole('button', { name: '病案号' })).toBeVisible()
  await expect(icon).toHaveCSS('transform', 'none')
})
