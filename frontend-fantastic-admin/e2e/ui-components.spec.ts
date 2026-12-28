import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { examples } from '../src/views/ui-components/catalog'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

async function openGallery(page: Page, theme = 'light') {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(theme => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { colorScheme: theme, enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })), theme)
  await page.goto('/ui-components')
  await expect(page.getByRole('heading', { name: 'UI 组件', exact: true })).toBeVisible()
  await expect.poll(() => page.locator('html').evaluate(element => element.classList.contains('dark'))).toBe(theme === 'dark')
}

test('目录支持搜索、分类、无匹配恢复与重置', async ({ page }) => {
  await openGallery(page)
  await expect(page.getByRole('main')).toHaveCount(1)
  await expect(page.getByRole('main').getByRole('heading', { level: 1 })).toHaveCount(1)
  await expect(page.getByRole('main').getByRole('region', { name: '组件预览' }).locator('article')).toHaveCount(examples.length)
  const preview = page.getByRole('region', { name: '组件预览' })
  const resultStatus = preview.locator(':scope > [role="status"]')
  await expect.poll(() => preview.evaluate((el) => {
    const firstExample = el.querySelector('article')!
    return Math.abs(firstExample.getBoundingClientRect().top - el.getBoundingClientRect().top)
  }), { timeout: 5_000 }).toBeLessThanOrEqual(1)
  await page.getByRole('button', { name: /表单与选择/ }).click()
  await expect(page.getByRole('heading', { name: '输入与筛选', exact: true })).toBeVisible()
  await expect(page.getByRole('region', { name: '组件预览' }).locator('article')).toHaveCount(2)
  await expect(resultStatus).toHaveText('显示 2 组示例')
  await page.getByLabel('查找组件', { exact: true }).fill('ElInput')
  await expect(page.getByRole('region', { name: '组件预览' }).locator('article')).toHaveCount(1)
  await page.getByLabel('查找组件', { exact: true }).fill('不存在的组件')
  await expect(page.getByText('没有匹配的组件，试试其他名称或分类。')).toBeVisible()
  await page.getByRole('button', { name: '显示全部组件' }).click()
  await expect(page.getByRole('region', { name: '组件预览' }).locator('article')).toHaveCount(examples.length)
})

test('按钮间距统一，状态选择器紧凑并共用分段控件', async ({ page }) => {
  await openGallery(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.getByLabel('查找组件', { exact: true }).fill('按钮与操作')
  const group = page.getByRole('radiogroup', { name: '按钮示例状态', exact: true })
  await expect(group).toHaveClass(/el-segmented/)
  await expect(group).toHaveCSS('height', '32px')
  await expect.poll(async () => (await group.boundingBox())!.width).toBeLessThan(200)
  const rows = page.locator('[data-testid="el-button-parity"], [data-testid="el-size-parity"]')
  await expect.poll(() => rows.evaluateAll(elements => elements.every((row) => {
    const gap = Number.parseFloat(getComputedStyle(row).columnGap)
    const rects = [...row.children].map(el => el.getBoundingClientRect())
    return rects.slice(1).every((rect, i) => Math.abs(rect.left - rects[i].right - gap) <= 1)
  }))).toBe(true)
  await group.getByText('禁用', { exact: true }).click()
  await expect(group.getByRole('radio', { name: '禁用' })).toBeChecked()
  await expect(page.getByTestId('role-primary')).toBeDisabled()
  await group.getByRole('radio', { name: '禁用' }).press('ArrowRight')
  await expect(group.getByRole('radio', { name: '加载' })).toBeChecked()
  await expect(page.getByTestId('role-primary')).toBeDisabled()
  await page.getByLabel('查找组件', { exact: true }).fill('加载、空态与错误')
  const feedback = page.getByRole('radiogroup', { name: '内容示例状态' })
  await expect(feedback).toHaveClass(/el-segmented/)
  await feedback.getByText('无数据', { exact: true }).click()
  await expect(page.getByRole('button', { name: '恢复示例' })).toBeVisible()
})

test('真实控件可编辑，禁用和加载按钮不可执行，示例不写业务数据', async ({ page }) => {
  await openGallery(page)
  const writes: string[] = []
  page.on('request', (request) => {
    if (!['GET', 'HEAD', 'OPTIONS'].includes(request.method()) && request.url().includes('/api/')) {
      writes.push(request.method())
    }
  })
  // 展示页保留两组同实现按钮的状态示例，这里按 testid 定位，避免歧义。
  const primary = page.getByTestId('role-primary')
  await primary.click()
  await expect(page.getByText('已触发 1 次示例操作')).toBeVisible()
  const state = page.getByRole('radiogroup', { name: '按钮示例状态', exact: true })
  await state.getByText('禁用', { exact: true }).click()
  await expect(primary).toBeDisabled()
  await state.getByText('加载', { exact: true }).click()
  await expect(primary).toBeDisabled()
  await page.getByRole('button', { name: '重置所有示例' }).click()
  await expect(primary).toBeEnabled()
  await expect(page.getByText('已触发 0 次示例操作')).toBeVisible()
  await page.getByRole('button', { name: /表单与选择/ }).click()
  await page.getByLabel('示例名称', { exact: true }).fill('可编辑示例')
  await expect(page.getByLabel('示例名称', { exact: true })).toHaveValue('可编辑示例')
  const source = page.locator('.example-field').filter({ has: page.getByText('示例来源', { exact: true }) })
  await source.locator('.el-select__wrapper').click()
  await expect(source.getByRole('combobox', { name: '示例来源', exact: true })).toHaveAttribute('aria-expanded', 'true')
  await page.getByRole('option', { name: '归档示例', exact: true }).click()
  await expect(source.locator('.el-select__selected-item:not(.el-select__input-wrapper)')).toHaveText('归档示例')
  const checkbox = page.getByRole('checkbox', { name: '选中此示例', exact: true })
  await expect(checkbox).toBeChecked()
  await checkbox.focus()
  await checkbox.press('Space')
  await expect(checkbox).not.toBeChecked()
  await expect(page.getByRole('slider', { name: /示例进度/ })).toBeVisible()
  await expect(page.getByText('复选框未选中，开关已启用。')).toBeVisible()
  expect(writes).toEqual([])
})

test('组件目录准确索引统一控件，表单对照保留标签、只读及错误说明', async ({ page }) => {
  await openGallery(page)
  const search = page.getByLabel('查找组件', { exact: true })
  await search.fill('ElButton')
  await expect(page.getByRole('heading', { name: '按钮与操作', exact: true })).toBeVisible()
  await search.fill('ElInput')
  const fields = page.locator('article').filter({ has: page.getByRole('heading', { name: '输入与筛选', exact: true }) })
  await expect(fields).toBeVisible()
  const fa = fields.getByLabel('示例名称', { exact: true })
  const el = fields.getByLabel('原生名称', { exact: true })
  await fa.fill('独立输入')
  await el.fill('原生输入')
  await expect(fa).toHaveValue('独立输入')
  await expect(el).toHaveValue('原生输入')
  await expect(fields.getByLabel('只读名称', { exact: true })).toHaveAttribute('readonly', '')
  await expect(fields.getByLabel('原生只读名称', { exact: true })).toHaveAttribute('readonly', '')
  await expect(fields.getByLabel('校验示例', { exact: true })).toHaveAttribute('aria-invalid', 'true')
  await expect(fields.getByLabel('校验示例', { exact: true })).toHaveAccessibleDescription('请输入示例名称')
  await expect(fields.getByText('请输入示例名称', { exact: true })).toHaveCount(2)
  await fields.getByLabel('校验示例', { exact: true }).fill('有效示例')
  await expect(fields.getByLabel('校验示例', { exact: true })).not.toHaveAttribute('aria-invalid', 'true')
  await expect(fields.getByText('请输入示例名称', { exact: true })).toHaveCount(0)
})

test('演示表格可筛选、翻页和触发行操作', async ({ page }) => {
  await openGallery(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.getByRole('button', { name: /数据与组合/ }).click()
  await page.getByLabel('筛选示例', { exact: true }).fill('暗色')
  await page.getByLabel('筛选示例', { exact: true }).press('Enter')
  await expect(page.locator('.el-table__body tr')).toHaveCount(1)
  await expect(page.locator('.el-table')).toContainText('DEMO-003')
  await page.getByRole('button', { name: '查看示例', exact: true }).click()
  await expect(page.getByText('DEMO-003：已触发查看示例')).toBeVisible()
  await expect(page.getByRole('button', { name: '删除示例', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '更多操作', exact: true })).toHaveCount(0)
  await page.setViewportSize({ width: 1024, height: 900 })
  await expect(page.getByRole('button', { name: '查看示例', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '更多操作', exact: true })).toBeVisible()
  await page.setViewportSize({ width: 768, height: 900 })
  await expect(page.getByRole('button', { name: '查看示例', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '更多操作', exact: true }).click()
  await expect(page.getByRole('menuitem', { name: '删除示例', exact: true })).toHaveAttribute('aria-disabled', 'true')
  await page.getByRole('menuitem', { name: '编辑示例', exact: true }).click()
  await expect(page.getByText('DEMO-003：已触发编辑示例')).toBeVisible()
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.getByRole('button', { name: '重置筛选', exact: true }).click()
  await page.locator('.el-pagination .btn-next').click()
  await expect(page.locator('.el-table')).toContainText('DEMO-004')
  await expect(page.locator('.el-table__body tr')).toHaveCount(2)
})

test('失败与空态可恢复，对话框和抽屉可确认与关闭', async ({ page }) => {
  await openGallery(page)
  await page.getByRole('button', { name: /反馈与浮层/ }).click()
  await page.getByText('加载失败', { exact: true }).click()
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByText('示例内容已就绪', { exact: true })).toBeVisible()
  await page.getByText('无数据', { exact: true }).click()
  await page.getByRole('button', { name: '恢复示例', exact: true }).click()
  await expect(page.getByText('示例内容已就绪', { exact: true })).toBeVisible()
  const trigger = page.getByRole('button', { name: '打开对话框', exact: true })
  await trigger.click()
  const modal = page.getByRole('dialog', { name: '对话框示例', exact: true })
  await expect(modal).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(modal).not.toBeVisible()
  await expect(trigger).toBeFocused()
  await page.getByRole('button', { name: '打开抽屉', exact: true }).click()
  const drawer = page.getByRole('dialog', { name: '抽屉示例', exact: true })
  await expect(drawer).toBeVisible()
  await drawer.getByRole('button', { name: '确定', exact: true }).click()
  await expect(drawer).not.toBeVisible()
  await expect(page.getByRole('button', { name: '打开抽屉', exact: true })).toBeFocused()
  await expect(page.getByText('抽屉示例已确认。')).toBeVisible()
})

test('页头尺寸示例：相同内容的业务页头等高，长说明折行后仍完整显示', async ({ page }) => {
  await openGallery(page)
  await page.setViewportSize({ width: 1920, height: 900 })
  await page.getByRole('button', { name: /基础与导航/ }).click()
  await expect(page.getByRole('heading', { name: '页头尺寸', exact: true })).toBeVisible()
  const copiesUseStackedFlow = () => page.locator('.pattern-sample .mrr-page-header').evaluateAll((headers) => {
    return headers.every((header) => {
      const copy = header.querySelector('.mrr-page-header__copy')
      const title = header.querySelector('h1')?.getBoundingClientRect()
      const description = header.querySelector('.mrr-page-header__description')?.getBoundingClientRect()
      return Boolean(copy && getComputedStyle(copy).display === 'block' && title && description && description.top >= title.bottom)
    })
  })
  await expect.poll(copiesUseStackedFlow).toBe(true)
  const heights = () => page.locator('.pattern-sample .mrr-page-header').evaluateAll(nodes => nodes.map(node => node.getBoundingClientRect().height))
  await expect.poll(async () => {
    const [standard, compact] = await heights()
    return Math.abs(compact - standard) <= 1
  }).toBe(true)
  const longDescription = page.getByRole('switch', { name: '使用长说明（检查折行）', exact: true })
  await expect(longDescription).toHaveAttribute('aria-checked', 'false')
  await longDescription.focus()
  await longDescription.press('Space')
  await expect(longDescription).toHaveAttribute('aria-checked', 'true')
  await expect.poll(() => page.locator('.pattern-sample .mrr-page-header__description').evaluateAll(nodes => nodes.every(node => node.scrollWidth <= node.clientWidth + 1))).toBe(true)
})

test('动效示例：刷新期间保留结果并标记忙碌，结束后换成下一页', async ({ page }) => {
  await openGallery(page)
  await page.getByRole('button', { name: /反馈与浮层/ }).click()
  const content = page.locator('.mrr-data-table-panel__content').filter({ has: page.locator('.el-table') }).first()
  await expect(content).toContainText('BATCH-0101')
  await page.getByRole('button', { name: '模拟慢查询', exact: true }).click()
  await expect(content).toHaveAttribute('aria-busy', 'true')
  await expect(content).toContainText('BATCH-0101')
  await expect(content).not.toHaveAttribute('aria-busy', 'true')
  await expect(content).toContainText('BATCH-0105')
  await page.getByRole('button', { name: '清空后首次加载', exact: true }).click()
  await expect(page.locator('.mrr-data-table-panel__content [aria-busy="true"]').first()).toBeVisible()
  await expect(content).toContainText('BATCH-0101')
  await expect(page.locator('.mrr-status-tag--live').first()).toBeVisible()
})

test('组件卡片收窄时，重绘前的画布和使用固有宽度的验证码仍在预览区内', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await openGallery(page)
  const canvases = page.locator('.gallery-preview .mrr-chart__canvas canvas')
  await expect(canvases).toHaveCount(2)
  const pins = page.getByRole('textbox', { name: /^验证码第/ })
  await expect(pins).toHaveCount(6)
  // 同一轮布局中读数，不能等图表防抖或工具样式补齐后才测量。
  const bounds = await page.evaluate(() => {
    const inputs = Array.from(document.querySelectorAll<HTMLInputElement>('input[aria-label^="验证码第"]'))
    const charts = Array.from(document.querySelectorAll<HTMLCanvasElement>('.gallery-preview .mrr-chart__canvas canvas'))
    const original = charts[0].clientWidth
    for (const el of [charts[0], inputs[0]]) {
      el.closest('article')!.style.width = '341px'
    }
    for (const input of inputs) { input.style.width = 'auto' }
    const measure = (items: HTMLElement[]) => {
      const preview = items[0].closest('.gallery-preview')!
      const right = preview.getBoundingClientRect().right
      return {
        overflow: Math.max(preview.scrollWidth - preview.clientWidth, ...items.map(el => el.getBoundingClientRect().right - right)),
        smallest: Math.min(...items.map(el => el.clientWidth)),
      }
    }
    return { original, charts: measure(charts), pins: measure(inputs) }
  })
  expect(bounds.original).toBeGreaterThan(341)
  expect.soft(bounds.charts.overflow).toBeLessThanOrEqual(1)
  expect.soft(bounds.pins.overflow).toBeLessThanOrEqual(1)
  expect(bounds.charts.smallest).toBeGreaterThan(200)
  expect(bounds.pins.smallest).toBeGreaterThan(24)
  await expect.poll(() => canvases.evaluateAll(items => items.every(el =>
    Math.abs(Number.parseFloat((el as HTMLCanvasElement).style.width) - el.closest('.mrr-chart__canvas')!.clientWidth) < 1))).toBe(true)
})

for (const theme of ['light', 'dark'] as const) {
  test(`${theme} 主题目录、字段与浮层在宽窄屏可用`, async ({ page }) => {
    await openGallery(page, theme)
    const trace = page.getByRole('textbox', { name: '演示追踪编号' })
    const compact = page.getByRole('button', { name: '触发紧凑示例操作' })
    await expect(trace).toHaveJSProperty('readOnly', true)
    for (const width of [1920, 1440, 1366, 768, 375]) {
      await page.setViewportSize({ width, height: 900 })
      const bounds = await trace.evaluate(el => el.closest('.el-input__wrapper')!.getBoundingClientRect().toJSON())
      const button = await compact.evaluate(el => el.getBoundingClientRect().toJSON())
      expect(button.right).toBeLessThanOrEqual(bounds.right)
      expect(Math.abs(button.top + button.height / 2 - bounds.top - bounds.height / 2)).toBeLessThanOrEqual(1)
      await expect(page.getByRole('heading', { name: 'UI 组件', exact: true })).toBeVisible()
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    }
    await page.getByRole('button', { name: /反馈与浮层/ }).click()
    await page.getByRole('button', { name: '打开对话框', exact: true }).click()
    const modal = page.getByRole('dialog', { name: '对话框示例', exact: true })
    await expect.poll(async () => (await modal.boundingBox())?.x ?? -1).toBeGreaterThanOrEqual(0)
    await expect.poll(() => modal.evaluate(element => element.getBoundingClientRect().right <= innerWidth)).toBe(true)
    await page.keyboard.press('Escape')
    await expect(modal).not.toBeVisible()
    await page.getByRole('button', { name: '打开抽屉', exact: true }).click()
    const drawer = page.getByRole('dialog', { name: '抽屉示例', exact: true })
    await expect(drawer).toBeVisible()
    await expect.poll(async () => (await drawer.boundingBox())?.x ?? -1).toBeGreaterThanOrEqual(0)
    await expect.poll(() => drawer.evaluate(element => element.getBoundingClientRect().right <= innerWidth)).toBe(true)
  })
}

test('未登录访问仍进入既有登录流程', async ({ browser, baseURL }) => {
  // 手动创建的上下文不会继承 use.baseURL，这里显式传入，避免把端口写死在某台机器上。
  const context = await browser.newContext({ storageState: { cookies: [], origins: [] }, baseURL })
  try {
    const page = await context.newPage()
    await page.goto('/ui-components')
    await expect(page).toHaveURL(/\/login\?/)
    await expect(page.getByRole('heading', { name: 'UI 组件', exact: true })).not.toBeVisible()
  }
  finally {
    await context.close()
  }
})

test('专用滚动区域随内容增减更新遮罩，保留原生水平滚动与验证码部分输入', async ({ page }) => {
  await openGallery(page)
  await page.getByLabel('查找组件', { exact: true }).fill('专用交互')
  const scroll = page.getByTestId('special-scroll')
  await expect(scroll).toHaveAttribute('data-mask-start', 'false')
  await expect(scroll).toHaveAttribute('data-mask-end', 'false')
  await page.getByRole('button', { name: '增加滚动内容' }).click()
  await expect(scroll).toHaveAttribute('data-mask-end', 'true')
  const viewport = scroll.locator('.scroll-area-viewport')
  await viewport.hover()
  await page.mouse.wheel(0, 200)
  await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBeGreaterThan(0)
  await expect(scroll).toHaveAttribute('data-mask-start', 'true')
  await page.getByRole('button', { name: '回到起点' }).click()
  await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBe(0)
  // A single wheel event must not be processed by both viewport and Reka root.
  const mapped = await viewport.evaluate((el) => {
    const event = new WheelEvent('wheel', { deltaY: 120, bubbles: true, cancelable: true })
    el.dispatchEvent(event)
    return { offset: el.scrollLeft, consumed: event.defaultPrevented }
  })
  expect(mapped).toEqual({ offset: 120, consumed: true })
  await viewport.hover()
  await page.mouse.wheel(100, 0)
  await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBeGreaterThan(120)
  await page.getByRole('button', { name: '回到起点' }).click()
  await expect.poll(() => viewport.evaluate(el => el.scrollLeft)).toBe(0)
  const boundaryConsumed = await viewport.evaluate((el) => {
    const event = new WheelEvent('wheel', { deltaY: -120, bubbles: true, cancelable: true })
    el.dispatchEvent(event)
    return event.defaultPrevented
  })
  expect(boundaryConsumed).toBe(false)
  await page.getByRole('button', { name: '缩减滚动内容' }).click()
  await expect(scroll).toHaveAttribute('data-mask-end', 'false')
  const first = page.getByRole('textbox', { name: '验证码第 1 位' })
  const last = page.getByRole('textbox', { name: '验证码第 6 位' })
  await expect(first).toHaveValue('1')
  await expect(last).toHaveValue('6')
  await last.focus()
  await last.press('Backspace')
  await expect(page.getByText(/当前已输入 5 位/)).toBeVisible()
  await last.fill('9')
  await expect(page.getByText(/当前已输入 6 位/)).toBeVisible()
  await page.getByRole('button', { name: '清空验证码' }).click()
  await expect(first).toHaveValue('')
  await expect(last).toHaveValue('')
  await page.getByRole('button', { name: '填入合成验证码' }).click()
  await expect(first).toHaveValue('0')
  await expect(last).toHaveValue('5')
  const compact = page.getByRole('button', { name: '触发紧凑示例操作' })
  await page.getByRole('textbox', { name: '演示追踪编号' }).press('Tab')
  await expect(compact).toBeFocused()
  await compact.press('Enter')
  await expect(page.getByText(/已触发紧凑操作 1 次/)).toBeVisible()
})

test('展厅游标示例仅展示实际批次，查询与重置回到首批', async ({ page }) => {
  await openGallery(page)
  await page.getByRole('button', { name: /数据与组合/ }).click()
  const cursor = page.getByRole('switch', { name: '游标分页示例' })
  await cursor.focus()
  await cursor.press('Space')
  await expect(cursor).toHaveAttribute('aria-checked', 'true')
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toHaveText('本批 3 项 · 总数未知')
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('2')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toHaveText('本批 2 项 · 总数未知')
  await expect(page.getByRole('button', { name: '下一页', exact: true })).toBeDisabled()
  await page.getByLabel('筛选示例', { exact: true }).fill('暗色')
  await page.getByLabel('筛选示例', { exact: true }).press('Enter')
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toHaveText('本批 1 项 · 总数未知')
  await page.getByRole('button', { name: '重置筛选', exact: true }).click()
  await expect(page.locator('.mrr-cursor-pagination .el-pager .is-active')).toHaveText('1')
  await expect(page.locator('.mrr-cursor-pagination__summary')).toHaveText('本批 3 项 · 总数未知')
})

test('返回顶部在隐藏计时后仍可通过键盘聚焦与触发', async ({ page }) => {
  await openGallery(page)
  await page.evaluate(() => document.documentElement.scrollTo({ top: 800, behavior: 'instant' }))
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollTop)).toBeGreaterThanOrEqual(200)
  const back = page.getByRole('button', { name: '回到顶部', exact: true })
  await expect(back).toBeVisible()
  await expect.poll(() => back.evaluate(el => el.getBoundingClientRect().left >= document.documentElement.getBoundingClientRect().right - 1), { timeout: 6000 }).toBe(true)
  await back.focus()
  await expect(back).toBeFocused()
  await expect.poll(() => back.evaluate((el) => {
    const glyph = el.querySelector('svg, i')!
    const button = el.getBoundingClientRect()
    const icon = glyph.getBoundingClientRect()
    return icon.width <= 16.5 && icon.height <= 16.5 && button.width - icon.width >= 10
  })).toBe(true)
  await expect.poll(() => back.evaluate(el => el.getBoundingClientRect().right <= window.innerWidth)).toBe(true)
  await back.press('Enter')
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollTop)).toBe(0)
  await expect(back).toHaveCount(0)
})
