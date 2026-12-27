import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors } from './helpers/resize-errors'
import { expectInputHints, settleGeometry } from './helpers/settled-geometry'
import { openScenario } from './helpers/ui-matrix-scenarios'
import { selectCases, uiPages } from './helpers/ui-page-catalog'

test.beforeEach(async ({ page }) => { await isolateLocalVisualSettings(page) })

async function prepare(page: Page, width: number) {
  await page.setViewportSize({ width, height: 900 })
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme: 'light', radius: 0.75 },
      layout: { enableMobileAdaptation: true },
    }))
  })
}

async function expectNoOverflow(page: Page, selector: string) {
  await expect(page.locator(selector).first()).toBeVisible()
  await expect.poll(() => page.locator(selector).evaluateAll(elements => elements
    .filter(element => element.getBoundingClientRect().width > 0 && element.scrollWidth > element.clientWidth + 1)
    .map(element => ({ class: element.className, width: element.clientWidth, scroll: element.scrollWidth }))), { timeout: 3000 }).toEqual([])
}

async function expectControlsInside(page: Page, selector: string, container = '.main') {
  await expect.poll(() => page.locator(selector).evaluateAll((elements, container) => elements.flatMap((element) => {
    if (element.closest('.el-table, .el-popper')) {
      return []
    }
    const rect = element.getBoundingClientRect()
    const parent = element.closest(container)?.getBoundingClientRect()
    return rect.width > 0 && parent && (rect.left < parent.left - 1 || rect.right > parent.right + 1)
      ? [{ class: element.className, left: rect.left, right: rect.right, parent: { left: parent.left, right: parent.right } }]
      : []
  }), container), { timeout: 3000 }).toEqual([])
}

for (const path of ['/logs', '/patients', '/records', '/data-exchange', '/statistics-detail', '/auth-test']) {
  test(`${path} 窄屏控件与分页不被工作区裁切`, async ({ page }) => {
    await prepare(page, 375)
    await page.goto(path)
    const pageHeader = page.locator('.page-header, .mrr-page-header').first()
    await expect(pageHeader).toBeVisible()
    await expectControlsInside(page, '.el-input, .el-select, .el-date-editor, .el-input-number, .page-header .el-button, .mrr-page-header .el-button')
    if (await page.locator('.el-pagination').count()) {
      await expectNoOverflow(page, '.el-pagination')
      await expectControlsInside(page, '.el-pagination')
    }
  })
}

test('记录分页各控件保持可见间距并垂直对齐', async ({ page }) => {
  await prepare(page, 1366)
  await page.goto('/records')
  const pager = page.locator('.mrr-cursor-pagination')
  await expect(pager).toBeVisible()
  const boxes = await pager.locator(':scope > .btn-prev, :scope > .el-pager, :scope > .btn-next, :scope > .el-pagination__jump, :scope > .el-pagination__sizes').evaluateAll(elements => elements.map((element) => {
    const rect = element.getBoundingClientRect()
    return { left: rect.left, right: rect.right, middle: rect.top + rect.height / 2 }
  }))
  for (let index = 1; index < boxes.length; index++) {
    // 当前原生分页沿用公共 4px 紧凑间距。
    expect(boxes[index].left - boxes[index - 1].right).toBeGreaterThanOrEqual(4)
    expect(Math.abs(boxes[index].middle - boxes[index - 1].middle)).toBeLessThanOrEqual(1)
  }
})

for (const section of ['archive', 'security', 'ocr', 'department', 'external-links', 'appearance']) {
  test(`设置 ${section} 在双侧栏和窄屏下控件不溢出`, async ({ page }) => {
    const errors = await trackResizeErrors(page)
    test.setTimeout(90_000)
    await prepare(page, 1024)
    await page.goto(`/settings?section=${section}`)
    await expect(page.locator('.settings-content')).toBeVisible()
    if (section === 'department') {
      await page.getByRole('button', { name: '添加科室配色', exact: true }).click()
      await expect(page.locator('.theme-editor-row')).toBeVisible()
    }
    for (const width of [1024, 1366, 375]) {
      await page.setViewportSize({ width, height: 900 })
      await expectNoOverflow(page, '.settings-content')
      await expectControlsInside(page, '.settings-content .el-input, .settings-content .el-input-number, .settings-content .el-select, .settings-content .el-button', '.settings-content')
      if (['archive', 'security', 'ocr'].includes(section)) {
        await expectNoOverflow(page, '.control-grid .el-form-item__content')
      }
      if (section === 'department') {
        await expect(page.locator('.color-field__label').filter({ hasText: '档案袋主色' })).toBeVisible()
        await expect(page.locator('.color-field__label').filter({ hasText: '顶部色条' })).toBeVisible()
      }
      if (width === 375 && ['department', 'appearance'].includes(section)) {
        const copy = page.locator(section === 'department' ? '.department-theme-header > div:first-child' : '.config-summary > div:first-child')
        await expect.poll(async () => (await copy.boundingBox())!.height).toBeLessThan(120)
      }
      if (section === 'appearance') {
        for (const header of await page.locator('.el-collapse-item__header').all()) {
          await header.click()
          await expectNoOverflow(page, '.config-summary, .setting-item')
        }
      }
    }
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    expect(errors).toEqual([])
  })
}

test('表格数字输入完整容纳于单元格', async ({ page }) => {
  await prepare(page, 1366)
  await page.goto('/settings?section=ocr')
  await page.getByRole('button', { name: '添加分类规则', exact: true }).click()
  const weights = page.locator('.classification-rules .el-table .el-input-number')
  await expect(weights.first()).toBeAttached()
  const widths = await weights.evaluateAll(elements => elements.map(element => ({
    control: element.getBoundingClientRect().width,
    cell: element.closest('.cell')!.clientWidth,
  })))
  for (const width of widths) {
    expect(width.control).toBeLessThanOrEqual(width.cell)
  }
})

for (const path of ['/logs', '/statistics-detail']) {
  test(`${path} 窄屏日期范围弹出层可完整选择日期`, async ({ page }) => {
    await prepare(page, 375)
    await page.goto(path)
    // 统计明细把归档日期收进了高级筛选（§4.3），展开后日期控件才可见。
    if (path === '/statistics-detail') { await page.getByRole('button', { name: /高级筛选/ }).click() }
    const editor = page.locator('.el-date-editor').first()
    await editor.click()
    const popup = page.locator('.el-picker__popper:visible')
    await expect(popup).toBeVisible()
    await expect.poll(() => popup.evaluate((element) => {
      const rect = element.getBoundingClientRect()
      return rect.left >= -1 && rect.right <= innerWidth + 1 && rect.top >= -1 && rect.bottom <= innerHeight + 1
    }), { timeout: 3000 }).toBe(true)
    await expectNoOverflow(page, '.el-date-range-picker')
    const start = popup.locator('.is-left td.available:not(.prev-month):not(.next-month)').nth(3)
    const end = popup.locator('.is-right td.available:not(.prev-month):not(.next-month)').nth(7)
    await start.click()
    await end.click()
    if (path === '/logs') {
      await popup.getByRole('button', { name: '确定', exact: true }).click()
    }
    await expect(popup).toBeHidden()
    for (const input of await editor.locator('.el-range-input').all()) {
      await expect(input).not.toHaveValue('')
    }
  })
}

for (const viewport of [{ width: 375, height: 480 }, { width: 320, height: 550 }, { width: 844, height: 390 }]) {
  test(`${viewport.width}×${viewport.height} 日期时间嵌套面板可见且能确认`, async ({ page }) => {
    await prepare(page, viewport.width)
    await page.setViewportSize(viewport)
    await page.goto('/logs')
    const editor = page.locator('.el-date-editor')
    await editor.click()
    const popup = page.locator('.el-picker__popper:visible')
    await expect(popup).toBeInViewport({ ratio: 0.99, timeout: 3000 })
    await popup.locator('.is-left td.available:not(.prev-month):not(.next-month)').nth(3).click()
    await popup.locator('.is-right td.available:not(.prev-month):not(.next-month)').nth(7).click()
    for (const [index, time] of ['09:15:07', '13:45:30'].entries()) {
      const field = popup.locator('.el-date-range-picker__editors-wrap').nth(index).locator('input').nth(1)
      await field.click()
      const timePanel = popup.locator('.el-time-panel:visible')
      await expect(timePanel).toBeVisible()
      await expect.poll(() => timePanel.evaluate((element) => {
        const rect = element.getBoundingClientRect()
        const parent = element.closest('.el-date-range-picker')!.getBoundingClientRect()
        return rect.left >= parent.left - 1 && rect.right <= parent.right + 1
          && rect.top >= Math.max(-1, parent.top - 1) && rect.bottom <= Math.min(innerHeight + 1, parent.bottom + 1)
      }), { timeout: 3000, message: `${index ? '结束' : '开始'}时间选择器应在日期面板内` }).toBe(true)
      const confirm = timePanel.getByRole('button', { name: '确定', exact: true })
      await expect(confirm).toBeInViewport({ ratio: 0.99 })
      await field.fill(time)
      await confirm.click()
      await expect(timePanel).toBeHidden()
    }
    await popup.locator('.el-picker-panel__footer').getByRole('button', { name: '确定', exact: true }).click()
    await expect(popup).toBeHidden()
    await expect(editor.locator('.el-range-input').first()).toHaveValue(/09:15:07/)
    await expect(editor.locator('.el-range-input').nth(1)).toHaveValue(/13:45:30/)
  })
}

test('320px 改密标题和新密码提示完整可读', async ({ page }) => {
  await prepare(page, 320)
  const [item] = selectCases(uiPages, 'password')
  await openScenario(page, item, false)
  const title = page.getByRole('heading', { name: '首次登录，请设置新密码', exact: true })
  const field = page.getByPlaceholder('至少 6 位，建议使用更长的易记口令', { exact: true })
  await expect(title).toBeVisible()
  await expect(field).toBeVisible()
  await settleGeometry(page.locator('main'))
  const lines = await title.evaluate(el => Math.round(el.getBoundingClientRect().height / Number.parseFloat(getComputedStyle(el).lineHeight)))
  expect.soft(lines).toBe(1)
  await expect(field).toHaveValue('')
  await expectInputHints(field, 320)
})

test('组件目录在极窄屏保留分类全名和数量，切换后仍可读', async ({ page }) => {
  await prepare(page, 320)
  await page.goto('/ui-components')
  const directory = page.getByRole('navigation', { name: '组件分类' })
  const labels = directory.locator('.mrr-directory-nav-label')
  await expect(labels).toHaveText(['全部组件', '基础与导航', '表单与选择', '数据与组合', '反馈与浮层', '设计令牌'])
  await expect(directory.locator('.mrr-directory-nav-count')).toHaveText(['15', '4', '2', '4', '4', '1'])
  const check = async () => {
    await settleGeometry(directory)
    const clipped = await labels.evaluateAll(items => items.filter((item) => {
      const range = document.createRange()
      range.selectNodeContents(item)
      return range.getBoundingClientRect().width > item.getBoundingClientRect().width
    }).map(item => item.textContent))
    expect.soft(clipped).toEqual([])
  }
  await check()
  const forms = directory.getByRole('button', { name: /表单与选择/ })
  await forms.press('Enter')
  await expect(forms).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByRole('region', { name: '组件预览' }).locator('article')).toHaveCount(2)
  await check()
})

for (const [path, hint] of [
  ['/nginx-browser', '输入目录路径'],
  ['/settings?section=ocr', '测试影像 ID'],
]) {
  test(`${path} 320px 下${hint}提示可读且操作未出界`, async ({ page }) => {
    await prepare(page, 320)
    await page.goto(path)
    const field = page.getByPlaceholder(hint, { exact: true })
    await expect(field).toBeVisible()
    await expect(field).toHaveValue('')
    const group = page.locator('.location-bar,.rule-toolbar').filter({ has: field })
    await settleGeometry(group)
    await expectInputHints(field, 320)
    const rects = await group.locator('button:visible,input:visible').evaluateAll(nodes => nodes.map(el => el.getBoundingClientRect()))
    expect(rects.length).toBeGreaterThanOrEqual(2)
    for (const rect of rects) {
      expect(rect.left).toBeGreaterThanOrEqual(0)
      expect(rect.right).toBeLessThanOrEqual(320)
    }
  })
}
