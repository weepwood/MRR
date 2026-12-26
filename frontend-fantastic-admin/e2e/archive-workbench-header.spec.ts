import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { trackResizeErrors } from './helpers/resize-errors'

for (const [width, height, theme] of [[1440, 900, 'light'], [1280, 800, 'dark']] as const) {
  test(`页头与检索常驻，主档和任务先于观测概况（${theme}）`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(colorScheme => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme, enableMotion: false },
    })), theme)
    const resizeErrors = await trackResizeErrors(page)
    await page.setViewportSize({ width, height })
    let detailRequests = 0
    let imageRequests = 0
    page.on('request', (request) => {
      if (new URL(request.url()).pathname.includes('/img/content/')) { imageRequests++ }
      if (new URL(request.url()).pathname.endsWith('/system/data-relations/archives/1')) {
        detailRequests++
      }
    })
    await page.goto('/archive-workbench')
    const search = page.getByRole('textbox', { name: '病案查询值' })
    const nav = page.getByRole('navigation', { name: '病案详情分区' })
    await expect(search).toBeVisible()
    await expect(nav).toHaveCount(0)
    await expect(page.getByRole('separator', { name: '调整检索栏宽度' })).toHaveCount(0)
    await expect(page.locator('.archive-detail-stack')).toHaveCount(0)
    const finder = page.getByRole('region', { name: '病案检索及候选' })
    expect((await finder.boundingBox())!.width).toBeGreaterThan(width / 2)
    await search.fill('26070000')
    await search.press('Enter')

    const header = page.locator('.archive-header-card')
    await expect(header.getByText('病案主档 #1', { exact: true })).toBeVisible()
    await expect(header.getByRole('heading', { name: '演示患者甲' })).toBeFocused()
    await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(theme === 'dark')
    await expect(page.getByRole('heading', { name: '病案工作台', exact: true })).toBeVisible()
    await expect(nav).toHaveCount(1)
    await expect(finder).toBeVisible()
    await expect(search).toBeVisible()
    await expect(search).toHaveValue('26070000')
    const workspace = (await page.locator('.archive-stack--workspace').boundingBox())!
    const images = page.getByRole('region', { name: '影像核对分区' })
    expect((await images.boundingBox())!.width).toBeGreaterThanOrEqual(workspace.width - 1)
    const counts = page.getByRole('region', { name: '记录观测概况' })
    await expect(counts).toBeHidden()
    await expect(page.getByRole('region', { name: '页码复核' })).toBeHidden()
    await expect(page.getByRole('region', { name: '病案核对提醒' })).toContainText('合成演示记录，不能用于真实关联修复')
    await expect(page.getByRole('radio', { name: '病案核对', exact: true })).toBeChecked()
    const first = images.getByRole('group', { name: '有效影像列表' }).getByRole('button').first()
    await expect(first).toBeVisible()
    await expect(first).toContainText('病案首页')
    await expect(first).toContainText('影像 #1')
    await expect(first).toContainText('未迁移')
    expect(imageRequests).toBe(0)
    const row = (await first.boundingBox())!
    await page.screenshot({ path: test.info().outputPath('directory.png'), animations: 'disabled' })
    expect.soft(row.width).toBeGreaterThan(workspace.width * 0.9)
    expect.soft(row.y).toBeLessThan(height)
    expect.soft(await page.getByRole('separator', { name: '调整影像列表宽度' }).count()).toBe(0)
    expect.soft(await page.locator('.relation-workbench .mrr-page-header').count()).toBe(1)
    await expect(page.locator('.relation-workbench .mrr-page-header')).toBeVisible()
    const review = nav.getByRole('button', { name: '影像核对', exact: true })
    await expect(review).toHaveAttribute('aria-pressed', 'true')
    await expect(header.getByRole('link', { name: '浏览影像' })).toHaveAttribute('href', '/archive?sjh=90000001')

    await first.press('Enter')
    const image = images.getByAltText('待核对影像')
    await expect.poll(() => image.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
    const viewport = (await images.getByRole('region', { name: '原图滚动查看区' }).boundingBox())!
    await page.screenshot({ path: test.info().outputPath('reader.png'), animations: 'disabled' })
    await test.info().attach('layout', { body: JSON.stringify({ width, row, viewport }), contentType: 'application/json' })
    const tools = (await images.getByRole('group', { name: '原图显示控制' }).boundingBox())!
    expect(tools.y).toBeGreaterThanOrEqual(viewport.y + viewport.height - 1)
    expect.soft(viewport.y).toBeLessThan(height * 0.5)
    expect.soft(Math.min(height - viewport.y, viewport.height)).toBeGreaterThanOrEqual(height * 0.53)
    await nav.getByRole('button', { name: '病案资料' }).press('Enter')
    await expect(counts).toBeVisible()
    const navBox = (await nav.boundingBox())!
    expect(navBox.y + navBox.height).toBeLessThanOrEqual((await counts.boundingBox())!.y)
    await expect(page.getByRole('heading', { name: '跨表字段对比' })).toBeVisible()
    await expect(page.getByRole('tab', { name: '统计记录 (1)' })).toBeVisible()
    await review.press('Enter')
    await expect(image).toBeVisible()
    await expect(page.getByRole('separator', { name: '调整影像列表宽度' })).toBeVisible()
    await page.evaluate(async () => {
      for (let frame = 0; frame < 5; frame++) {
        await new Promise(requestAnimationFrame)
      }
    })
    expect(resizeErrors).toEqual([])
    await expect(page.getByRole('region', { name: '影像核对分区' })).toBeFocused()
    await expect(page).toHaveURL(/\/archive-workbench$/)
    expect(detailRequests).toBe(1)
    expect(imageRequests).toBe(1)
    await images.getByRole('button', { name: '关闭原图' }).press('Enter')
    await expect(image).toHaveCount(0)
    await expect(first).toBeFocused({ timeout: 2000 })
    expect((await first.boundingBox())!.width).toBeGreaterThan(workspace.width * 0.9)
    await header.getByRole('button', { name: '更换病案' }).press('Enter')
    await expect(page.getByRole('button', { name: '查看病案主档 1 的关系' })).toBeFocused()
    await search.fill('26070001')
    await expect(nav).toHaveCount(0)
    await expect(header).toHaveCount(0)
  })
}

test('窄屏主档编号随字段整体换行，不挤出操作', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    layout: { enableMobileAdaptation: true },
  })))
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  const header = page.locator('.archive-header-card')
  await expect(header).toBeVisible()
  for (const field of ['病案号（BAH）：26070000', '上架号（SJH）：90000001']) {
    const item = header.getByText(field, { exact: true })
    await expect(item).toBeVisible()
    expect(await item.evaluate(el => el.getBoundingClientRect().height <= Number.parseFloat(getComputedStyle(el).lineHeight) + 1)).toBe(true)
  }
  await expect(page.getByRole('navigation', { name: '病案详情分区' })).toBeVisible()
  await expect(header.getByRole('link', { name: '浏览影像' })).toBeVisible()
  expect(await header.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await page.setViewportSize({ width: 320, height: 844 })
  const nav = page.getByRole('navigation', { name: '病案详情分区' })
  await expect(nav.getByRole('button')).toHaveCount(4)
  await expect(page.getByRole('group', { name: '有效影像列表' })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('directory-320.png'), animations: 'disabled', fullPage: true })
  await nav.getByRole('button', { name: '病案资料' }).press('Enter')
  const department = page.getByRole('region', { name: '病案资料分区' }).getByText('登记科室：心内科')
  await expect(department).toBeVisible()
  expect(await department.evaluate(el => el.getBoundingClientRect().height <= Number.parseFloat(getComputedStyle(el).lineHeight) + 1)).toBe(true)
  await nav.getByRole('button', { name: '影像核对' }).press('Enter')
  await page.getByRole('group', { name: '有效影像列表' }).getByRole('button').last().press('Enter')
  await expect.poll(() => page.getByAltText('待核对影像').evaluate((image: HTMLImageElement) => image.naturalWidth)).toBeGreaterThan(0)
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  // 阅读区自动滚动时，跨帧的视口坐标不可直接比较。
  const steps = page.getByRole('button', { name: /^(上一张|下一张)$/ })
  await expect(steps).toHaveCount(2)
  const [prev, next] = await steps.evaluateAll(nodes => nodes.map(node => node.getBoundingClientRect().y))
  expect(prev).toBeCloseTo(next, 0)
  await page.screenshot({ path: test.info().outputPath('reader-320.png'), animations: 'disabled', fullPage: true })
  await page.getByRole('button', { name: '关闭原图' }).press('Enter')
  await expect(page.getByRole('group', { name: '有效影像列表' }).getByRole('button').last()).toBeFocused()
  await expect.poll(() => nav.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

async function openLongDirectory(page: Page) {
  const rows = Array.from({ length: 50 }, (_, index) => ({
    id: index + 1,
    archiveId: 1,
    pages: index + 1,
    uploadFlag: 1,
    btype: 1,
  }))
  await page.route('**/api/v1/system/data-relations/archives/1/scans?*', route => route.fulfill({
    json: { code: 200, data: { archiveId: 1, rows, nextCursor: null } },
  }))
  await page.route('**/img/content/**', route => route.fulfill({
    contentType: 'image/svg+xml',
    body: '<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><text y="20">MOCK</text></svg>',
  }))
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  const entries = page.getByRole('group', { name: '有效影像列表' }).getByRole('button')
  await expect(entries).toHaveCount(50)
  return entries
}

for (const [width, height] of [[1440, 900], [320, 844]] as const) {
  test(`长目录单步离开侧栏，关闭回到原行（${width}px）`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.setViewportSize({ width, height })
    await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      layout: { enableMobileAdaptation: true },
    })))
    const entries = await openLongDirectory(page)
    const first = entries.first()
    const stops = () => entries.evaluateAll(nodes => nodes.filter(node => node.tabIndex === 0).map(node => node.dataset.scanId))
    expect(await stops()).toHaveLength(50)
    if (width === 320) { await first.click() }
    else { await first.press('Enter') }
    await expect(first).toHaveAttribute('aria-pressed', 'true')
    await expect(first).toBeInViewport({ ratio: 0.95 })
    const viewport = page.getByRole('region', { name: '原图滚动查看区' })
    await expect(viewport).toBeVisible()
    await page.screenshot({ path: test.info().outputPath('long-reader.png'), animations: 'disabled' })
    await expect(viewport).toBeInViewport({ ratio: 0.6, timeout: 2000 })
    expect(await stops()).toEqual(['1'])
    await expect(first).toBeFocused()
    await page.keyboard.press('ArrowDown')
    await expect(entries.nth(1)).toBeFocused()
    expect(await stops()).toEqual(['2'])
    await page.keyboard.press('Home')
    await expect(first).toBeFocused()
    await expect(first).toHaveAttribute('aria-pressed', 'true')
    const close = page.getByRole('button', { name: '关闭原图' })
    for (let step = 0; step < 5; step++) {
      await page.keyboard.press('Tab')
      if (await close.evaluate(el => document.activeElement === el)) { break }
    }
    await expect(close).toBeFocused({ timeout: 1000 })
    await page.keyboard.press('Enter')
    await expect(first).toBeFocused()
    expect(await stops()).toHaveLength(50)
    await entries.first().press('End')
    await expect(entries.last()).toHaveAttribute('aria-pressed', 'true')
    await expect(entries.last()).toBeFocused()
    await expect(entries.last()).toBeInViewport({ ratio: 0.95 })
    await page.getByRole('button', { name: '关闭原图' }).press('Enter')
    await expect(entries.last()).toBeFocused()
    await expect(entries.last()).toBeInViewport({ ratio: 0.95 })
    await expect(entries.last()).toHaveAttribute('aria-pressed', 'false')
  })
}

test('同名同号双主档：键盘进入、切任务保留阅片，换案回焦且不串图', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  const candidates = [
    { id: 1, bah: '26070000', sjh: '90000001', patientName: '演示患者甲', department: '心内科', matchType: 'EXACT', scanCount: 2 },
    { id: 2, bah: '26070000', sjh: '90000002', patientName: '演示患者甲', department: '心内科', matchType: 'FORMAT_ONLY', scanCount: 1 },
  ]
  let searches = 0
  const details: number[] = []
  const originals: string[] = []
  await page.route('**/api/v1/system/data-relations/archives/search?*', (route) => {
    searches++
    return route.fulfill({ json: { code: 200, data: candidates } })
  })
  await page.route(/\/system\/data-relations\/archives\/[12]$/, (route) => {
    const id = Number(route.request().url().split('/').pop())
    details.push(id)
    return route.fulfill({ json: { code: 200, data: {
      archive: candidates[id - 1],
      statistics: [],
      boxes: [],
      patients: [],
      comparisons: [],
      scanSamples: [],
      scanSummary: {},
      warnings: ['合成警告：请核对上架号'],
    } } })
  })
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname
    if (path.includes('/img/content/')) {
      originals.push(path)
    }
  })
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  const first = page.getByRole('button', { name: '查看病案主档 1 的关系' })
  const second = page.getByRole('button', { name: '查看病案主档 2 的关系' })
  await expect(first).toContainText('90000001')
  await expect(second).toContainText('90000002')
  await expect(second).toContainText('格式差异')
  await first.focus()
  await page.screenshot({ path: test.info().outputPath('same-name-candidates.png'), animations: 'disabled' })
  await expect(first).toHaveAccessibleName('查看病案主档 1 的关系')
  await expect(second).toHaveAccessibleName('查看病案主档 2 的关系')
  await expect(first).toHaveAccessibleDescription(/上架号\s*90000001.*精确匹配/, { timeout: 2000 })
  await expect(second).toHaveAccessibleDescription(/上架号\s*90000002.*格式差异/)
  const shelf = second.getByText('90000002', { exact: true })
  const bah = second.getByText('26070000', { exact: true })
  const size = (el: Element) => Number.parseFloat(getComputedStyle(el).fontSize)
  expect(await shelf.evaluate(size)).toBeGreaterThanOrEqual(await bah.evaluate(size))
  expect(await shelf.evaluate(el => Number(getComputedStyle(el).fontWeight))).toBeGreaterThanOrEqual(600)
  expect(details).toEqual([])
  await first.press('Enter')
  const identity = page.locator('.archive-header-card')
  await expect(identity).toContainText('90000001')
  await expect(search).toBeVisible()
  await expect(search).toHaveValue('26070000')
  const section = page.getByRole('region', { name: '影像核对分区' })
  const image = page.getByAltText('待核对影像')
  const list = section.getByRole('group', { name: '有效影像列表' })
  await expect(list).toBeVisible()
  expect(originals).toHaveLength(0)
  await list.getByRole('button').first().press('Enter')
  await expect.poll(() => image.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  const url = await image.getAttribute('src')
  await page.getByRole('button', { name: '放大', exact: true }).click()
  const nav = page.getByRole('navigation', { name: '病案详情分区' })
  for (const [title, key] of [['文件完整性', 'manifest'], ['修复工单', 'repairs'], ['病案资料', 'records'], ['影像核对', 'images']]) {
    const action = nav.getByRole('button', { name: title, exact: true })
    await action.press('Enter')
    await expect(action).toHaveAttribute('aria-pressed', 'true')
    await expect(page.locator(`[data-archive-section="${key}"]`)).toBeFocused()
    await expect(page.locator('[data-archive-section]:visible')).toHaveCount(1)
    if (key === 'records') {
      await expect(page.getByRole('heading', { name: '跨表字段对比' })).toBeVisible()
      await expect(page.getByRole('region', { name: '关联记录分区' })).toBeVisible()
    }
    else {
      await expect(page.getByRole('region', { name: '病案核对提醒' })).toContainText('页码分项未知')
    }
    await expect(page.getByText('合成警告：请核对上架号')).toBeVisible()
    await expect(identity).toContainText('90000001')
  }
  await expect(image).toHaveAttribute('src', url!)
  await expect(section.getByText('125%', { exact: true })).toBeVisible()
  expect(originals).toHaveLength(1)
  await page.getByRole('button', { name: '更换病案' }).press('Enter')
  await expect(first).toBeFocused()
  await expect(search).toHaveValue('26070000')
  await expect(image).toHaveCount(0)
  await expect(identity).toHaveCount(0)
  await second.press('Enter')
  await expect(identity).toContainText('90000002')
  await expect(identity).toContainText('格式差异')
  await expect(identity).not.toContainText('90000001')
  await expect(section).toBeVisible()
  await expect(image).toHaveCount(0)
  expect(searches).toBe(1)
  expect(details).toEqual([1, 2])
  await expect(page).toHaveURL(/\/archive-workbench$/)
})

test('分区页签独立吸顶，切换分区不整页跳动', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  await expect(page.locator('.archive-header-card')).toBeVisible()
  const nav = page.getByRole('navigation', { name: '病案详情分区' })
  const bar = page.locator('.archive-section-bar')
  await expect(bar).toHaveCSS('position', 'sticky')
  await expect(page.locator('.archive-header-card').getByRole('navigation', { name: '病案详情分区' })).toHaveCount(0)
  const before = await page.evaluate(() => Math.round(window.scrollY))
  await nav.getByRole('button', { name: '病案资料', exact: true }).press('Enter')
  await expect(page.getByRole('region', { name: '记录观测概况' })).toBeVisible()
  await expect(page.getByRole('region', { name: '页码复核' })).toBeVisible()
  await page.waitForTimeout(350)
  expect(await page.evaluate(() => Math.round(window.scrollY))).toBe(before)
  await nav.getByRole('button', { name: '文件完整性', exact: true }).press('Enter')
  await expect(page.getByRole('region', { name: '文件完整性分区' })).toBeVisible()
  await page.waitForTimeout(350)
  await page.setViewportSize({ width: 1440, height: 600 })
  await page.evaluate(() => window.scrollTo(0, 800))
  await expect.poll(() => bar.evaluate(el => Math.round(el.getBoundingClientRect().top))).toBe(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('病案资料逐行显示三表编号核对，歧义主档不提供按上架号跳转', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const codes = { bah: '26070000', sjh: '90000001' }
  await page.route('**/api/v1/system/data-relations/archives/1', route => route.fulfill({
    json: { code: 200, data: {
      archive: { id: 1, ...codes, resolutionState: 'AMBIGUOUS' },
      statistics: [
        { id: 11, archiveId: 1, ...codes, identityState: 'REVIEW_REQUIRED' },
        { id: 12, archiveId: 1, ...codes, sjh: '090000002', identityState: 'CODE_CONFLICT' },
      ],
      boxes: [{ id: 21, archiveId: 1, ...codes, identityState: 'REVIEW_REQUIRED' }],
      scanSamples: [{ id: 31, archiveId: 1, ...codes, bah: '26070001', identityState: 'CODE_CONFLICT', uploadFlag: 0 }],
      scanSummary: {},
      comparisons: [],
      patients: [{ id: 8, ...codes, idcard: 'synthetic-private-id', name: '合成未确认姓名' }],
      warnings: ['主档编号未能唯一确认'],
    } },
  }))
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill(codes.bah)
  await search.press('Enter')
  await expect(page.getByRole('region', { name: '病案核对提醒' })).toContainText('主档编号未能唯一确认')
  await expect(page.getByRole('link', { name: '浏览影像' })).toHaveCount(0)
  await page.getByRole('navigation', { name: '病案详情分区' }).getByRole('button', { name: '病案资料' }).press('Enter')
  const records = page.getByRole('region', { name: '关联记录分区' })
  await records.getByRole('tab', { name: '患者住院记录' }).click()
  const candidates = records.getByRole('tabpanel').filter({ visible: true })
  await expect(candidates).toContainText('同病案号患者样本 (1)')
  await expect(candidates).toContainText(codes.sjh)
  await expect(candidates).not.toContainText('synthetic-private-id')
  await expect(candidates).not.toContainText('合成未确认姓名')
  for (const [tab, state, code] of [['统计记录 (2)', '编号冲突', '090000002'], ['装箱记录 (1)', '待核实', codes.sjh], ['扫描样本 (1)', '编号冲突', '已删除']]) {
    await records.getByRole('tab', { name: tab }).click()
    await expect(records.locator('tr:visible').filter({ hasText: state })).toContainText(code)
  }
})
