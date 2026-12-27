import { expect, test } from '@playwright/test'
import { simulateColorMixFallback } from './helpers/color-mix-fallback'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { themePalette: 'gr8r', colorScheme: 'dark', enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.setViewportSize({ width: 1440, height: 900 })
})

test('局部主题的只读示例在缺少 :has 时仍保留只读底色', async ({ page }) => {
  await page.goto('/ui-components')
  await page.getByLabel('查找组件').fill('按钮与操作')
  const preview = page.getByRole('region', { name: '局部主题与尺寸对照' })
  await preview.getByText('经典亮', { exact: true }).click()
  const field = preview.locator('.el-input__wrapper').filter({ has: page.getByLabel('只读示例', { exact: true }) })
  const editable = preview.locator('.el-input__wrapper').filter({ has: page.getByLabel('局部预览输入') })
  const background = await field.evaluate(el => getComputedStyle(el).backgroundColor)
  await expect(editable).not.toHaveCSS('background-color', background)
  // 只关闭只读输入框的渐进增强规则，保留浏览器的其他能力。
  const changed = await page.evaluate(() => {
    let count = 0
    for (const style of document.querySelectorAll('style')) {
      const css = style.textContent || ''
      if (!css.includes('.el-input__inner[readonly]')) { continue }
      const next = css.replace(/@supports\s+selector\(:has\(\*\)\)/g, '@supports (display: mrr-unsupported)')
      if (next !== css) { style.textContent = next; count++ }
    }
    return count
  })
  expect(changed).toBeGreaterThan(0)
  await expect(field).toHaveCSS('background-color', background, { timeout: 2000 })
})

test('经典局部明暗配色与状态矩阵不污染全站', async ({ page }, testInfo) => {
  await page.goto('/ui-components')
  await page.getByLabel('查找组件').fill('按钮与操作')
  const preview = page.getByRole('region', { name: '局部主题与尺寸对照' })
  const surface = preview.locator('.local-theme-preview__surface')
  await expect(surface).toBeVisible()
  const before = await page.evaluate(() => ({
    settings: localStorage.getItem('MRR-ADMIN:app-settings'),
    card: getComputedStyle(document.documentElement).getPropertyValue('--mrr-card'),
  }))
  await preview.getByText('经典亮', { exact: true }).click()
  await expect(surface).toHaveCSS('background-color', 'rgb(255, 255, 255)')
  await expect(surface.locator('.el-button--primary').first()).toHaveCSS('background-color', 'rgb(37, 99, 235)')
  await preview.getByLabel('局部预览输入').fill('保留状态')
  await preview.getByText('经典暗', { exact: true }).click()
  await expect(surface).toHaveAttribute('data-preview-scheme', 'classic-dark')
  await expect(surface).not.toHaveCSS('background-color', 'rgb(255, 255, 255)')
  await expect(preview.getByLabel('局部预览输入')).toHaveValue('保留状态')
  const matrix = preview.locator('.local-theme-preview__matrix')
  await matrix.getByText('禁用', { exact: true }).click()
  await expect(matrix.getByRole('button', { name: '执行示例' })).toBeDisabled()
  await matrix.getByText('默认', { exact: true }).click()
  await expect(matrix.getByRole('button', { name: '执行示例' })).toBeEnabled()
  await matrix.getByLabel('局部校验输入').fill('通过')
  await expect(matrix.getByText('请输入示例值')).toHaveCount(0)
  await expect(matrix.getByRole('switch', { name: '局部禁用开关' })).toBeDisabled()
  const number = matrix.getByRole('spinbutton', { name: '局部数字输入' })
  await number.focus()
  await number.press('ArrowUp')
  await expect(number).toHaveValue('4')
  await matrix.locator('.el-select__wrapper').click()
  const popper = surface.locator('.el-select__popper:visible')
  await expect(popper).toBeVisible()
  await expect(popper).toHaveCSS('background-color', await surface.evaluate((el) => {
    const probe = document.createElement('span')
    probe.style.backgroundColor = 'var(--mrr-popover)'
    el.appendChild(probe)
    const color = getComputedStyle(probe).backgroundColor
    probe.remove()
    return color
  }))
  await popper.getByRole('option', { name: '归档', exact: true }).click()
  await expect(matrix.locator('.el-select')).toContainText('归档')

  expect(await page.evaluate(() => ({
    settings: localStorage.getItem('MRR-ADMIN:app-settings'),
    card: getComputedStyle(document.documentElement).getPropertyValue('--mrr-card'),
  }))).toEqual(before)
  await preview.screenshot({ path: testInfo.outputPath('classic-dark.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 375, height: 900 })
  const theme = preview.getByRole('radiogroup', { name: '局部预览主题' })
  await expect(theme.locator('.el-segmented__group')).toHaveClass(/el-segmented--vertical/)
  await expect(theme.getByRole('radio', { name: '经典暗' })).toBeChecked()
  await expect.poll(() => preview.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await page.setViewportSize({ width: 1440, height: 900 })
  await expect(theme.locator('.el-segmented__group')).toHaveClass(/el-segmented--horizontal/)
  await expect(theme.getByRole('radio', { name: '经典暗' })).toBeChecked()
  await expect(preview.getByLabel('局部预览输入')).toHaveValue('保留状态')
})

test('管理员权限全宽分组且其他角色可编辑', async ({ page }, testInfo) => {
  await page.goto('/permissions')
  const grid = page.locator('.roles-grid')
  const admin = grid.locator('.role-card.admin')
  await expect(admin).toBeVisible()
  await expect.poll(() => admin.evaluate(el => Math.abs(el.getBoundingClientRect().width - el.parentElement!.clientWidth))).toBeLessThan(2)
  const expand = admin.getByRole('button', { name: '查看全部权限' })
  await expect(expand).toHaveAttribute('aria-expanded', 'false')
  await expand.click()
  await expect(admin.locator('.permission-groups section').first()).toBeVisible()
  const permission = admin.locator('.permission-tags .el-tag--primary').first()
  await permission.focus()
  await expect(permission).toBeFocused()
  const tip = page.locator('.mrr-tooltip:visible').filter({ hasText: '；继承' })
  await expect(tip).toBeVisible()
  await expect(tip).toContainText(/；继承 .+/)
  await page.keyboard.press('Escape')
  await expect(tip).toBeHidden()
  await expect(permission).toBeFocused()
  await permission.blur()
  await expect(admin).toHaveClass(/mrr-section-card/)
  await expect.poll(() => admin.evaluate((el) => {
    const probe = document.createElement('span')
    probe.style.color = 'var(--mrr-tone-primary-border)'
    el.appendChild(probe)
    const expected = getComputedStyle(probe).color
    probe.remove()
    return getComputedStyle(el).borderTopColor === expected
  })).toBe(true)
  const role = grid.locator('.role-card:not(.admin)').first()
  await expect(role).toHaveClass(/mrr-section-card/)
  const name = await role.locator('.role-name-row strong').textContent()
  await role.getByRole('button', { name: '编辑' }).click()
  const dialog = page.getByRole('dialog', { name: /编辑角色/ })
  const draft = dialog.getByRole('textbox', { name: '角色名称' })
  await draft.fill('合成未保存角色')
  await expect(draft).toHaveValue('合成未保存角色')
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(role.locator('.role-name-row strong')).toHaveText(name!)
  await expect(role.getByRole('button', { name: '编辑' })).toBeEnabled()
  await page.screenshot({ path: testInfo.outputPath('permissions.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 375, height: 900 })
  await expect.poll(() => grid.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
})

test('热力图月份与格子对齐、键盘焦点可见', async ({ page }, testInfo) => {
  await page.goto('/response-analysis')
  const map = page.locator('.request-heatmap')
  await expect(map).toBeVisible()
  const offset = await map.evaluate(el => Math.abs(el.querySelector('.month-labels')!.getBoundingClientRect().left - el.querySelector('.heatmap-grid')!.getBoundingClientRect().left))
  expect(offset).toBeLessThan(1)
  const cell = map.locator('button.heatmap-cell').first()
  await page.keyboard.press('Tab')
  await cell.focus()
  await expect(cell).toHaveCSS('outline-style', 'solid')
  await expect(page.locator('.heatmap-tooltip')).toBeVisible()
  expect(await simulateColorMixFallback(page, ['.heatmap-cell', '.section-heading small'])).toBeGreaterThan(0)
  await expect(cell).toHaveCSS('border-top-width', '1px')
  await expect(cell).toHaveCSS('border-top-style', 'solid')
  await expect(page.locator('.heatmap-tooltip')).toHaveCSS('background-color', /^(?!rgba\(0, 0, 0, 0\)$).+/)
  const levelColors = await map.evaluate((el) => {
    const levels = new Map<string, string>()
    for (const cell of el.querySelectorAll('.heatmap-cell')) {
      const level = [...cell.classList].find(name => /^level-\d$/.test(name))
      if (level) { levels.set(level, getComputedStyle(cell).backgroundColor) }
    }
    return [...levels.values()]
  })
  expect(levelColors.length).toBeGreaterThan(1)
  expect(new Set(levelColors).size).toBe(levelColors.length)
  expect(levelColors).not.toContain('rgba(0, 0, 0, 0)')
  await map.screenshot({ path: testInfo.outputPath('heatmap.png'), animations: 'disabled' })
})

test('年度响应热力图宽屏填满周轨道，窄屏只在图内滚动', async ({ page }) => {
  await page.goto('/response-analysis')
  const chart = page.locator('.response-trend-card')
  await expect(chart.getByRole('heading', { name: '近一年响应趋势' })).toBeVisible()
  await expect(chart.locator('button.heatmap-cell')).toHaveCount(365)
  await expect(chart).toHaveCSS('overflow', 'hidden')

  for (const width of [1920, 1440, 390]) {
    await page.setViewportSize({ width, height: 960 })
    await expect.poll(() => chart.evaluate((el) => {
      const scroll = el.querySelector('.heatmap-scroll')!
      const grid = el.querySelector('.heatmap-grid')!.getBoundingClientRect()
      const month = el.querySelector('.month-labels')!.getBoundingClientRect()
      const aligned = Math.abs(grid.left - month.left) < 1 && Math.abs(grid.right - month.right) < 1
      const overflow = scroll.scrollWidth - scroll.clientWidth
      return {
        aligned,
        rightAligned: Math.abs(scroll.getBoundingClientRect().left + scroll.clientLeft + scroll.clientWidth - grid.right) < 2,
        scrolled: overflow > 1,
        latestVisible: Math.abs(overflow - scroll.scrollLeft) < 2,
      }
    })).toEqual({ aligned: true, rightAligned: true, scrolled: width === 390, latestVisible: true })
  }
})
