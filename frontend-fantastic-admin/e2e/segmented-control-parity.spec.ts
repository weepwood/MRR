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
      trackColor: style(root).color,
      trackRadius: style(root).borderRadius,
      selected: style(selected).backgroundColor,
      selectionRadius: style(selected).borderRadius,
      itemRadii: items.map(item => style(item).borderRadius),
    }
  })
}

for (const palette of ['mrr', 'gr8r']) {
  for (const theme of ['light', 'dark']) {
    test(`${palette}/${theme} 分段选择器与组件库共用表面与同心圆角且悬停不变色`, async ({ page }, info) => {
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
      await checkSize(gallery, 40, 32)
      await checkSize(page.locator('.el-segmented--large'), 44, 36)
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
      await expect(tabs.locator('.el-tabs__active-bar')).toHaveCSS('background-color', galleryStyle.selected)
      await expect(tabs.locator('.el-tabs__active-bar')).toHaveCSS('border-radius', galleryStyle.selectionRadius)
      expect(galleryStyle.itemRadii.every(radius => radius === galleryStyle.selectionRadius)).toBe(true)
      const hover = gallery.locator('.el-segmented__item').filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) })
      await gallery.getByRole('radio', { name: '隐藏', exact: true }).press('Space')
      await hover.hover()
      await expect(hover).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
      await expect(hover).toHaveCSS('color', galleryStyle.trackColor)
      await expect(hover).toHaveCSS('border-radius', galleryStyle.selectionRadius)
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
