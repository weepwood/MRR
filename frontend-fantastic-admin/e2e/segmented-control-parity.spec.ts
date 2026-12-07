import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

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
    test(`${palette}/${theme} 分段选择器与组件库共用表面和悬停圆角`, async ({ page }, info) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { colorScheme: theme, themePalette: palette, enableMotion: false } })), { palette, theme })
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
      const tabs = page.locator('.mrr-segmented-tabs .el-tabs__nav')
      await expect(tabs).toHaveCSS('background-color', galleryStyle.track)
      await expect(tabs.locator('.el-tabs__active-bar')).toHaveCSS('background-color', galleryStyle.selected)
      await expect(tabs.locator('.el-tabs__active-bar')).toHaveCSS('border-radius', galleryStyle.selectionRadius)
      await page.goto('/archive')
      await page.getByRole('button', { name: '更多显示设置' }).click()
      const settings = page.locator('.archive-more-settings')
      const group = settings.locator('.el-segmented').filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) })
      await expect(group).toBeVisible()
      expect(await surface(group)).toEqual(galleryStyle)
      await checkSize(group, 40, 32)
      await expect(settings.getByRole('region', { name: '布局与显示', exact: true })).toBeVisible()
      const inline = settings.locator('.el-segmented').filter({ has: page.getByRole('radio', { name: '双栏', exact: true }) })
      await checkSize(inline, 32, 26)
      expect(galleryStyle.itemRadii.every(radius => radius === galleryStyle.selectionRadius)).toBe(true)
      const options = group.locator('.el-segmented__item')
      const target = group.getByRole('radio', { name: '半隐藏', exact: true })
      const hover = options.filter({ has: page.getByRole('radio', { name: '半隐藏', exact: true }) })
      await group.getByRole('radio', { name: '隐藏', exact: true }).press('Space')
      await expect(group.getByRole('radio', { name: '隐藏', exact: true })).toBeChecked()
      await hover.hover()
      await expect(hover).not.toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
      await expect(hover).toHaveCSS('border-radius', galleryStyle.selectionRadius)
      await group.screenshot({ path: info.outputPath('scrollbar-hover.png') })
      await target.press('Space')
      await expect(target).toBeChecked()
      await expect(page.locator('.archive-page')).toHaveClass(/scrollbars-semi-hidden/)
      await expect(group.getByRole('radio', { name: '隐藏', exact: true })).not.toBeChecked()
    })
  }
}
