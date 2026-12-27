import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

async function expectMetricLabel(grid: Locator, name: string, scope: string) {
  const label = grid.getByText(name + scope, { exact: true })
  await expect(label).toBeVisible()
  // 允许标题和口径同排或分行，但「合计」不能拆开，括号内的短说明也要完整。
  await expect.poll(() => label.evaluate((el, split) => {
    const text = el.firstChild!
    const onOneLine = (start: number, end: number) => {
      const range = document.createRange()
      range.setStart(text, start)
      range.setEnd(text, end)
      const rects = Array.from(range.getClientRects())
      return rects.length > 0 && rects.every(rect => Math.abs(rect.top - rects[0].top) <= 1)
    }
    return onOneLine(0, split) && onOneLine(split, text.textContent!.length) && el.scrollWidth <= el.clientWidth + 1
  }, name.length)).toBe(true)
}

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { pageTitleStyle: 'card', colorScheme: 'light', enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
})

test('指标说明通过信息入口显示，不占第三行，键盘与鼠标均可使用', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/data-relations')
  const info = page.getByRole('button', { name: '查看关联键非空率（估算）说明' })
  const note = page.getByText('未知项不计入，未核实孤立或冲突', { exact: true })
  await expect(info).toBeVisible()
  await expect(page.locator('.mrr-metric-card__note, .mrr-metric-card__extra')).toHaveCount(0)
  await expect(note).not.toBeVisible()
  await info.hover()
  await expect(note).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(note).not.toBeVisible()
  await info.focus()
  await expect(note).toBeVisible()
  await info.press('Enter')
  await page.mouse.move(0, 0)
  await expect(note).toBeVisible()
  await info.press('Escape')
  await expect(note).not.toBeVisible()
  await expect(info).toBeFocused()
  const cards = page.locator('.mrr-metric-grid').first().locator('.mrr-metric-card')
  await expect.poll(() => cards.evaluateAll((els) => {
    const minimum = Number.parseFloat(getComputedStyle(els[0]).minHeight)
    return els.every(el => Math.abs(el.getBoundingClientRect().height - minimum) <= 1 && el.scrollWidth <= el.clientWidth + 1)
  })).toBe(true)

  // 首项会折成两行，第二项仍是单行；同排图标和数字应各自对齐。
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(cards).toHaveCount(4)
  await expectMetricLabel(cards.first(), '关联键非空率', '（估算）')
  await expect.poll(() => cards.evaluateAll(([first, second]) => {
    const positions = [first, second].map(card => ['icon', 'value'].map(slot =>
      card.querySelector(`.mrr-metric-card__${slot}`)!.getBoundingClientRect().top,
    ))
    return Math.max(...positions[0].map((top, index) => Math.abs(top - positions[1][index])))
  })).toBeLessThanOrEqual(1)
})

test('错误中心信息与整卡筛选互不干扰，运维查看日志不占第三行', async ({ page }) => {
  await page.goto('/runtime-errors')
  const action = page.getByRole('button', { name: '点击查看全部错误组' })
  const info = page.getByRole('button', { name: '查看累计错误组说明' })
  await expect(info).toBeVisible()
  let requests = 0
  await page.route('**/api/v1/system-errors?*', async (route) => {
    if (route.request().method() === 'GET' && new URL(route.request().url()).searchParams.has('level')) { requests++ }
    await route.fallback()
  })
  await info.click()
  await expect(page.getByText(/^累计 \d+ 次$/).filter({ visible: true })).toBeVisible()
  await expect(page.locator('button button')).toHaveCount(0)
  expect(requests).toBe(0)
  await info.press('Escape')
  await action.focus()
  await action.press('Enter')
  await page.getByRole('button', { name: '点击仅看 ERROR 错误组' }).click()
  await expect.poll(() => requests).toBeGreaterThan(0)
  await page.goto('/operations-center')
  await expect(page.getByRole('button', { name: '查看日志', exact: true })).toBeVisible()
  await expect(page.locator('.mrr-metric-card__extra')).toHaveCount(0)
  await page.getByRole('button', { name: '查看日志', exact: true }).click()
  await expect(page).toHaveURL(/\/logs(?:\?|$)/)
})

test('触屏信息入口可打开、关闭与外部关闭', async ({ browser, baseURL, storageState }) => {
  const context = await browser.newContext({ baseURL, storageState, hasTouch: true, viewport: { width: 375, height: 812 } })
  try {
    const page = await context.newPage()
    await isolateLocalVisualSettings(page)
    await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { enableMotion: false, pageTitleStyle: 'card' }, layout: { enableMobileAdaptation: true } })))
    await page.goto('/data-relations')
    const info = page.getByRole('button', { name: '查看关联键非空率（估算）说明' })
    const note = page.getByText('未知项不计入，未核实孤立或冲突', { exact: true })
    await info.tap()
    await expect(note).toBeVisible()
    await info.tap()
    await expect(note).not.toBeVisible()
    await info.tap()
    await expect(note).toBeVisible()
    await page.getByRole('heading', { name: '病案工作台' }).tap()
    await expect(note).not.toBeVisible()
  }
  finally {
    await context.close()
  }
})

for (const path of ['/statistics', '/statistics-detail', '/operations-center', '/oss-migration']) {
  test(`${path} 四项指标按实际空间成对换行，窄屏不裁切`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(path)
    const grid = page.locator('.mrr-metric-grid').first()
    const cards = grid.locator('.mrr-metric-card')
    await expect(cards).toHaveCount(4)
    const rows = () => cards.evaluateAll((nodes) => {
      const tops = nodes.map(el => Math.round(el.getBoundingClientRect().top))
      return [...new Set(tops)].map(y => tops.filter(top => top === y).length)
    })
    await expect.poll(rows).toEqual([4])
    // 同一视口换成较窄的工作区，覆盖展开导航或嵌入分栏的情形。
    await grid.evaluate(el => el.style.maxWidth = '800px')
    await expect.poll(rows).toEqual([2, 2])
    await grid.evaluate(el => el.style.removeProperty('max-width'))
    for (const width of [1100, 760, 390, 320]) {
      await page.setViewportSize({ width, height: 844 })
      await expect.poll(rows).toEqual(width === 320 ? [1, 1, 1, 1] : [2, 2])
      if (path === '/statistics-detail' && width === 390) {
        await expectMetricLabel(grid, '登记页数合计', '（全库）')
      }
      await expect.poll(() => cards.evaluateAll(nodes => nodes.every(node => node.scrollWidth <= node.clientWidth + 1
        && [...node.querySelectorAll('.mrr-metric-card__heading, .mrr-metric-card__value')].every(el => el.scrollWidth <= el.clientWidth + 1)))).toBe(true)
    }
  })
}

test('移动统计时间范围每个日期独占完整一行，大数值保留全部数字', async ({ page }) => {
  await page.route('**/api/v1/statistics/summary*', route => route.fulfill({ json: {
    code: 200,
    data: { total: { totalRecords: 31800000, totalPages: 123456789 }, uniqueBAHCount: 1000000, byType: [] },
  } }))
  await page.route('**/api/v1/statistics/date-summary*', route => route.fulfill({ json: {
    code: 200,
    data: [{ date: '2025-11-30', recordCount: 1, totalPages: 1 }, { date: '2026-12-27', recordCount: 2, totalPages: 2 }],
  } }))
  await page.goto('/statistics')
  const grid = page.getByRole('region', { name: '核心统计指标' })
  const range = grid.locator('.statistics-range-metric .mrr-metric-card__value')
  await expect(range).toHaveText('2025-11-30 至 2026-12-27')
  await expect(grid.getByText('123,456,789', { exact: true })).toBeVisible()
  for (const width of [390, 350, 321, 320]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => range.evaluate(el => Math.round(el.getBoundingClientRect().height / Number.parseFloat(getComputedStyle(el).lineHeight)))).toBe(2)
    await expect.poll(() => grid.locator('.mrr-metric-card__value').evaluateAll(nodes => nodes.length === 4
      && nodes.every(el => el.scrollWidth <= el.clientWidth + 1 && getComputedStyle(el).textOverflow !== 'ellipsis'))).toBe(true)
  }
})
