import type { Locator, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors, waitForSelectExit } from './helpers/resize-errors'
import { expectSegmentLabels, settleGeometry } from './helpers/settled-geometry'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      layout: { enableMobileAdaptation: true },
      app: { enableMotion: false },
    }))
  })
})

async function checkCaption(page: Page, name: string, text = name, role: 'textbox' | 'combobox' = 'combobox') {
  const field = page.getByRole(role, { name, exact: true })
  await expect(field).toBeEnabled()
  const label = page.locator('label:visible').and(page.getByText(text, { exact: true }))
  await expect(label).toBeVisible({ timeout: 3000 })
  await expect(label).toHaveAttribute('for', /.+/)
  await expect(field).toHaveAttribute('id', (await label.getAttribute('for'))!)
  await label.click()
  await expect(field).toBeFocused()
  if (role === 'combobox') { await field.press('Escape') }
}

async function checkWidths(page: Page, anchor: Locator) {
  // 选项收起后直接调整视口，覆盖浮层尚在退出时的尺寸通知。
  const bar = page.locator('.mrr-filter-bar').filter({ has: anchor })
  for (const width of [1440, 768, 375, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
    await settleGeometry(bar)
    await expect(anchor).toBeVisible()
    const clipped = await bar.evaluate(el => Array.from(el.querySelectorAll('.mrr-filter-field > label,.el-select__selected-item:has(span),.el-input__inner'))
      .filter(field => field.clientWidth > 0 && field.scrollWidth > field.clientWidth + 1)
      .map(field => field.className))
    expect(clipped, `${width}px 下选项、标签及合成编号应可辨认`).toEqual([])
  }
}

test('普查类型名称完整，极窄屏可以用键盘来回切换普查范围', async ({ page }) => {
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const kinds = page.getByRole('radiogroup', { name: '普查类型' })
  const shelf = kinds.getByRole('radio', { name: '上架号普查' })
  const scan = kinds.getByRole('radio', { name: '影像普查' })
  await expect(shelf).toBeChecked()
  for (const width of [1440, 1100, 760, 390, 375, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
    await settleGeometry(kinds)
    await expectSegmentLabels(kinds, width, ['上架号普查', '影像普查'])
  }
  await shelf.press('ArrowRight')
  await expect(scan).toBeChecked()
  await expect(page.getByRole('combobox', { name: '影像候选状态' })).toBeEnabled()
  await scan.press('ArrowLeft')
  await expect(shelf).toBeChecked()
  await expect(page.getByRole('combobox', { name: '矩阵状态筛选' })).toBeEnabled()
})

test('历史普查的矩阵状态、关联状态和候选状态可区分并定位', async ({ page }) => {
  const resizeErrors = await trackResizeErrors(page)
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  // 同一 Mock 服务可能已有别的用例创建的新任务。明确选取这组六个合成观测。
  const baseline = page.getByRole('row').filter({ has: page.getByRole('cell', { name: '100001 – 100006', exact: true }) })
  await baseline.getByRole('button', { name: '查看', exact: true }).click()
  await expect(page.getByRole('heading', { name: '任务 #1', exact: true })).toBeVisible()
  await expect(page.getByText('本页 6 条观测', { exact: true })).toBeVisible()
  const matrix = page.getByRole('combobox', { name: '矩阵状态筛选' })
  await matrix.press('Enter')
  await page.getByRole('option', { name: '待核实断号', exact: true }).click()
  await expect(page.getByText('本页 1 条观测', { exact: true })).toBeVisible()
  await checkCaption(page, '矩阵状态筛选', '矩阵状态')
  await matrix.press('Enter')
  await page.getByRole('option', { name: '已分配但主档未发现', exact: true }).click()
  await expect(page.locator('.el-select').filter({ has: matrix })).toContainText('已分配但主档未发现')
  await checkWidths(page, matrix)
  await page.getByText('影像普查', { exact: true }).click()
  const link = page.getByRole('combobox', { name: '影像关联状态' })
  const candidate = page.getByRole('combobox', { name: '影像候选状态' })
  await expect(link).toBeEnabled()
  await expect(candidate).toBeEnabled()
  await expect(page.locator('.el-select').filter({ has: link })).toContainText('全部关联状态')
  await expect(page.locator('.el-select').filter({ has: candidate })).toContainText('全部候选状态')
  await link.press('Enter')
  await page.getByRole('option', { name: '错误关联', exact: true }).click()
  await expect(page.getByText('本页 1 条观测', { exact: true })).toBeVisible()
  await checkCaption(page, '影像关联状态')
  await checkCaption(page, '影像候选状态')
  await candidate.press('Enter')
  await page.getByRole('option', { name: '未发现主档候选', exact: true }).click()
  await expect(page.getByText('本页 0 条观测', { exact: true })).toBeVisible()
  await checkWidths(page, link)
  expect(resizeErrors).toEqual([])
})

test('异常样本填值后仍有三个可点击的字段标签', async ({ page }) => {
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '检查与异常', exact: true }).click()
  const field = page.getByRole('textbox', { name: '异常关键字筛选' })
  await field.fill('demo')
  await checkCaption(page, '异常级别筛选', '异常级别')
  await checkCaption(page, '异常规则筛选', '异常规则')
  await checkCaption(page, '异常关键字筛选', '异常关键字', 'textbox')
  await checkWidths(page, field)
  await expect(field).toHaveValue('demo')
  await page.getByRole('button', { name: '重置异常样本筛选' }).click()
  await expect(field).toHaveValue('')
})

test('病案迁移历史可以从标签定位，回车查询和重置保留原参数语义', async ({ page }) => {
  await page.goto('/oss-migration')
  // 避免定时刷新误命中下面的提交和重置请求。
  const refresh = page.getByRole('switch', { name: '自动刷新迁移状态' })
  await expect(refresh).toBeChecked()
  await page.locator('.el-switch').filter({ has: refresh }).click()
  await expect(refresh).not.toBeChecked()
  await expect(page.getByText('完整迁移记录', { exact: true })).toBeVisible()
  const code = page.getByRole('textbox', { name: '上架号或病案号', exact: true })
  await code.fill('00012345')
  await page.getByRole('combobox', { name: '病案迁移状态', exact: true }).press('Enter')
  await page.getByRole('option', { name: '已完成', exact: true }).click()
  await checkCaption(page, '病案迁移状态')
  await checkCaption(page, '上架号或病案号', '上架号或病案号', 'textbox')
  await checkWidths(page, code)
  const form = page.locator('form').filter({ has: code })
  const history = () => page.waitForRequest(req => new URL(req.url()).pathname.endsWith('/api/v1/oss/migration/archives'))
  const [query] = await Promise.all([history(), code.press('Enter')])
  expect(Object.fromEntries(new URL(query.url()).searchParams)).toMatchObject({ page: '1', code: '00012345', status: 'completed' })
  const [reset] = await Promise.all([history(), form.getByRole('button', { name: '重置', exact: true }).click()])
  expect(new URL(reset.url()).searchParams.has('code')).toBe(false)
  expect(new URL(reset.url()).searchParams.has('status')).toBe(false)
  await expect(code).toHaveValue('')
})

for (const width of [1280, 390, 320]) {
  test(`检查时间在按下与松开之间到达时，${width}px 工作台页签不移动也不丢点击`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    let release!: () => void
    const ready = new Promise<void>((resolve) => { release = resolve })
    // 概览和检查摘要均可能提供批次。让两条正常的 Mock 响应都在按下后抵达。
    await page.route(/\/api\/v1\/system\/(?:data-relations\/overview|data-quality\/summary)$/, async (route) => {
      await ready
      await route.continue()
    })
    const tab = page.getByRole('tab', { name: '检查与异常', exact: true })
    let before: number
    try {
      await page.goto('/data-relations')
      await expect(page.locator('.app-loading:visible').first()).toBeVisible()
      await tab.scrollIntoViewIfNeeded()
      await settleGeometry(tab)
      await tab.hover()
      before = await tab.evaluate(node => node.getBoundingClientRect().top)
      await page.mouse.down()
    }
    finally {
      release()
    }
    try {
      await expect(page.locator('.quality-snapshot-time')).toHaveText(/规则检查\s*·\s*\d{4}/)
      await settleGeometry(tab)
      const after = await tab.evaluate(node => node.getBoundingClientRect().top)
      expect.soft(Math.abs(after - before)).toBeLessThanOrEqual(1)
    }
    finally {
      await page.mouse.up()
    }
    await expect(tab).toHaveAttribute('aria-selected', 'true', { timeout: 3000 })
    await expect(page.getByRole('textbox', { name: '异常关键字筛选' })).toBeVisible()
  })
}

test('普查筛选关闭后的首帧已释放布局，立即变宽再打开仍可操作', async ({ page }) => {
  const errors = await trackResizeErrors(page)
  await page.setViewportSize({ width: 375, height: 800 })
  await page.goto('/data-relations')
  await page.getByRole('tab', { name: '历史普查', exact: true }).click()
  const field = page.getByRole('combobox', { name: '矩阵状态筛选' })
  await field.press('Enter')
  await expect(page.getByRole('option', { name: '待核实断号', exact: true })).toBeVisible()
  await expect(field).toHaveAttribute('aria-expanded', 'true')

  // 退出时即使缩放到零，弹层仍可能参加布局。按真实收起信号取首帧，避免任意延时掩盖竞态。
  const close = await field.evaluateHandle((input) => {
    const panel = document.getElementById(input.getAttribute('aria-controls') ?? '')
    if (!panel?.getClientRects().length) { throw new Error('下拉选项尚未打开') }
    const state = { boxes: -1 }
    const observer = new MutationObserver(() => {
      if (input.getAttribute('aria-expanded') !== 'false') { return }
      observer.disconnect()
      requestAnimationFrame(() => { state.boxes = panel.getClientRects().length })
    })
    observer.observe(input, { attributes: true, attributeFilter: ['aria-expanded'] })
    return state
  })
  try {
    await field.press('Escape')
    await page.setViewportSize({ width: 1440, height: 900 })
    await expect(field).toHaveAttribute('aria-expanded', 'false')
    await expect.poll(() => close.evaluate(state => state.boxes)).not.toBe(-1)
    expect(await close.evaluate(state => state.boxes)).toBe(0)
  }
  finally {
    await close.dispose()
  }

  await expect(field).toBeFocused()
  await field.press('Enter')
  await page.getByRole('option', { name: '待核实断号', exact: true }).click()
  await expect(page.locator('.el-select').filter({ has: field })).toContainText('待核实断号')
  await waitForSelectExit(page)
  expect(errors).toEqual([])
})
