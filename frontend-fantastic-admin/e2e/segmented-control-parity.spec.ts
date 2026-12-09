import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { chooseReadingSetting } from './helpers/reading-settings'

async function surface(group: Locator) {
  return group.evaluate((root) => {
    const style = (element: Element) => getComputedStyle(element)
    const selected = root.querySelector('.el-segmented__item-selected')!
    const items = [...root.querySelectorAll('.el-segmented__item')]
    return {
      track: style(root).backgroundColor,
      trackRadius: style(root).borderRadius,
      selected: style(selected).backgroundColor,
      selectionRadius: style(selected).borderRadius,
      itemRadii: items.map(item => style(item).borderRadius),
    }
  })
}

for (const palette of ['mrr', 'gr8r']) {
  for (const theme of ['light', 'dark']) {
    test(`${palette}/${theme} 分段选择器共用比例、细边与无悬停变色`, async ({ page }, info) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { colorScheme: theme, themePalette: palette, radius: 0.75, enableMotion: false } })), { palette, theme })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/ui-components')
      await page.getByLabel('查找组件', { exact: true }).fill('页签与提示')
      const gallery = page.locator('.el-segmented').filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) })
      await expect(gallery).toBeVisible()
      const galleryStyle = await surface(gallery)
      const checkSize = async (control: Locator, height: number, indicatorHeight: number) => {
        await expect(control).toHaveCSS('height', `${height}px`)
        await expect(control.locator('.el-segmented__item-selected')).toHaveCSS('height', `${indicatorHeight}px`)
      }
      await checkSize(page.locator('.el-segmented--small'), 32, 26)
      await checkSize(gallery, 36, 30)
      await checkSize(page.locator('.el-segmented--large'), 40, 32)
      for (const radius of ['0.25rem', '0.75rem', '1.25rem']) {
        await page.locator('html').evaluate((el, value) => el.style.setProperty('--radius', value), radius)
        for (const control of [page.locator('.el-segmented--small'), gallery, page.locator('.el-segmented--large')]) {
          await expect.poll(() => control.evaluate((el) => {
            const track = getComputedStyle(el)
            const selected = getComputedStyle(el.querySelector('.el-segmented__item-selected')!)
            const expected = Math.max(0, Number.parseFloat(track.borderRadius) - Number.parseFloat(track.paddingTop))
            return Math.abs(Number.parseFloat(selected.borderRadius) - expected)
          })).toBeLessThanOrEqual(0.1)
        }
      }
      await page.locator('html').evaluate(el => el.style.setProperty('--radius', '0.75rem'))
      const tabs = page.locator('.mrr-segmented-tabs .el-tabs__nav')
      await expect(tabs).toHaveCSS('background-color', galleryStyle.track)
      // The visible shared tab indicator is a pseudo-element; the native bar is hidden.
      await expect(tabs).toHaveAttribute('data-indicator-ready', '')
      await expect.poll(() => tabs.evaluate(el => getComputedStyle(el, '::before').backgroundColor)).toBe(galleryStyle.selected)
      await expect.poll(() => tabs.evaluate(el => getComputedStyle(el, '::before').borderRadius)).toBe(galleryStyle.selectionRadius)
      for (const width of [1440, 760, 390]) {
        await page.setViewportSize({ width, height: 900 })
        await expect.poll(() => page.locator('.segmented-example .el-segmented').evaluateAll(controls => controls.every((control) => {
          const r = control.getBoundingClientRect()
          const items = [...control.querySelectorAll('.el-segmented__item')]
          const inset = Number.parseFloat(getComputedStyle(control).paddingLeft)
          return !control.classList.contains('is-block') && r.width <= 260
            && Math.abs(r.width - items.reduce((sum, item) => sum + item.getBoundingClientRect().width, 0) - inset * 2) <= 2
        }))).toBe(true)
        await expect.poll(() => tabs.locator('.el-tabs__item').evaluateAll(items => items.every((item) => {
          const css = getComputedStyle(item)
          return Math.abs(Number.parseFloat(css.paddingLeft) - Number.parseFloat(css.fontSize) * 0.9) < 0.1
            && css.paddingLeft === css.paddingRight
        }))).toBe(true)
      }
      await page.setViewportSize({ width: 1440, height: 900 })
      const widthBefore = await gallery.boundingBox()
      await gallery.locator('.el-segmented__item').filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) }).click()
      await expect.poll(() => gallery.evaluate((el) => {
        const selected = el.querySelector('.el-segmented__item-selected')!.getBoundingClientRect()
        const item = el.querySelector('.el-segmented__item.is-selected')!.getBoundingClientRect()
        return Math.abs(selected.x - item.x) <= 1 && Math.abs(selected.width - item.width) <= 1
      })).toBe(true)
      expect((await gallery.boundingBox())!.width).toBeCloseTo(widthBefore!.width, 1)
      expect(galleryStyle.itemRadii.every(radius => radius === galleryStyle.selectionRadius)).toBe(true)
      const hover = gallery.locator('.el-segmented__item').filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) })
      await gallery.getByRole('radio', { name: '隐藏', exact: true }).press('Space')
      const paint = (item: Locator) => item.evaluate((el) => {
        const css = getComputedStyle(el)
        return { bg: css.backgroundColor, color: css.color, shadow: css.boxShadow }
      })
      const beforeHover = await paint(hover)
      await hover.hover()
      expect(await paint(hover)).toEqual(beforeHover)
      await expect(hover).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
      await expect(hover).toHaveCSS('border-radius', galleryStyle.selectionRadius)
      // Pressed but not yet selected must not paint an extra tile either.
      await page.mouse.down()
      expect(await paint(hover)).toEqual(beforeHover)
      await page.mouse.move(0, 0)
      await page.mouse.up()
      const otherTab = tabs.getByRole('tab', { name: '交互说明' })
      const tabBefore = await paint(otherTab)
      await otherTab.hover()
      expect(await paint(otherTab)).toEqual(tabBefore)
      await otherTab.click()
      await expect(otherTab).toHaveAttribute('aria-selected', 'true')
      const selectedPaint = await paint(otherTab)
      expect(selectedPaint.color).not.toBe(tabBefore.color)
      await page.mouse.move(0, 0)
      expect(await paint(otherTab)).toEqual(selectedPaint)
      expect(Number.parseFloat(galleryStyle.trackRadius) - Number.parseFloat(galleryStyle.selectionRadius)).toBe(3)
      await expect.poll(() => gallery.locator('.el-segmented__item-selected').evaluate(el => getComputedStyle(el).boxShadow)).toContain('0.5px')
      await gallery.screenshot({ path: info.outputPath('scrollbar-hover.png') })
      await page.goto('/archive')
      await page.getByRole('button', { name: '更多显示设置' }).click()
      const settings = page.locator('.archive-more-settings')
      await expect(settings.locator('.el-segmented')).toHaveCount(0)
      await expect(settings.getByRole('radiogroup', { name: '工作区布局' })).toBeVisible()
      await expect(settings.getByRole('region', { name: '布局与显示', exact: true })).toBeVisible()
      await chooseReadingSetting(page, '滚动条', '半隐藏')
      await expect(page.locator('.archive-page')).toHaveClass(/scrollbars-semi-hidden/)
    })
  }
}
