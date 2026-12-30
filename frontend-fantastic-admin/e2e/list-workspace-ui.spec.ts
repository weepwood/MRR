import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { expectSegmentLabels, settleGeometry } from './helpers/settled-geometry'
import { prepareVisualPage } from './helpers/ui-page-review'

const patient = { id: 92001, editVersion: 'a'.repeat(64), bah: '00004217', name: '合成患者甲', department: '示例科室', bingqu: '示例病区', chuangwei: 'A-08', ruyuan: '2026-01-08', admissiontime: '2026-01-08 08:30:00' }
const record = { id: 92002, editVersion: 'b'.repeat(64), bah: '00004217', sjh: '00000608', boxNo: 'BOX-DEMO-01', expectedBoxNo: 'BOX-DEMO-02', status: 'MISPLACED', remark: '合成记录：核对实际箱号', updatedAt: '2026-01-08T09:15:00' }
const group = { boxNo: 'BOX-DEMO-01', recordCount: 1, abnormalCount: 1, updatedAt: '2026-01-08T09:15:00' }
async function mockLists(page: Page) {
  await page.route(/\/api\/v1\/(patients|archive-box-records)(?:\/|\?|$)/, async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.includes('/archive-box-records/batch-lookup')) { return route.fallback() }
    const patientQuery = url.pathname.endsWith('/patients/query')
    if (route.request().method() !== (patientQuery ? 'POST' : 'GET')) {
      await route.abort()
      return
    }
    const detail = url.pathname.split('/').at(-1)
    let data: unknown
    if (patientQuery) {
      expect(url.search).toBe('')
      const empty = route.request().postDataJSON()?.keyword === 'NO-MATCH'
      data = { list: empty ? [] : [patient], total: empty ? 0 : 21 }
    }
    else if (url.pathname.endsWith('/patients/analytics/summary')) {
      data = { totalRecords: 21, totalArchives: 20, yearArchives: 12, missingIdCardRecords: 1, confirmedMultiRecordGroups: 1, suspectedMultiRecordGroups: 1 }
    }
    else if (detail === 'missing-idcard') {
      data = { list: [patient], total: 1 }
    }
    else if (detail === 'multi-record-groups') {
      const confirmed = { matchType: 'IDCARD', confidence: 'HIGH', patientName: '合成患者甲', archiveCount: 2, archiveNumbers: ['00004217', '00004218'] }
      const suspected = { matchType: 'NAME_ONLY', confidence: 'LOW', patientName: '合成患者乙', archiveCount: 2, archiveNumbers: ['00004219', '00004220'] }
      const list = url.searchParams.get('includeSuspected') === 'false' ? [confirmed] : [confirmed, suspected]
      data = { list, total: list.length }
    }
    else if (detail === 'summary') {
      data = { totalRecords: 12, totalBoxes: 5, missingCount: 1, abnormalCount: 2 }
    }
    else if (detail === 'boxes') {
      data = { list: [group], total: 1 }
    }
    else {
      data = { list: [record], total: 1 }
    }
    await route.fulfill({ json: { code: 200, data } })
  })
}

test.beforeEach(async ({ page }) => {
  await mockLists(page)
})

test('患者筛选只作用于患者列表，保留 Enter、重置和病案号', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false },
    layout: { enableMobileAdaptation: true },
  })))
  const details: string[] = []
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname
    if (/\/patients\/analytics\/(?:missing-idcard|multi-record-groups)$/.test(path)) {
      details.push(path.split('/').at(-1)!)
    }
  })
  await page.goto('/patients')
  await expect(page.getByRole('heading', { name: '患者管理', level: 1 })).toBeVisible()
  // 视图切换位于页头右上角；页头不再提供刷新与数据导入导出按钮。
  const detailSwitch = page.getByRole('radiogroup', { name: '患者分析视图' })
  await expect(detailSwitch).toHaveCount(1)
  expect(await detailSwitch.evaluate(el => Boolean(el.closest('.mrr-page-header')))).toBe(true)
  await expect(page.getByRole('button', { name: '刷新', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: /数据导入导出/ })).toHaveCount(0)
  await expect.poll(() => page.locator('.detail-pane:visible').first().evaluate(el => getComputedStyle(el).animationName)).toBe('mrr-segmented-pane-enter')
  const filter = page.getByRole('textbox', { name: '关键词', exact: true })
  // DESIGN.md: ordinary keyword fields use an accessible name and placeholder, not an inline label.
  await filter.click()
  await expect(filter).toBeFocused()
  await expect(page.getByRole('link', { name: '00004217', exact: true })).toHaveAttribute('href', /bah=00004217/)
  await filter.fill('NO-MATCH')
  const result = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/api/v1/patients/query')
    && response.request().method() === 'POST' && response.request().postDataJSON()?.keyword === 'NO-MATCH')
  await filter.press('Enter')
  await result
  await expect(page.getByText('没有符合查询条件的患者记录')).toBeVisible()
  await expect(page.getByRole('region', { name: '患者表格' }).locator('.el-pagination')).toHaveCount(0)
  await expect(detailSwitch).toContainText('多病案号分组（2）')
  expect(details).toEqual([])
  await page.locator('.detail-view-switch').getByText(/身份证为空记录/).click()
  await expect(detailSwitch.getByRole('radio', { name: /身份证为空记录/ })).toBeChecked()
  await expect(filter).toBeHidden()
  await expect(page.getByRole('cell', { name: '00004217', exact: true })).toBeVisible()
  expect(details).toEqual(['missing-idcard'])
  await page.locator('.detail-view-switch').getByText(/多病案号分组/).click()
  await expect(filter).toBeHidden()
  await expect(page.getByText('仅姓名相同', { exact: true })).toBeVisible()
  expect(details).toEqual(['missing-idcard', 'multi-record-groups'])
  const multi = page.getByRole('group', { name: '多病案识别依据' })
  const suspected = multi.getByRole('switch', { name: '包含仅姓名相同的疑似分组' })
  await expect(multi).toBeVisible()
  await expect(multi).toHaveAccessibleDescription(/需要人工核对/)
  for (const width of [1440, 375]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => multi.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await expect(multi.locator('.el-switch')).toBeVisible()
    await suspected.focus()
    await expect(suspected).toBeFocused()
    await expect(multi.locator('.multi-filter__hint')).toBeVisible()
  }
  await suspected.press('Space')
  await expect(page.getByText('仅姓名相同', { exact: true })).toBeHidden()
  await expect(page.getByText('身份证一致', { exact: true })).toBeVisible()
  await page.locator('.detail-view-switch').getByText('患者表格', { exact: true }).click()
  await expect(filter).toHaveValue('NO-MATCH')
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(filter).toHaveValue('')
  await expect(page.getByRole('cell', { name: '00004217', exact: true })).toBeVisible()
  await page.setViewportSize({ width: 375, height: 844 })
  await page.locator('.detail-view-switch').scrollIntoViewIfNeeded()
  for (const item of await page.locator('.detail-view-switch .el-segmented__item').all()) {
    await expect(item).toBeInViewport({ ratio: 0.99 })
  }
})

test('患者分析切换保留完整名称和八位计数，键盘切换后显示当前明细合计', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false },
    layout: { enableMobileAdaptation: true },
  })))
  await page.route('**/api/v1/patients/analytics/summary**', route => route.fulfill({ json: {
    code: 200,
    data: { totalRecords: 90000000, totalArchives: 91000000, yearArchives: 5, missingIdCardRecords: 12345678, confirmedMultiRecordGroups: 12345678, suspectedMultiRecordGroups: 1 },
  } }))
  await page.goto('/patients')
  const views = page.getByRole('radiogroup', { name: '患者分析视图' })
  const captions = views.locator('.el-segmented__item-label')
  const check = async (width: number, missing: number, multi: number) => {
    await expectSegmentLabels(views, width, ['患者表格', `身份证为空记录（${missing}）`, `多病案号分组（${multi}）`])
    await settleGeometry(views)
    const lines = await captions.evaluateAll(labels => labels.map((label) => {
      const words = document.createTreeWalker(label, NodeFilter.SHOW_TEXT)
      const line = document.createRange()
      const rows = new Map<number, string>()
      for (let node = words.nextNode(); node; node = words.nextNode()) {
        const text = node.textContent ?? ''
        for (let i = 0; i < text.length; i++) {
          line.setStart(node, i)
          line.setEnd(node, i + 1)
          const top = line.getBoundingClientRect().top
          rows.set(top, (rows.get(top) ?? '') + text[i])
        }
      }
      return [...rows.values()]
    }))
    expect(lines[0]).toEqual(['患者表格'])
    const layouts = (name: string, count: number) => [[name, `（${count}）`], [`${name}（${count}）`]]
    expect(layouts('身份证为空记录', missing)).toContainEqual(lines[1])
    expect(layouts('多病案号分组', multi)).toContainEqual(lines[2])
    await expect(views).toBeInViewport({ ratio: 0.99 })
  }
  for (const width of [1440, 1024, 760, 600, 390, 375, 360, 320]) {
    await page.setViewportSize({ width, height: 900 })
    await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
    await check(width, 12345678, 12345679)
  }
  await views.getByRole('radio', { name: '患者表格' }).press('ArrowRight')
  const missing = views.getByRole('radio', { name: /身份证为空记录/ })
  await expect(missing).toBeChecked()
  await check(320, 1, 12345679)
  await missing.press('ArrowRight')
  await expect(views.getByRole('radio', { name: /多病案号分组/ })).toBeChecked()
  await check(320, 12345678, 2)
})

test('患者汇总失败时，列表可见且指标不显示假零', async ({ page }) => {
  let searches = 0
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.endsWith('/patients/query')) { searches++ }
  })
  const summary = '**/api/v1/patients/analytics/summary?**'
  await page.route(summary, route => route.fulfill({
    status: 500,
    json: { code: 500, message: '合成测试：患者汇总暂不可用' },
  }))
  await page.goto('/patients')
  await expect(page.locator('.analytics-panel').getByRole('alert')).toBeVisible()
  await expect(page.getByText('患者数据行', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('cell', { name: '00004217', exact: true })).toBeVisible()
  expect(searches).toBe(1)
  await page.unroute(summary)
  await page.getByRole('button', { name: '重试加载患者概况' }).press('Enter')
  await expect(page.getByRole('region', { name: '患者数据概况' })).toBeFocused()
  await expect(page.getByText('患者数据行', { exact: true })).toBeVisible()
  await expect(page.locator('.analytics-panel').getByRole('alert')).toHaveCount(0)
  expect(searches).toBe(1)
})

test('患者编辑保存期间锁定表单，成功后正常关闭', async ({ page }) => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  const writes: unknown[] = []
  await page.route('**/api/v1/patients/92001', async (route) => {
    if (route.request().method() !== 'PUT') { await route.fallback(); return }
    writes.push(route.request().postDataJSON())
    await gate
    await route.fulfill({ json: { code: 200, data: { ...patient, name: '合成更新患者' } } })
  })
  try {
    await page.goto('/patients')
    await page.getByRole('button', { name: '编辑患者', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '编辑患者信息' })
    await expect(dialog).toBeVisible()
    await dialog.getByRole('textbox', { name: '姓名', exact: true }).fill('合成更新患者')
    await dialog.getByRole('button', { name: '保存修改' }).click()
    await expect.poll(() => writes.length).toBe(1)
    await expect(dialog.getByRole('button', { name: '取消', exact: true })).toBeDisabled()
    await expect(dialog.getByRole('textbox', { name: '姓名', exact: true })).toBeDisabled()
    release()
    await expect(dialog).toBeHidden()
    expect(writes).toEqual([expect.objectContaining({ expectedVersion: patient.editVersion, bah: patient.bah, name: '合成更新患者' })])
  }
  finally { release() }
})

test('患者缺失证号查询失败不显示假零，重试恢复', async ({ page }) => {
  await page.route('**/api/v1/patients/analytics/missing-idcard?**', route => route.fulfill({
    status: 500,
    json: { code: 500, message: '合成测试：缺失证号查询失败' },
  }), { times: 1 })
  await page.goto('/patients')
  await page.locator('.detail-view-switch').getByText(/身份证为空记录/).click()
  const panel = page.getByRole('region', { name: /身份证为空记录/ })
  await expect(panel.getByRole('alert')).toBeVisible()
  await panel.getByRole('button', { name: '重试' }).press('Enter')
  await expect(panel).toBeFocused()
  await expect(panel.getByRole('cell', { name: patient.bah, exact: true })).toBeVisible()
  await expect(panel.getByRole('alert')).toHaveCount(0)
})

test('装箱明细标签常驻框内，1280px 下同排，批量查档紧邻新增且样式一致', async ({ page }) => {
  const errors = await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.goto('/archive-boxes')
  const filters = page.locator('.archive-filter-bar')
  const business = filters.locator('.mrr-filter-bar__business').getByRole('button')
  await expect(business).toHaveText(['批量查档', '新增'])
  const keyword = filters.getByRole('textbox', { name: '综合搜索' })
  const status = filters.locator('.archive-filter__status')
  await status.locator('label').click()
  await page.getByRole('option', { name: '存放在其他箱子' }).click()
  for (const [id, value] of [['archive-bah', record.bah], ['archive-sjh', record.sjh], ['archive-box-number', record.boxNo]]) {
    await filters.locator(`label[for="${id}"]`).click()
    const input = filters.locator(`#${id}`)
    await expect(input).toBeFocused()
    await input.fill(value)
  }
  // Cover both overlay scrollbars and a permanent gutter beside the expanded sidebar.
  const sizes = [1280, 1366, 1440, 1538, 1920, 1024, 768, 390, 350, 320].map(width => ({ width, maxWidth: '' }))
  sizes.unshift({ width: 1280, maxWidth: '950px' }, { width: 1366, maxWidth: '1030px' })
  for (const { width, maxWidth } of sizes) {
    await page.setViewportSize({ width, height: 800 })
    await filters.evaluate((bar, limit) => { bar.style.maxWidth = limit }, maxWidth)
    await settleGeometry(filters)
    await expect(keyword).toHaveJSProperty('placeholder', '')
    const inside = await filters.locator('.archive-filter__field label').evaluateAll(labels => labels.map((label) => {
      const text = label.getBoundingClientRect()
      const box = label.closest('.el-input__wrapper, .el-select__wrapper')!.getBoundingClientRect()
      return text.left >= box.left && text.right <= box.right && text.top >= box.top && text.bottom <= box.bottom
    }))
    expect(inside, `${width}px 下四个标签都应在框内`).toEqual([true, true, true, true])
    const [batch, create] = await business.evaluateAll(buttons => buttons.map((button) => {
      const { height, fontSize, fontWeight, borderRadius, paddingInlineStart, columnGap, color, backgroundColor } = getComputedStyle(button)
      return { height, fontSize, fontWeight, borderRadius, paddingInlineStart, columnGap, color, backgroundColor }
    }))
    expect(batch).toEqual(create)
    const bounds = (await filters.boundingBox())!
    const last = (await business.last().boundingBox())!
    expect(Math.abs(bounds.x + bounds.width - last.x - last.width)).toBeLessThanOrEqual(1)
    for (const name of ['查询', '重置']) {
      const action = filters.getByRole('button', { name, exact: true })
      await expect(action).toHaveText(width >= 1366 ? name : '')
      await expect(action.locator('.mrr-filter-action-button__icon')).toBeVisible()
      if (width < 1366) { await expect(action).toHaveAttribute('title', name) }
      const button = (await action.boundingBox())!
      const content = (await action.locator(':scope > span').boundingBox())!
      const left = content.x - button.x
      const right = button.x + button.width - content.x - content.width
      expect(Math.min(left, right), `${width}px 下${name}两侧留白`).toBeGreaterThanOrEqual(10)
      expect(Math.abs(left - right)).toBeLessThanOrEqual(1)
    }
    if (width >= 1280) {
      const tops = await filters.locator('.el-input, .el-select').evaluateAll(items => items.map(el => el.getBoundingClientRect().top))
      expect(Math.max(...tops) - Math.min(...tops), `${width}px 下筛选条件同排`).toBeLessThanOrEqual(1)
      expect((await filters.locator('.archive-filter__keyword').boundingBox())!.width).toBeLessThanOrEqual(192)
      expect(Math.abs(last.y - tops[0]), `${width}px 下筛选与操作同排`).toBeLessThanOrEqual(1)
    }
    if (width >= 768) {
      const buttons = await filters.locator('.el-button').evaluateAll(items => items.map(el => el.getBoundingClientRect().top))
      expect(Math.max(...buttons) - Math.min(...buttons), `${width}px 下按钮保持同排`).toBeLessThanOrEqual(1)
    }
    const selected = status.locator('.el-select__selected-item').filter({ hasText: '存放在其他箱子' })
    await expect(selected).toBeVisible()
    if (width === 1280 || width === 1366) {
      await status.hover()
      await expect(status.locator('.el-select__clear')).toBeVisible()
    }
    expect(await selected.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    for (const label of ['病案号', '上架号', '箱号']) {
      const input = filters.getByRole('textbox', { name: label, exact: true })
      await input.focus()
      await expect.poll(() => input.evaluate(el => el.scrollWidth - el.clientWidth), { message: `${width}px 下${label}应完整显示`, timeout: 3000 }).toBeLessThanOrEqual(1)
    }
    if (width === 1280 || width === 1366) {
      await keyword.fill(record.bah)
      await expect.poll(() => keyword.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
      await filters.locator('.archive-filter__keyword .el-input__clear').click()
      await expect(keyword).toHaveValue('')
      await expect(keyword).toHaveJSProperty('placeholder', '')
    }
  }
  expect(errors).toEqual([])
})

test('装箱明细图标按钮可查询和重置，切换到只有一个条件的箱号视图恢复文字', async ({ page }) => {
  await prepareVisualPage(page, 'light')
  await page.setViewportSize({ width: 1280, height: 768 })
  await page.goto('/archive-boxes')
  const filters = page.locator('.archive-filter-bar')
  const query = filters.getByRole('button', { name: '查询', exact: true })
  const reset = filters.getByRole('button', { name: '重置', exact: true })
  const box = filters.getByRole('textbox', { name: '箱号', exact: true })
  await box.fill(record.boxNo)
  await expect(query).toHaveText('')
  const lookup = page.waitForRequest(request => /\/archive-box-records\?/.test(request.url()) && new URL(request.url()).searchParams.get('boxNo') === record.boxNo)
  await query.click()
  await lookup
  await expect(reset).toBeEnabled()
  await reset.press('Enter')
  await expect(box).toHaveValue('')
  await page.getByText('箱号视图', { exact: true }).click()
  await expect(query).toHaveText('查询')
  await expect(reset).toHaveText('重置')
})

test('只读用户可以在两种装箱视图打开批量查档', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 768 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enablePermission: true, enableMotion: false },
  })))
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: { code: 200, data: { id: 315, username: 'synthetic-reader', roleCode: 'OPERATOR', status: 'active', permissions: ['record:read'], mustChangePassword: false } },
  }))
  await page.goto('/archive-boxes')
  for (const name of ['装箱明细', '箱号视图']) {
    const viewSwitch = page.getByRole('radiogroup', { name: '装箱查看方式' })
    await viewSwitch.getByText(name, { exact: true }).click()
    await expect(viewSwitch.getByRole('radio', { name })).toBeChecked()
    const actions = page.locator('.archive-filter-bar .mrr-filter-bar__business')
    await expect(actions.getByRole('button')).toHaveText(['批量查档'])
    await expect(page.locator('.archive-filter-bar .mrr-filter-bar__actions').getByRole('button')).toHaveText(['查询', '重置'])
    await actions.getByRole('button', { name: '批量查档' }).click()
    const dialog = page.getByRole('dialog', { name: '批量查档' })
    await expect(dialog).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
  }
})

test('窄屏装箱切换、筛选和表单完整可达', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { colorScheme: 'dark', enableMotion: false },
    layout: { enableMobileAdaptation: true },
  })))
  await page.goto('/archive-boxes')
  await expect(page.getByRole('heading', { name: '装箱明细', level: 2 })).toBeVisible()
  const viewSwitch = page.getByRole('radiogroup', { name: '装箱查看方式' })
  await expect(viewSwitch.getByRole('radio', { name: '装箱明细' })).toBeChecked()
  await expect(viewSwitch.locator('.el-segmented__item-selected')).toBeVisible()
  await expect(viewSwitch).toHaveCSS('height', '32px')
  // 视图切换位于页头右上角；页头不再保留刷新按钮，新增操作与用户管理「创建用户」同样落在筛选栏业务位。
  expect(await viewSwitch.evaluate(el => Boolean(el.closest('.mrr-page-header')))).toBe(true)
  await expect(page.getByRole('button', { name: '刷新', exact: true })).toHaveCount(0)
  const createButton = page.getByRole('button', { name: '新增', exact: true })
  await expect(createButton).toHaveClass(/el-button--primary/)
  await expect(createButton).toHaveClass(/is-plain/)
  expect(await createButton.evaluate(el => Boolean(el.closest('.mrr-filter-bar__business')))).toBe(true)
  const metrics = page.getByRole('region', { name: '装箱概况' })
  await expect(metrics.locator('.mrr-metric-card')).toHaveCount(4)
  // The explicitly opted-in mobile-compact variant uses two balanced rows.
  const cards = await metrics.locator('.mrr-metric-card').evaluateAll(elements => elements.map((el) => {
    const { top, left, right, bottom } = el.getBoundingClientRect()
    return { top, left, right, bottom }
  }))
  expect(cards).toHaveLength(4)
  expect(Math.abs(cards[0].top - cards[1].top)).toBeLessThanOrEqual(1)
  expect(Math.abs(cards[2].top - cards[3].top)).toBeLessThanOrEqual(1)
  expect(cards[2].top).toBeGreaterThanOrEqual(Math.max(cards[0].bottom, cards[1].bottom))
  expect(cards[1].left).toBeGreaterThanOrEqual(cards[0].right)
  expect(cards[3].left).toBeGreaterThanOrEqual(cards[2].right)
  await expect.poll(() => metrics.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  await expect(page.getByText('存放在其他箱子', { exact: true }).filter({ visible: true })).toBeVisible()
  const keyword = page.getByRole('textbox', { name: '综合搜索' })
  await keyword.fill('unmatched-filter')
  await page.getByText('箱号视图', { exact: true }).click()
  await expect(page.getByRole('heading', { name: '箱号列表', level: 2 })).toBeVisible()
  const boxDraft = page.getByRole('textbox', { name: '搜索箱号', exact: true })
  await expect(boxDraft).toBeVisible()
  await boxDraft.fill('unsubmitted-group')
  const lookup = page.waitForResponse(response => /\/api\/v1\/archive-box-records\?/.test(response.url()) && new URL(response.url()).searchParams.get('boxNo') === 'BOX-DEMO-01')
  await page.getByRole('button', { name: 'BOX-DEMO-01', exact: true }).click()
  const lookupQuery = new URL((await lookup).url()).searchParams
  expect(lookupQuery.has('keyword')).toBe(false)
  await expect(keyword).toHaveValue('')
  const back = page.getByRole('button', { name: '返回箱号列表' })
  await expect(back).toBeFocused()
  // 病案号、上架号、实际箱号都是主行条件，点击箱号回填后直接可见。
  const boxNumber = page.getByRole('textbox', { name: '箱号', exact: true })
  await expect(boxNumber).toHaveValue('BOX-DEMO-01')
  await expect.poll(() => boxNumber.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await expect(page.getByRole('cell', { name: '00000608', exact: true })).toBeVisible()

  await expect.poll(() => page.getByRole('button', { name: '查询', exact: true }).evaluate((el) => {
    const rect = el.getBoundingClientRect()
    return rect.left >= 0 && rect.right <= document.documentElement.clientWidth
  })).toBe(true)
  await page.getByRole('button', { name: '新增', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增装箱记录', exact: true })
  await expect(dialog).toBeVisible()
  await expect.poll(() => dialog.locator('.el-dialog').evaluate((el) => {
    const rect = el.getBoundingClientRect()
    return rect.left >= 10 && rect.right <= innerWidth - 10 && el.scrollWidth <= el.clientWidth + 1
  })).toBe(true)
  const cancel = dialog.getByRole('button', { name: '取消', exact: true })
  await expect(cancel).toBeInViewport({ ratio: 0.99 })
  await cancel.click()
  await expect(dialog).toBeHidden()
  await back.press('Enter')
  await expect(page.getByRole('button', { name: 'BOX-DEMO-01', exact: true })).toBeFocused()
  await expect(back).toHaveCount(0)
  await expect(boxDraft).toHaveValue('unsubmitted-group')
})

test('箱号查询失败时可在当前视图重试', async ({ page }) => {
  await page.route('**/api/v1/archive-box-records/boxes?**', route => route.fulfill({
    status: 500,
    json: { code: 500, message: '合成测试：箱号列表暂不可用' },
  }), { times: 1 })
  await page.goto('/archive-boxes')
  await expect(page.getByRole('cell', { name: '00004217', exact: true })).toBeVisible()
  await page.getByText('箱号视图', { exact: true }).click()
  const failed = page.locator('.app-error')
  await expect(failed).toBeVisible()
  await expect(page.getByRole('heading', { name: '箱号列表', level: 2 })).toBeVisible()
  const boxDraft = page.getByRole('textbox', { name: '搜索箱号', exact: true })
  await boxDraft.fill('unsubmitted-retry')
  const retry = page.waitForRequest('**/api/v1/archive-box-records/boxes?**')
  await failed.getByRole('button', { name: '重试' }).click()
  expect(new URL((await retry).url()).searchParams.has('keyword')).toBe(false)
  await expect(boxDraft).toHaveValue('unsubmitted-retry')
  await expect(page.getByRole('button', { name: 'BOX-DEMO-01', exact: true })).toBeVisible()
  await expect(failed).toBeHidden()
})

test('装箱编辑保留冲突草稿，重开后按最新详情提交', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  let writes = 0
  let detail = { ...record, boxNo: 'FIRST' }
  await page.route('**/api/v1/archive-box-records/92002', async (route) => {
    if (route.request().method() === 'GET') {
      await route.fulfill({ json: { code: 200, data: detail } })
      return
    }
    expect(route.request().method()).toBe('PUT')
    expect(route.request().postDataJSON()).toMatchObject({
      originalCodes: { bah: record.bah, sjh: record.sjh },
      originalDetails: { boxNo: detail.boxNo, expectedBoxNo: record.expectedBoxNo, status: record.status, remark: record.remark },
      boxNo: 'REVIEWED',
    })
    writes++
    if (writes === 1) {
      detail = { ...record, boxNo: 'SECOND' }
      await route.fulfill({ status: 409, json: { code: 409, message: '装箱明细已变更' } })
      return
    }
    await route.fulfill({ json: { code: 200, data: { ...detail, boxNo: 'REVIEWED' } } })
  })
  await page.goto('/archive-boxes')
  const edit = page.getByRole('button', { name: '编辑装箱记录', exact: true }).first()
  const dialog = page.getByRole('dialog', { name: '编辑装箱记录' })
  const box = dialog.getByRole('textbox', { name: '实际箱号' })
  const save = dialog.getByRole('button', { name: '保存' })
  await edit.click()
  await expect(box).toHaveValue('FIRST')
  await box.fill('REVIEWED')
  await save.click()
  await expect.poll(() => writes).toBe(1)
  await expect(save).toBeEnabled()
  await expect(box).toHaveValue('REVIEWED')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
  await edit.click()
  await expect(box).toHaveValue('SECOND')
  await box.fill('REVIEWED')
  await save.click()
  await expect(dialog).toBeHidden()
  expect(writes).toBe(2)
})

test('装箱删除确认显示目标，取消不写入，确认只删除对应记录', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  const writes: string[] = []
  await page.route('**/api/v1/archive-box-records/92002', async (route) => {
    if (route.request().method() !== 'DELETE') { await route.fallback(); return }
    expect(route.request().headers()['x-record-version']).toBe(record.editVersion)
    writes.push(new URL(route.request().url()).pathname)
    await route.fulfill({ json: { code: 200, data: 'ok' } })
  })
  await page.goto('/archive-boxes')
  const row = page.getByRole('row').filter({ has: page.getByRole('cell', { name: record.sjh, exact: true }) })
  const openDelete = async () => {
    await expect(row.getByRole('cell', { name: record.sjh, exact: true })).toBeVisible()
    await row.getByRole('button', { name: '删除装箱记录', exact: true }).click()
  }
  await openDelete()
  const dialog = page.getByRole('dialog', { name: '删除装箱记录' })
  await expect(dialog).toContainText(record.bah)
  await expect(dialog).toContainText(record.sjh)
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([])
  await openDelete()
  await dialog.getByRole('button', { name: '删除', exact: true }).click()
  await expect.poll(() => writes.length).toBe(1)
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([expect.stringMatching(/^(?:\/proxy)?\/api\/v1\/archive-box-records\/92002$/)])
})

test('装箱明细点箱号后可返回原查询，保留页码、未提交条件与焦点', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  await mockLists(page)
  const queries: URLSearchParams[] = []
  const boxNo = 'DEMO-BOX-001'
  await page.route('**/api/v1/archive-box-records?**', (route) => {
    const params = new URL(route.request().url()).searchParams
    queries.push(params)
    const inBox = params.has('boxNo')
    return route.fulfill({ json: { code: 200, data: {
      list: [{ ...record, boxNo, id: inBox ? 2 : 1 }],
      total: inBox ? 1 : 21,
      page: Number(params.get('page')),
      size: 20,
    } } })
  })
  await page.goto('/archive-boxes')
  const bah = page.locator('#archive-bah')
  const link = page.getByRole('button', { name: boxNo, exact: true })
  await expect(link).toBeVisible()
  await bah.fill(record.bah)
  await bah.press('Enter')
  await expect.poll(() => queries.at(-1)?.get('bah')).toBe(record.bah)
  await page.locator('.el-pagination .btn-next').click()
  await expect.poll(() => queries.at(-1)?.get('page')).toBe('2')
  await page.locator('#archive-keyword').fill('draft')
  await link.click()
  await expect(page.locator('#archive-box-number')).toHaveValue(boxNo)
  const back = page.getByRole('button', { name: '返回原查询' })
  await expect(back).toBeFocused()
  await expect(page.locator('.el-pagination .btn-next')).toBeDisabled()
  expect(queries.at(-1)?.has('bah')).toBe(false)
  expect(queries.at(-1)?.has('keyword')).toBe(false)
  const before = queries.length
  await back.press('Enter')
  await expect(link).toBeFocused()
  await expect(back).toHaveCount(0)
  await expect(bah).toHaveValue(record.bah)
  await expect(page.locator('#archive-keyword')).toHaveValue('draft')
  await expect(page.locator('.el-pager .is-active')).toHaveText('2')
  expect(queries).toHaveLength(before + 1)
  expect(queries.at(-1)?.get('bah')).toBe(record.bah)
  expect(queries.at(-1)?.get('page')).toBe('2')
  expect(queries.at(-1)?.has('keyword')).toBe(false)
  await expect.poll(() => link.locator('span').first().evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
})

test('批量查档按箱排序、校验双列编号，关闭后清空且不改原筛选', async ({ page }) => {
  await page.goto('/archive-boxes')
  const draft = page.locator('#archive-keyword')
  await draft.fill('draft')
  const open = page.getByRole('button', { name: '批量查档' })
  await expect(open).toBeVisible({ timeout: 5000 })
  await open.click()
  const dialog = page.getByRole('dialog', { name: '批量查档' })
  const input = dialog.getByRole('textbox', { name: '查档编号' })
  await input.fill('病案号\t上架号\n26070000\t90000000\n90000004')
  await page.keyboard.press('Control+Enter')
  await expect(page.getByText('第 3 行请按表头填写病案号和上架号两列')).toBeVisible()
  await input.fill('90000004\n26070000\t90000000\n26070000\t90000000\n00000000\n00000123\t90000001')
  await dialog.getByRole('button', { name: '查询', exact: true }).click()
  const rows = dialog.locator('tbody tr')
  await expect(dialog.getByRole('columnheader')).toHaveText(['箱号', '病案号', '上架号', '状态'])
  await expect(rows.first()).toContainText('DEMO-BOX-001')
  await expect(dialog).toContainText('编号不符')
  await expect(dialog).toContainText('未找到')
  await page.keyboard.press('Escape')
  await expect(dialog).not.toBeVisible()
  await expect(draft).toHaveValue('draft')
  await open.click()
  await expect(input).toHaveValue('')
})

test('批量查档打印与导出重新核对原值，变动和拒绝时停止输出', async ({ page }) => {
  let boxNo = 'A-01'
  let denied = false
  const outputs: string[] = []
  const downloads: string[] = []
  page.on('download', file => downloads.push(file.suggestedFilename()))
  await page.route('**/api/v1/archive-box-records/batch-lookup**', async (route) => {
    expect(route.request().method()).toBe('POST')
    expect(route.request().postDataJSON()).toEqual({ items: [{ sjh: '0012', bah: '00000345' }] })
    expect(new URL(route.request().url()).search).toBe('')
    if (route.request().url().endsWith('/export')) { outputs.push(boxNo) }
    if (denied) { return route.fulfill({ status: 403, json: { code: 403, message: '合成拒绝' } }) }
    return route.fulfill({ json: { code: 200, data: [{ sjh: '0012', bah: '00000345', boxNo, status: 'NORMAL' }] } })
  })
  await page.goto('/archive-boxes')
  await page.evaluate(() => {
    window.print = () => {
      document.documentElement.dataset.pickList = document.querySelector('.archive-pick-print')?.textContent ?? ''
    }
  })
  await page.getByRole('button', { name: '批量查档' }).click()
  const dialog = page.getByRole('dialog', { name: '批量查档' })
  const input = dialog.getByRole('textbox', { name: '查档编号' })
  await input.fill('00000345\t0012')
  await input.press('Control+Enter')
  await expect(dialog).toContainText('A-01')
  boxNo = 'A-02'
  const print = dialog.getByRole('button', { name: '打印清单' })
  await print.click()
  await expect(dialog.getByRole('alert')).toContainText('已变化')
  await expect(dialog).toContainText('A-02')
  expect(await page.locator('html').getAttribute('data-pick-list')).toBeNull()
  await print.click()
  await expect(page.locator('html')).toHaveAttribute('data-pick-list', /A-02000003450012正常/)
  await expect(page.locator('.archive-pick-print')).toHaveCount(0)
  const csv = dialog.getByRole('button', { name: '导出 CSV' })
  const download = page.waitForEvent('download')
  await csv.click()
  const file = await download
  const stream = await file.createReadStream()
  let content = ''
  for await (const chunk of stream) { content += chunk.toString('utf8') }
  expect(content).toContain('实际箱号,病案号,上架号,状态')
  expect(content).toContain('A-02,\'00000345,\'0012,正常')
  denied = true
  await csv.click()
  await expect(dialog.getByRole('alert')).toContainText('权限')
  await expect(input).toHaveValue('')
  expect(downloads).toEqual(['取档清单.csv'])
  expect(outputs).toHaveLength(4)
})

test('批量查档关闭后丢弃在途结果，窄屏仍可修正输入重新查档', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 })
  const gate = Promise.withResolvers<void>()
  await page.route('**/api/v1/archive-box-records/batch-lookup', async (route) => {
    const { sjh } = route.request().postDataJSON().items[0]
    if (sjh === '001') { await gate.promise }
    await route.fulfill({ json: { code: 200, data: [{ sjh, boxNo: `BOX-${sjh}`, status: 'NORMAL' }] } })
  })
  await page.goto('/archive-boxes')
  const open = page.getByRole('button', { name: '批量查档' })
  const dialog = page.getByRole('dialog', { name: '批量查档' })
  const input = dialog.getByRole('textbox', { name: '查档编号' })
  const query = dialog.getByRole('button', { name: '查询', exact: true })
  await open.click()
  await input.fill('001')
  const started = page.waitForRequest('**/api/v1/archive-box-records/batch-lookup')
  await query.click()
  await started
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await open.click()
  await expect(input).toHaveValue('')
  await input.fill('0002\t')
  await query.click()
  await expect(dialog.getByRole('alert')).toContainText('第 1 行')
  await input.fill('002')
  await query.click()
  await expect(dialog).toContainText('BOX-002')
  gate.resolve()
  await expect(dialog.locator('tbody tr')).toHaveCount(1)
  await expect(dialog).not.toContainText('BOX-001')
  expect(await dialog.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  await dialog.getByRole('button', { name: '修改编号' }).click()
  await expect(input).toHaveValue('002')
})

test('跨年旧登记保留两个来源值并提示统计口径', async ({ page }) => {
  const legacy = { ...patient, ruyuan: '2025-12-31', admissiontime: '2026-1-1 00:01:00' }
  await page.route('**/api/v1/patients/query', route => route.fulfill({ json: { code: 200, data: { list: [legacy], total: 1 } } }))
  await page.goto('/patients')
  const row = page.getByRole('row').filter({ hasText: legacy.bah }).first()
  await expect(row).toContainText(legacy.ruyuan)
  await expect(row).toContainText(legacy.admissiontime)
  const warning = row.getByTitle(/统计按入院日期/)
  await warning.scrollIntoViewIfNeeded()
  await expect(warning).toBeInViewport()
  await expect(warning).toHaveText('跨年')
})

test('旧登记单独时分原样保存，长上架号提示仅保留来源', async ({ page }) => {
  const legacy = { ...patient, admissiontime: '9:08:01.123', sjh: '081000001' }
  await page.route('**/api/v1/patients/query', route => route.fulfill({ json: { code: 200, data: { list: [legacy], total: 1 } } }))
  const writes: unknown[] = []
  await page.route('**/api/v1/patients/92001', (route) => {
    if (route.request().method() === 'PUT') { writes.push(route.request().postDataJSON()) }
    return route.fulfill({ json: { code: 200, data: legacy } })
  })
  await page.goto('/patients')
  await page.getByRole('button', { name: '编辑患者', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '编辑患者信息' })
  await expect(dialog).toContainText('上架号超过 8 位，仅保留来源')
  const time = dialog.getByRole('textbox', { name: '入院时间', exact: true })
  await expect(time).toHaveValue(legacy.admissiontime)
  await time.fill('2026-01-07 23:59:00')
  await expect(dialog).toContainText('入院日期与时间跨日，请核对')
  await time.fill(legacy.admissiontime)
  await expect(dialog).not.toContainText('入院日期与时间跨日')
  await dialog.getByRole('button', { name: '保存修改' }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([expect.objectContaining({ sjh: legacy.sjh, admissiontime: legacy.admissiontime, ruyuan: legacy.ruyuan })])
})
