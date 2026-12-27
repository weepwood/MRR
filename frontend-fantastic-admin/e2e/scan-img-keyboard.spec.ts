import type { Locator, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

/**
 * 影像查询页（/idcard，身份证仅在当前页面内存）的键盘可达性。
 *
 * 数据来自 src/mock/scan-img.ts 的合成病案：
 * - 00800001（区间内，14 张，自动选中）、00800002（区间内，6 张）、00900001（区间外）；
 * - 只用了前 4 个类型，按页码轮转：01 类为 P1/P5/P9/P13，02 类为 P2/P6/P10/P14；
 * - 其余 11 个类型计数为 0。
 */
const ID_CARD = '000000200001010001'
const EMPTY_ID_CARD = '000000200001010002'

async function tabTo(page: Page, target: Locator) {
  await expect(target).toBeVisible()
  for (let step = 0; step < 60; step++) {
    if (await target.evaluate(element => element === document.activeElement)) {
      return
    }
    await page.keyboard.press('Tab')
  }
  await expect(target).toBeFocused()
}

function record(page: Page, bah: string) {
  return page.locator('.id-result-item').filter({ hasText: bah })
}

function typeButton(page: Page, label: RegExp) {
  return page.locator('.type-list').getByRole('button', { name: label })
}

async function submitIdCard(page: Page, idCard: string) {
  await page.goto('/idcard')
  await page.getByRole('textbox', { name: '患者身份证号' }).fill(idCard)
  const lookup = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/api/v1/search/getBAHByID'))
  await page.getByRole('button', { name: '查询病案', exact: true }).click()
  const request = await lookup
  expect(request.method()).toBe('POST')
  expect(new URL(request.url()).search).toBe('')
  expect(request.postDataJSON()).toEqual({ idCard })
  await expect(page).toHaveURL(/\/idcard$/)
  expect(page.url()).not.toContain(idCard)
}

async function openPage(page: Page) {
  await submitIdCard(page, ID_CARD)
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
  // 首个区间内病案自动选中并加载
  await expect(record(page, '00800001')).toHaveAttribute('aria-current', 'true')
  await expect(page.locator('.thumb-item')).toHaveCount(14)
}

test('病案列表：区间内可用键盘切换，区间外不可聚焦也不可选', async ({ page }) => {
  await openPage(page)

  const outOfRange = record(page, '00900001')
  await expect(outOfRange).toHaveAttribute('tabindex', '-1')
  await expect(outOfRange).toHaveAttribute('aria-disabled', 'true')

  const second = record(page, '00800002')
  await expect(second).toHaveAttribute('tabindex', '0')
  await tabTo(page, second)
  await expect(second).toHaveCSS('outline-style', 'solid')
  await page.keyboard.press('Enter')

  await expect(second).toHaveAttribute('aria-current', 'true')
  await expect(record(page, '00800001')).not.toHaveAttribute('aria-current', 'true')
  await expect(page.locator('.thumb-item')).toHaveCount(6)

  // 区间外病案即使被程序聚焦，按键与点击也不切换
  await outOfRange.focus()
  await page.keyboard.press('Enter')
  await outOfRange.click({ force: true })
  await expect(second).toHaveAttribute('aria-current', 'true')
  await expect(outOfRange).not.toHaveAttribute('aria-current', 'true')
})

test('类型筛选：原生按钮可用空格切换，计数为 0 的类型被禁用', async ({ page }) => {
  await openPage(page)

  const all = typeButton(page, /^全部/)
  await expect(all).toHaveAttribute('aria-pressed', 'true')

  const emptyType = typeButton(page, /^15-分娩记录/)
  await expect(emptyType).toBeDisabled()

  const progressNotes = typeButton(page, /^02-病程录/)
  await expect(progressNotes).toBeEnabled()
  await tabTo(page, progressNotes)
  await expect(progressNotes).toHaveCSS('outline-style', 'solid')
  await page.keyboard.press('Space')

  await expect(progressNotes).toHaveAttribute('aria-pressed', 'true')
  await expect(all).toHaveAttribute('aria-pressed', 'false')
  await expect(page.locator('.thumb-item')).toHaveCount(4)
  await expect(page.getByRole('button', { name: '第 2 页 02-病程录', exact: true })).toBeVisible()

  // “全部”在 DOM 中位于当前焦点之前，直接聚焦后用 Enter 触发
  await all.focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.thumb-item')).toHaveCount(14)
})

for (const mode of ['缩略图', '列表'] as const) {
  test(`${mode}视图：缩略图可用 Tab 聚焦并用 Enter / 空格选中`, async ({ page }) => {
    await openPage(page)
    const modeButton = page.locator('.thumbs-toolbar').getByRole('button', { name: mode, exact: true })
    await modeButton.click()
    await expect(modeButton).toHaveAttribute('aria-pressed', 'true')

    const itemClass = mode === '缩略图' ? '.thumb-item' : '.thumb-row'
    await expect(page.locator(itemClass)).toHaveCount(14)

    const first = page.getByRole('button', { name: '第 1 页 01-病案首页', exact: true })
    const third = page.getByRole('button', { name: '第 3 页 03-手术记录', exact: true })
    const fourth = page.getByRole('button', { name: '第 4 页 04-术后病程录', exact: true })
    await expect(first).toHaveAttribute('aria-current', 'true')

    await tabTo(page, third)
    await expect(third).toHaveCSS('outline-style', 'solid')
    await page.keyboard.press('Enter')
    await expect(third).toHaveAttribute('aria-current', 'true')
    await expect(first).not.toHaveAttribute('aria-current', 'true')

    await tabTo(page, fourth)
    await page.keyboard.press('Space')
    await expect(fourth).toHaveAttribute('aria-current', 'true')
  })
}

test('无病案时显示空态，不渲染可聚焦的病案项', async ({ page }) => {
  await submitIdCard(page, EMPTY_ID_CARD)
  await expect(page.getByText('未查询到相关住院记录')).toBeVisible()
  await expect(page.locator('.id-result-item')).toHaveCount(0)
  await expect(page.getByText('请先选择左侧病案')).toBeVisible()
})

test('旧明文深链仍兼容POST，正常查询刷新与返回清除临时查询', async ({ page }) => {
  let lookups = 0
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.includes('/api/v1/search/getBAHByID')) {
      lookups++
    }
  })
  const legacyLookup = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/api/v1/search/getBAHByID'))
  await page.goto(`/idcard/${ID_CARD}`)
  expect((await legacyLookup).method()).toBe('POST')
  const resultTitle = page.getByRole('main').getByRole('heading', { level: 1, name: '病案图像查询结果' })
  await expect(resultTitle).toBeVisible()
  await expect(resultTitle).toBeFocused()
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
  await page.getByRole('button', { name: '返回查询', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '患者身份证号' })).toHaveValue('')
  await expect(page).toHaveURL(/\/idcard$/)
  expect(lookups).toBe(1)
  await expect(page.getByRole('textbox', { name: '患者身份证号' })).toBeFocused()

  await submitIdCard(page, ID_CARD)
  await expect(resultTitle).toBeFocused()
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
  await page.getByRole('button', { name: '返回查询', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '患者身份证号' })).toHaveValue('')
  await submitIdCard(page, ID_CARD)
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
  await page.reload()
  await expect(page.getByRole('textbox', { name: '患者身份证号' })).toHaveValue('')
  expect(lookups).toBe(3)
})

test('返回查询后忽略迟到的身份证响应，不继续请求旧病案影像', async ({ page }) => {
  let releaseLookup: () => void = () => {}
  const blocked = new Promise<void>((resolve) => { releaseLookup = resolve })
  let oldImageRequests = 0
  await page.route('**/api/v1/search/getBAHByID', async (route) => {
    if (route.request().postDataJSON().idCard === ID_CARD) {
      await blocked
      await route.fulfill({ json: { code: 200, data: [{ bah: '00800001' }] } })
    }
    else {
      await route.fulfill({ json: { code: 200, data: [] } })
    }
  })
  await page.route('**/api/v1/img/00800001', async (route) => {
    oldImageRequests++
    await route.fulfill({ json: { code: 200, data: [] } })
  })
  try {
    await submitIdCard(page, ID_CARD)
    const cancelled = page.waitForEvent('requestfailed', request => request.url().endsWith('/api/v1/search/getBAHByID'))
    await page.getByRole('button', { name: '返回查询', exact: true }).click()
    releaseLookup()
    await cancelled
    await page.getByRole('textbox', { name: '患者身份证号' }).fill(EMPTY_ID_CARD)
    await page.getByRole('button', { name: '查询病案', exact: true }).click()
    await expect(page.getByText('未查询到相关住院记录')).toBeVisible()
    expect(oldImageRequests).toBe(0)
  }
  finally {
    releaseLookup()
  }
})

test('查询区间和 OCR 说明可从键盘访问统一提示', async ({ page }) => {
  await openPage(page)
  for (const [selector, text] of [['.left-top h3 span', '查询 2018 - 2020 期间的住院记录'], ['.type-header h3 span', 'OCR分类，可能存在部分图片分类错误']]) {
    const trigger = page.locator(selector)
    await trigger.focus()
    await expect(trigger).toBeFocused()
    const tip = page.locator('.mrr-tooltip:visible').filter({ hasText: text })
    await expect(tip).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(tip).toBeHidden()
    await expect(trigger).toBeFocused()
  }
})

test('查询框说明两种长度并关联错误提示，回车可查询旧格式', async ({ page }) => {
  await page.goto('/idcard')
  const input = page.getByRole('textbox', { name: '患者身份证号' })
  await expect(input).toHaveAccessibleDescription(/15.*18/)
  await input.fill('123')
  await expect(input).toHaveAttribute('aria-invalid', 'true')
  await expect(page.getByRole('button', { name: '查询病案' })).toBeDisabled()
  const legacy = ID_CARD.slice(0, 15)
  await input.fill(legacy)
  await expect(input).toHaveAttribute('aria-invalid', 'false')
  const lookup = page.waitForRequest(request => request.url().endsWith('/api/v1/search/getBAHByID'))
  await input.press('Enter')
  expect((await lookup).postDataJSON()).toEqual({ idCard: legacy })
  await expect(page).toHaveURL(/\/idcard$/)
  await page.getByRole('button', { name: '返回查询' }).click()
  await expect(input).toBeFocused()
  await expect(input).toHaveValue('')
})

test('不同视口下病案和类型列表可操作，预览区保留可用空间', async ({ page }) => {
  await openPage(page)
  for (const [width, height] of [[390, 667], [760, 800], [1100, 720], [1440, 900]]) {
    await page.setViewportSize({ width, height })
    for (const selector of ['.id-results', '.type-list', '.main-view']) {
      const box = await page.locator(selector).boundingBox()
      expect(box!.height, selector).toBeGreaterThanOrEqual(selector === '.main-view' ? 220 : 44)
      expect(box!.x + box!.width).toBeLessThanOrEqual(width + 1)
      expect(box!.y + box!.height).toBeLessThanOrEqual(height + 1)
    }
  }
})

test('千页病案仅挂载窗口内的缩略图，末页、切换视图及键盘定位保持一致', async ({ page }) => {
  const data = Array.from({ length: 1000 }, (_, i) => ({
    id: i + 1,
    bah: '00800001',
    pages: i + 1,
    btype: i % 2 + 1,
    img_url: `data:image/svg+xml,%3Csvg xmlns="http://www.w3.org/2000/svg" width="30" height="40"%3E%3C/svg%3E#${i}`,
  }))
  await page.route('**/api/v1/img/00800001', route => route.fulfill({ json: { code: 200, data } }))
  await submitIdCard(page, ID_CARD)
  const thumbs = page.locator('.thumbs')
  const items = thumbs.locator('.thumb-item')
  await expect(items.first()).toHaveAttribute('aria-current', 'true')
  const mounted = await items.count()
  test.info().annotations.push({ type: 'mounted-thumbnails', description: String(mounted) })
  expect(mounted).toBeLessThan(40)
  await thumbs.evaluate((el) => { el.scrollTop = el.scrollHeight })
  const last = thumbs.locator('[data-index="999"]')
  await expect(last).toBeInViewport()
  await last.click()
  await expect(last).toHaveAttribute('aria-current', 'true')
  await page.getByRole('button', { name: '列表', exact: true }).click()
  await expect(last).toBeInViewport()
  expect(await thumbs.locator('.thumb-row').count()).toBeLessThan(40)
  await last.focus()
  await page.keyboard.press('ArrowUp')
  const previous = thumbs.locator('[data-index="998"]')
  await expect(previous).toBeFocused()
  await expect(previous).toHaveAttribute('aria-current', 'true')
  await page.getByRole('button', { name: '缩略图', exact: true }).click()
  await expect(previous).toBeInViewport()
  await record(page, '00800002').click()
  await expect(items).toHaveCount(6)
  await expect(items.first()).toBeInViewport()
})

test('兼容深链先清理地址再查一次，刷新不再恢复患者', async ({ page }) => {
  const requests: string[] = []
  page.on('request', (request) => {
    if (request.url().endsWith('/api/v1/search/getBAHByID')) { requests.push(request.method()) }
  })
  await page.goto(`/idcard/${ID_CARD}?legacy=1#detail`)
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
  await expect(page).toHaveURL(/\/idcard$/)
  await page.reload()
  await expect(page.getByRole('textbox', { name: '患者身份证号' })).toHaveValue('')
  expect(requests).toEqual(['POST'])
})

test('无效旧深链只清理地址，提交有效查询时才加载影像工作区', async ({ page }) => {
  let workspaceLoaded = false
  let lookups = 0
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.endsWith('/views/idcard/ScanWorkspace.vue')) { workspaceLoaded = true }
    if (request.url().includes('/api/v1/search/getBAHByID')) { lookups++ }
  })
  await page.goto('/idcard/invalid?source=legacy')
  await expect(page).toHaveURL(/\/idcard$/)
  await expect(page.getByText('旧查询链接无效，请重新输入身份证号')).toBeVisible()
  expect(lookups).toBe(0)
  expect(workspaceLoaded).toBe(false)
  await page.getByRole('textbox', { name: '患者身份证号' }).fill(ID_CARD)
  await page.getByRole('button', { name: '查询病案', exact: true }).click()
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
  expect(workspaceLoaded).toBe(true)
  expect(lookups).toBe(1)
  await expect(page).toHaveURL(/\/idcard$/)
})

test('页面隐藏进入历史缓存时撤下住院记录，恢复后可重新查询', async ({ page }) => {
  await openPage(page)
  await page.evaluate(() => {
    window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }))
    window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))
  })
  await expect(page.locator('.id-result-item')).toHaveCount(0)
  const input = page.getByRole('textbox', { name: '患者身份证号' })
  await expect(input).toHaveValue('')
  await input.fill(ID_CARD)
  await input.press('Enter')
  await expect(page.getByText('查询出 3 条患者记录')).toBeVisible()
})
