import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { expectSegmentLabels, settleGeometry } from './helpers/settled-geometry'

const patient = { id: 92001, editVersion: 'a'.repeat(64), bah: '00004217', name: '合成患者甲', department: '示例科室', bingqu: '示例病区', chuangwei: 'A-08', ruyuan: '2026-01-08', admissiontime: '2026-01-08 08:30:00' }
const record = { id: 92002, editVersion: 'b'.repeat(64), bah: '00004217', sjh: '00000608', boxNo: 'BOX-DEMO-01', expectedBoxNo: 'BOX-DEMO-02', status: 'MISPLACED', remark: '合成记录：核对实际箱号', updatedAt: '2026-01-08T09:15:00' }
const group = { boxNo: 'BOX-DEMO-01', recordCount: 1, abnormalCount: 1, updatedAt: '2026-01-08T09:15:00' }
async function mockLists(page: Page) {
  await page.route(/\/api\/v1\/(patients|archive-box-records)(?:\/|\?|$)/, async (route) => {
    const url = new URL(route.request().url())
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
  const createButton = page.getByRole('button', { name: '新增装箱记录', exact: true })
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
  const boxNumber = page.getByRole('textbox', { name: '实际箱号', exact: true })
  await expect(boxNumber).toHaveValue('BOX-DEMO-01')
  await expect.poll(() => boxNumber.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await expect(page.getByRole('cell', { name: '00000608', exact: true })).toBeVisible()

  await expect.poll(() => page.getByRole('button', { name: '查询', exact: true }).evaluate((el) => {
    const rect = el.getBoundingClientRect()
    return rect.left >= 0 && rect.right <= document.documentElement.clientWidth
  })).toBe(true)
  await page.getByRole('button', { name: '新增装箱记录', exact: true }).click()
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
