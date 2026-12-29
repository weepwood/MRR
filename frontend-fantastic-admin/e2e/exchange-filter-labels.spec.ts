import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { settleGeometry } from './helpers/settled-geometry'

const fields = {
  bah: ['病案号', '00114455'],
  sjh: ['上架号', '00224455'],
  type: ['病案类型', '住院病案'],
  patientId: ['患者 ID', '00334455'],
  boxNo: ['箱号', '00444455'],
  brxh: ['病人序号', '00554455'],
  folder: ['目录', 'demo01'],
  filename: ['文件名', '001.jpg'],
  afterId: ['起始 ID（不含）', '12345678'],
  btype: ['图片类型', '0'],
}
const datasets: { key: string, params: (keyof typeof fields)[], search?: string }[] = [
  { key: 'patients', params: [], search: '病案号 / 姓名 / 身份证号 / 科室' },
  { key: 'statistics', params: ['bah', 'sjh', 'type'], search: '患者、科室、设备或负责人' },
  { key: 'archives', params: ['bah', 'sjh', 'patientId', 'type'], search: '患者姓名 / 科室 / 设备 / 操作人' },
  { key: 'archive-boxes', params: ['bah', 'sjh', 'boxNo'], search: '综合关键字' },
  { key: 'scan', params: ['afterId', 'bah', 'sjh', 'brxh', 'folder', 'filename', 'btype'] },
]

for (const { key, params, search } of datasets) {
  test(`条件导出 ${key} 填值后可辨认、定位并正确提交，重置后不残留`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(() => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        layout: { enableMobileAdaptation: true },
        app: { enableMotion: false },
      }))
    })
    await page.setViewportSize({ width: 375, height: 900 })
    await page.goto(`/data-exchange?dataset=${key}`)
    const panel = page.locator('.mrr-filter-bar:visible')
    await expect(page.locator(`#tab-${key}`)).toHaveAttribute('aria-selected', 'true')
    const expected: Record<string, string> = {}
    if (search) {
      await panel.getByRole('textbox', { name: search, exact: true }).fill('sample')
      expected.keyword = 'sample'
    }
    for (const param of params) {
      const [name, sample] = fields[param]
      const numeric = param === 'afterId' || param === 'btype'
      const input = panel.getByRole(numeric ? 'spinbutton' : 'textbox', { name, exact: true })
      await input.fill(sample)
      await input.blur()
      await expect(input).toHaveValue(sample)
      expected[param] = sample
      const label = panel.locator('label').and(panel.getByText(name, { exact: true }))
      await expect(label).toBeVisible({ timeout: 3000 })
      await expect(label).toHaveAttribute('for', /.+/)
      await expect(input).toHaveAttribute('id', (await label.getAttribute('for'))!)
      await label.click()
      await expect(input).toBeFocused()
    }
    if (search) {
      await expect(panel.locator('.mrr-filter-field--keyword .el-input__prefix [class~="i-lucide:search"]')).toBeVisible({ timeout: 3000 })
    }
    for (const width of [320, 340, 375, 390, 430, 540, 620, 1100, 1440]) {
      await page.setViewportSize({ width, height: 900 })
      await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
      await settleGeometry(panel)
      const displayed = await panel.evaluate(el => [...el.querySelectorAll<HTMLInputElement>('input')]
        .filter(field => field.value && field.clientWidth > 0 && field.scrollWidth <= field.clientWidth + 1)
        .map(field => field.value)
        .sort())
      expect(displayed, `${width}px 的合成筛选值要完整显示`).toEqual(Object.values(expected).sort())
    }
    async function submit() {
      const [request, download] = await Promise.all([
        page.waitForRequest(req => new URL(req.url()).pathname.endsWith(`/api/v1/data-exchange/${key}/export/csv`)),
        page.waitForEvent('download'),
        panel.getByRole('button', { name: '导出 CSV', exact: true }).click(),
      ])
      expect(await download.failure()).toBeNull()
      const url = new URL(request.url())
      if (key === 'patients') {
        expect(request.method()).toBe('POST')
        expect(url.search).toBe('')
        return request.postDataJSON()
      }
      return Object.fromEntries(url.searchParams)
    }
    expect(await submit()).toEqual(expected)
    await panel.getByRole('button', { name: '重置', exact: true }).click()
    await expect.poll(() => panel.evaluate(el => [...el.querySelectorAll<HTMLInputElement>('input')].every(input => !input.value))).toBe(true)
    expect(await submit()).toEqual({})
  })
}

test('导入卡片只保留一个说明入口，校验要求常显，扫描记录区分导入与导出', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const transfers: string[] = []
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname
    if (path.includes('/api/v1/data-exchange/')) { transfers.push(path) }
  })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/data-exchange?dataset=patients')
  for (const [dataset, title, rule] of [
    ['patients', '数据导入', '完全重复'],
    ['statistics', '数据导入', '上架号'],
    ['archive-boxes', '数据导入', '整批拒绝'],
    ['scan', '小批量导入', '全量迁移'],
  ]) {
    const tab = page.locator(`#tab-${dataset}`)
    await tab.click()
    await expect(tab).toHaveAttribute('aria-selected', 'true')
    const card = page.locator(`#pane-${dataset} .dataset-card:visible`).filter({ has: page.getByRole('heading', { name: title, exact: true }) })
    await expect(card.locator('.mrr-info-tip')).toHaveCount(1)
    await expect(card.getByText(/表头必须与模板一致/)).toBeVisible()
    await expect(card.getByText(/格式或关联错误时/)).toBeVisible()
    await expect(card.getByText(/Excel.*编号.*文本.*前导零/)).toBeVisible()
    const help = card.getByRole('button', { name: `查看${title}说明` })
    await expect(help).toHaveAttribute('aria-expanded', 'false')
    await help.focus()
    await expect(help).toHaveAttribute('aria-expanded', 'true')
    const details = page.locator('.mrr-info-tip-content:visible')
    await expect(details).toContainText(rule)
    await expect(help).toHaveAccessibleDescription(new RegExp(rule))
    await expect(details).toHaveAttribute('id', /.+/)
    expect(await help.getAttribute('aria-describedby')).toBe(await details.getAttribute('id'))
    await help.press('Escape')
    await expect(help).toHaveAttribute('aria-expanded', 'false')
    await expect(help).toBeFocused()
    await expect(page.locator('.mrr-info-tip-content:visible')).toHaveCount(0)
  }
  const scan = page.locator('#pane-scan')
  await expect(scan.locator('.dataset-card')).toContainText('整批暂停')
  await expect(scan.locator('.mrr-section-card').filter({ has: page.getByRole('heading', { name: '条件导出' }) })).toContainText('不能用于恢复')
  const exportInfo = page.getByRole('button', { name: '扫描记录导出说明', exact: true })
  await exportInfo.focus()
  const tip = page.locator('.mrr-info-tip-content:visible')
  await expect(tip).toContainText('每卷最多 100,000 行')
  await expect(tip).not.toContainText('上传')
  expect(transfers).toEqual([])
})

test('桌面端数据集页签靠右并在页头垂直居中，五个页签可见，切换时筛选值保留', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1366, height: 768 })
  await page.goto('/data-exchange?dataset=patients')
  const header = page.locator('.data-exchange-page .mrr-page-header')
  await expect(header.getByRole('heading', { name: '数据导入导出', exact: true })).toBeVisible()
  const tabs = page.getByRole('tablist', { name: '数据集切换' })
  await expect(tabs.getByRole('tab')).toHaveCount(5)
  await settleGeometry(header)
  const standardHeight = (await header.boundingBox())!.height
  for (const width of [1366, 1440, 1536, 1920, 1024, 960]) {
    await page.setViewportSize({ width, height: 768 })
    // 跨过侧栏折叠断点时，外层布局也会过渡，取稳定后的卡片尺寸。
    await settleGeometry(page.locator('body'))
    const card = await header.evaluate((el) => {
      const box = el.getBoundingClientRect()
      const css = getComputedStyle(el)
      return {
        height: box.height,
        center: box.top + box.height / 2,
        right: box.right - Number.parseFloat(css.paddingRight) - Number.parseFloat(css.borderRightWidth),
        copyRight: el.querySelector('.mrr-page-header__copy')!.getBoundingClientRect().right,
      }
    })
    const rail = (await tabs.boundingBox())!
    expect(Math.abs(card.height - standardHeight), String(width)).toBeLessThanOrEqual(1)
    expect(Math.abs(card.right - rail.x - rail.width), String(width)).toBeLessThanOrEqual(1)
    expect(Math.abs(card.center - rail.y - rail.height / 2), String(width)).toBeLessThanOrEqual(1)
    expect(rail.x - card.copyRight, String(width)).toBeGreaterThanOrEqual(16)
    await expect(tabs.getByRole('tab').first()).toBeInViewport({ ratio: 1 })
    await expect(tabs.getByRole('tab').last()).toBeInViewport({ ratio: 1 })
    if (width === 1366) {
      await expect(page.getByRole('button', { name: '校验文件' })).toBeInViewport({ ratio: 1 })
      await expect(page.getByRole('button', { name: '确认导入' })).toBeInViewport({ ratio: 1 })
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
  }
  const tip = page.getByRole('button', { name: '数据交换说明' })
  await tip.focus()
  await expect(tip).toHaveAccessibleDescription(/预定义数据集.*100,000/)
  await tip.press('Escape')
  const query = page.getByRole('textbox', { name: '病案号 / 姓名 / 身份证号 / 科室' })
  await query.fill('sample')
  await tabs.getByRole('tab', { name: '病案主档' }).click()
  await expect(page).toHaveURL(/dataset=archives/)
  await expect(page.getByRole('heading', { name: '病案主档导出字段' })).toBeVisible()
  await expect(page.getByRole('button', { name: '确认导入' })).toHaveCount(0)
  await tabs.getByRole('tab', { name: '患者信息' }).click()
  await expect(query).toHaveValue('sample')
})

test('数据集页头与标准页头同宽同高，滚动时标题和页签一同离开视口', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1366, height: 768 })
  const header = page.locator('.mrr-page-header')
  await page.goto('/help')
  await settleGeometry(header)
  const reference = (await header.boundingBox())!
  await page.goto('/data-exchange?dataset=statistics')
  const tabs = page.getByRole('tablist', { name: '数据集切换' })
  await expect(tabs.getByRole('tab', { name: '统计数据' })).toHaveAttribute('aria-selected', 'true')
  await settleGeometry(page.locator('.data-exchange-page'))
  const current = (await header.boundingBox())!
  const field = page.locator('#pane-statistics').getByText('inpatientdepartment', { exact: true })
  await expect(field).toBeVisible()
  expect(await field.evaluate(node => node.clientHeight <= Number.parseFloat(getComputedStyle(node).lineHeight) + 1)).toBe(true)
  expect(Math.abs(current.height - reference.height)).toBeLessThanOrEqual(1)
  expect(Math.abs(current.width - reference.width)).toBeLessThanOrEqual(1)
  expect(Math.abs(current.x - reference.x)).toBeLessThanOrEqual(1)
  await expect(header.locator('.mrr-page-header__description')).toBeVisible()
  await page.setViewportSize({ width: 1366, height: 520 })
  await page.mouse.move(700, 340)
  await page.mouse.wheel(0, 470)
  await expect(header).not.toBeInViewport()
  await expect(tabs).not.toBeInViewport()
  await expect(page.getByRole('button', { name: '校验文件' })).toBeInViewport()
})
