import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors } from './helpers/resize-errors'

for (const { path, selector } of [
  { path: '/auth-test', selector: '.test-tabs' },
  { path: '/operations-center', selector: '.diagnostics-tabs' },
  { path: '/oss-migration', selector: '.workspace-tabs' },
  { path: '/data-relations', selector: '.workbench-tabs' },
  { path: '/data-exchange', selector: '.dataset-tabs' },
]) {
  test(`${path} 内容页签首尾导航保留焦点及唯一选中状态`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    const errors = await trackResizeErrors(page)
    if (path === '/oss-migration') {
      await page.addInitScript(() => {
        const sizes = new Map<Element, ResizeObserverSize>()
        window.ResizeObserver = class extends ResizeObserver {
          constructor(callback: ResizeObserverCallback) {
            super((entries, observer) => {
              for (const entry of entries) { sizes.set(entry.target, entry.borderBoxSize[0]) }
              callback(entries, observer)
            })
          }
        }
        window.addEventListener('error', (event) => {
          if (!event.message?.includes('ResizeObserver')) { return }
          const changes: string[] = []
          for (const [node, size] of sizes) {
            if (!(node instanceof HTMLElement) || !node.isConnected || !size) { continue }
            const { width, height } = node.getBoundingClientRect()
            if (width !== size.inlineSize || height !== size.blockSize) {
              changes.push(`${node.classList[0]} ${size.inlineSize}x${size.blockSize} -> ${width}x${height}`)
            }
          }
          const diagnostic = window as typeof window & { recordResizeError: (message: string) => void }
          diagnostic.recordResizeError(JSON.stringify([window.innerWidth, changes.slice(0, 20)]))
        })
      })
    }
    await page.goto(path)
    await expect(page.locator(selector)).toHaveClass(/mrr-segmented-tabs/)
    const tablist = page.locator(selector).locator(':scope > .el-tabs__header').getByRole('tablist')
    const tabs = tablist.getByRole('tab')
    await expect.poll(() => tabs.count()).toBeGreaterThanOrEqual(2)
    const first = tabs.first()
    const last = tabs.last()
    await first.focus()
    await page.keyboard.press('End')
    await expect(last).toBeFocused()
    await expect(last).toHaveAttribute('aria-selected', 'true')
    await expect(tablist.locator('[aria-selected="true"]')).toHaveCount(1)
    await page.keyboard.press('Home')
    await expect(first).toBeFocused()
    await expect(first).toHaveAttribute('aria-selected', 'true')
    await expect(tablist.locator('[aria-selected="true"]')).toHaveCount(1)
    await expect(first).toBeInViewport()
    if (path === '/oss-migration') {
      await expect(page.locator(`${selector}.mrr-segmented-tabs--sticky`)).toHaveCount(1)
      await expect(page.locator('.workspace-tabs')).toHaveCSS('position', 'sticky')
      await expect(page.locator('.workspace-tabs > .el-tabs__header')).toHaveCSS('position', 'static')
    }
    else {
      await expect(page.locator(`${selector}.mrr-segmented-tabs--sticky`)).toHaveCount(1)
      await expect(page.locator(`${selector} > .el-tabs__header`)).toHaveCSS('position', 'sticky')
      // 页签切换由 v-show 完成，显示时重放淡入动画，避免内容硬切。
      await expect.poll(() => page.locator(`${selector} .el-tab-pane:visible`).first().evaluate(el => getComputedStyle(el).animationName)).toBe('mrr-segmented-pane-enter')
    }
    if (path === '/oss-migration') {
      const card = page.locator('.workspace-card')
      await expect(card).toHaveClass(/mrr-section-card/)
      await expect(card.locator('.el-card__header')).toHaveCount(0)
      for (const width of [1440, 390]) {
        await page.setViewportSize({ width, height: 900 })
        await expect(card.locator('.el-card__body')).toHaveCSS('padding-top', '8px')
        await expect.poll(() => card.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
        await expect(card.locator('.mrr-filter-bar')).toBeVisible()
      }
    }
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    expect(errors).toEqual([])
  })
}
