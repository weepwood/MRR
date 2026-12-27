import type { Page } from '@playwright/test'
import type { ReviewPage } from './ui-page-catalog'
import { expect } from '@playwright/test'
import { isolateLocalVisualSettings } from './local-visual-settings'
import { expectInputHints, expectSegmentLabels, settleGeometry } from './settled-geometry'

export function trackUiErrors(page: Page) {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.name))
  // Vue 会接管组件事件异常，不一定触发 pageerror。只记录错误类别，避免带入请求内容。
  page.on('console', (message) => {
    if (message.type() === 'error' && message.text().includes('[Vue error]')) { errors.push('Vue') }
  })
  return errors
}

export async function prepareVisualPage(page: Page, theme: string, palette = 'mrr', style = 'card') {
  const errors = trackUiErrors(page)
  await isolateLocalVisualSettings(page)
  await page.addInitScript(({ theme, palette, style }) => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme: theme, themePalette: palette, pageTitleStyle: style, enableMotion: false },
      menu: { mode: 'single' },
      layout: { enableMobileAdaptation: true },
    }))
  }, { theme, palette, style })
  return errors
}

export async function checkPageIdentity(page: Page, item: ReviewPage) {
  const target = item.destination ?? (item.path.includes(':') ? item.entry! : item.path)
  const expected = new URL(target, page.url())
  await expect.poll(() => {
    const url = new URL(page.url())
    if (item.destination) { return url.href === expected.href }
    return url.pathname === expected.pathname && (!expected.hash || url.hash === expected.hash)
      && [...expected.searchParams].every(([key, value]) => url.searchParams.get(key) === value)
  }, { message: `确认 ${item.key} 的路由与重定向目标` }).toBe(true)
  await expect(page.locator('#browser-compat-blocker')).toBeHidden()
  await expect(page.getByRole('main')).toHaveCount(1)
  await expect(page.getByRole('heading', { level: 1 })).toHaveCount(1)
  await expect(page.getByRole('heading', { level: 1, name: item.heading, exact: true })).toBeVisible()
  await expect(page.locator('.app-loading:visible,.el-loading-mask:visible,.app-error:visible')).toHaveCount(0)
}

export async function checkLayout(page: Page, width: number, theme: string, palette = 'mrr', style = 'card') {
  await page.setViewportSize({ width, height: 900 })
  await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
  await settleGeometry(page.locator('main,[role="main"]').filter({ visible: true }).first())
  // 表格和页签内部可横向滚动，外层容器及其操作区必须在工作区内。
  const measure = () => page.evaluate(() => {
    const html = document.documentElement
    const shell = document.querySelector('.mrr-page-shell') ?? document.querySelector('main,[role="main"]')!
    const shared = [
      '.mrr-filter-bar',
      '.mrr-filter-bar__fields',
      '.mrr-filter-bar__actions',
      '.mrr-section-card__header',
      '.mrr-section-card__actions',
      '.mrr-section-card__copy',
      '.mrr-page-header',
      '.mrr-page-header__aside',
      '.mrr-page-header__copy',
      '.el-pagination',
      '.settings-layout',
      '.analysis-stack',
      '.mrr-data-table-panel',
      '.app-loading',
      '.app-empty',
      '.app-error',
      '.el-card__body',
      '.mrr-metric-card',
    ]
    const overflow = shared.filter(selector => Array.from(document.querySelectorAll(selector)).some(el =>
      el.clientWidth > 0 && el.scrollWidth > el.clientWidth + 2 && getComputedStyle(el).visibility !== 'hidden'))
    if (html.scrollWidth > html.clientWidth + 1) { overflow.push('html') }
    if (shell.scrollWidth > shell.clientWidth + 2) { overflow.push('shell') }
    return {
      document: html.scrollWidth,
      shell: [shell.clientWidth, shell.scrollWidth],
      dark: html.classList.contains('dark'),
      actualPalette: html.dataset.mrrPalette || 'mrr',
      titleStyle: html.dataset.pageTitleStyle,
      overflow,
    }
  })
  let result: Awaited<ReturnType<typeof measure>> | undefined
  await expect.poll(async () => {
    result = await measure()
    return result
  }).toMatchObject({ dark: theme === 'dark', actualPalette: palette, titleStyle: style, overflow: [] })
  await expectSegmentLabels(page, width)
  const hints = page.locator('input[placeholder]:not([placeholder=""]):placeholder-shown:visible')
  if (await hints.count()) { await expectInputHints(hints, width) }
  return result!
}
