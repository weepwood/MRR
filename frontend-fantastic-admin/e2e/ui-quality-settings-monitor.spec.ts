import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { colorScheme: 'light', pageTitleStyle: 'card', enableMotion: false },
    menu: { mode: 'single' },
    layout: { enableMobileAdaptation: true },
  })))
  await page.setViewportSize({ width: 1440, height: 900 })
})

test('设置分组与真实未保存状态，窄屏保持表单及导航', async ({ page }) => {
  await page.goto('/settings?section=system')
  const summary = page.locator('.section-save-summary')
  await expect(summary).toContainText('已与服务器同步')
  await expect(page.locator('.settings-nav-heading')).toHaveText(['常规', '业务与档案', '安全与运行', '个性化'])
  const input = page.getByRole('textbox', { name: '系统名称', exact: true })
  const original = await input.inputValue()
  await input.fill('合成布局测试')
  await expect(summary).toContainText('有未保存的修改')
  await expect(summary).toContainText('1 项字段待保存')
  await page.setViewportSize({ width: 375, height: 812 })
  await expect(page.getByRole('combobox', { name: '设置分类' })).toBeVisible()
  await expect.poll(() => page.locator('.settings-layout').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await input.fill(original)
  await expect(summary).toContainText('已与服务器同步')
})

test('监控首次失败不冒充正常零值，恢复后显示真实结果', async ({ page }) => {
  let fail = true
  await page.route(/\/api\/v1\/system\/(?:database\/overview|data-quality\/(?:summary|issues))(?:\?|$)/, async (route) => {
    if (fail) {
      await route.fulfill({ status: 503, json: { code: 503, message: '合成监控故障' } })
    }
    else {
      await route.fallback()
    }
  })
  await page.goto('/monitoring')
  await expect(page.getByText('尚未取得数据库概览', { exact: true })).toBeVisible()
  await expect(page.getByText('尚未取得数据质量摘要', { exact: true })).toBeVisible()
  const card = page.locator('.mrr-metric-card').filter({ hasText: '严重数据异常' })
  await expect(card.locator('.mrr-metric-card__value')).toHaveText('—')
  await expect(page.getByRole('alert').filter({ hasText: '本次监控刷新未完整完成' })).toBeVisible()
  fail = false
  await page.getByRole('button', { name: '立即刷新' }).click()
  await expect(page.getByText('尚未取得数据库概览', { exact: true })).toHaveCount(0)
  await expect(page.getByText('尚未取得数据质量摘要', { exact: true })).toHaveCount(0)
})

test('响应分析锚点直达，运行数据晚到、刷新和页面重载不重复请求年度数据', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const pending = Promise.withResolvers<void>()
  let reads = 0
  await page.route('**/api/v1/system/database/overview*', async (route) => {
    await pending.promise
    await route.fallback()
  })
  await page.route('**/api/v1/response-metrics/analysis?*', async (route) => {
    reads++
    await route.fallback()
  })
  await page.goto('/monitoring#response-analysis')
  const region = page.locator('#response-analysis')
  const title = region.getByRole('heading', { name: '接口响应分析' })
  await expect(region).toBeFocused()
  await expect(title).toBeInViewport()
  await expect(region.locator('.response-summary')).toBeVisible()
  pending.resolve()
  const refresh = page.getByRole('button', { name: '立即刷新' })
  await expect(refresh).toBeEnabled()
  await expect(title).toBeInViewport()
  await refresh.click()
  await expect(refresh).toBeEnabled()
  expect(reads).toBe(1)
  await page.reload()
  await expect(region).toBeFocused()
  await expect(region.locator('.response-summary')).toBeVisible()
  await expect(title).toBeInViewport()
  expect(reads).toBe(2)
})

test('响应分析各宽度无页面溢出，刷新失败保留上次数据', async ({ page }) => {
  let fail = false
  await page.route('**/api/v1/response-metrics/analysis?*', async (route) => {
    if (fail) {
      await route.fulfill({ status: 503, json: { code: 503, message: '合成分析故障' } })
    }
    else {
      await route.fallback()
    }
  })
  await page.goto('/response-analysis')
  await expect(page).toHaveURL(/\/monitoring#response-analysis$/)
  await expect(page.locator('.mrr-page-shell h1')).toHaveCount(1)
  await expect(page.getByRole('heading', { name: '应用运行状态' })).toBeVisible()
  const stack = page.locator('.analysis-stack')
  await expect(stack.getByRole('heading', { name: '接口响应分析' })).toBeInViewport()
  await expect(stack.locator('canvas').first()).toBeVisible()
  const previous = await stack.locator('.response-summary dd').first().textContent()
  for (const width of [1920, 1440, 1024, 768, 390, 375]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => page.locator('.mrr-page-shell').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await expect.poll(() => stack.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  }
  fail = true
  await page.getByRole('button', { name: '刷新分析', exact: true }).click()
  await expect(page.getByText('刷新失败，保留上次响应分析结果。', { exact: true })).toBeVisible()
  await expect(stack.locator('.response-summary dd').first()).toHaveText(previous!)
  fail = false
  await page.getByRole('button', { name: '重试分析' }).click()
  await expect(page.getByText('刷新失败，保留上次响应分析结果。', { exact: true })).toHaveCount(0)
})

test('科室配色服务器保存失败只标记本地保存，可显式重试', async ({ page }) => {
  let failed = true
  let writes = 0
  await page.route(/\/api\/v1\/settings(?:\?.*)?$/, async (route) => {
    if (route.request().method() === 'GET') {
      await route.fulfill({ json: { code: 200, data: { archiveDepartmentThemes: JSON.stringify([{ department: '合成测试科室', folderColor: '#123456', stripColor: '#654321' }]) } } })
    }
    else {
      await route.fallback()
    }
  })
  await page.route('**/api/v1/settings/archiveDepartmentThemes', async (route) => {
    if (route.request().method() !== 'PUT') {
      await route.fallback()
      return
    }
    writes++
    await route.fulfill(failed
      ? { status: 503, json: { code: 503, message: '合成保存失败' } }
      : { json: { code: 200, data: null } })
  })
  await page.goto('/settings?section=department')
  const status = page.locator('.settings-actions .save-status')
  await expect(status).toContainText('科室配色已与服务器同步')
  await page.getByRole('textbox', { name: '档案袋主色值' }).first().fill('#abcdef')
  const save = page.getByRole('button', { name: '保存科室配色' })
  await save.click()
  await expect(status).toContainText('服务器保存失败 · 已保留本地配色')
  await expect(save).toBeEnabled()
  expect(writes).toBe(1)
  failed = false
  await save.click()
  await expect(status).toContainText('科室配色已与服务器同步')
  expect(writes).toBe(2)
})

test('装箱编辑共用双列排版，窄屏保持单列和完整备注', async ({ page }) => {
  await page.goto('/archive-boxes')
  await page.getByRole('button', { name: '新增', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增装箱记录' })
  const form = dialog.locator('.mrr-edit-form')
  await expect.poll(() => form.evaluate(el => getComputedStyle(el).gridTemplateColumns.split(' ').length)).toBe(2)
  await page.setViewportSize({ width: 375, height: 812 })
  await expect.poll(() => form.evaluate(el => getComputedStyle(el).gridTemplateColumns.split(' ').length)).toBe(1)
  await expect.poll(() => form.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await expect(dialog.getByRole('textbox', { name: '备注' })).toBeVisible()
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).not.toBeVisible()
})

test('响应分析概览与慢接口排行可双向定位，不更改监控路由', async ({ page }) => {
  await page.goto('/response-analysis')
  const region = page.locator('#response-analysis')
  await region.getByRole('button', { name: '慢接口排行', exact: true }).click()
  await expect(region.locator('.slow-endpoint-card')).toBeFocused()
  await expect(region.getByRole('heading', { name: '慢接口排行', exact: true })).toBeInViewport()
  await region.getByRole('button', { name: '返回分析概览' }).click()
  await expect(region.locator('.response-trend-card')).toBeFocused()
  await expect(region.getByRole('heading', { name: '接口响应分析' })).toBeInViewport()
  await expect(page).toHaveURL(/\/monitoring#response-analysis$/)
})

test('响应分析窄屏初次显示最近一周，方向键和首尾键可定位日期', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 844 })
  await page.goto('/response-analysis')
  const scroll = page.locator('.heatmap-scroll')
  const days = scroll.locator('button.heatmap-cell')
  await expect(days).toHaveCount(365)
  await expect.poll(() => scroll.evaluate(el => el.scrollWidth - el.clientWidth - el.scrollLeft)).toBeLessThan(2)
  await page.setViewportSize({ width: 320, height: 844 })
  await expect.poll(() => scroll.evaluate(el => el.scrollWidth - el.clientWidth - el.scrollLeft)).toBeLessThan(2)
  await expect(scroll.locator('button[tabindex="0"]')).toHaveCount(1)
  await days.last().press('ArrowLeft')
  await expect(days.nth(357)).toBeFocused()
  await days.nth(357).press('Home')
  await expect(days.first()).toBeFocused()
  await days.first().press('End')
  await expect(days.last()).toBeFocused()
})

test('慢接口按各自的服务端耗时样本数区分缺测与零值', async ({ page }) => {
  await page.route('**/api/v1/response-metrics/analysis?*', async (route) => {
    const row = { method: 'GET', requestCount: 1, errorCount: 0, avgClientDurationMs: 1, p95ClientDurationMs: 1, avgServerDurationMs: 0 }
    await route.fulfill({ json: { code: 200, data: {
      overview: { totalRequests: 1, serverDurationSampleCount: 1, frontendSampleCount: 2, avgServerDurationMs: 0, successRate: 100, p95ClientDurationMs: 1 },
      trend: [],
      slowEndpoints: [
        { ...row, routePattern: '/synthetic/missing', serverDurationSampleCount: 0 },
        { ...row, routePattern: '/synthetic/zero', serverDurationSampleCount: 1 },
      ],
    } } })
  })
  await page.goto('/monitoring#response-analysis')
  const rows = page.locator('#response-analysis .el-table__body tr')
  await expect(rows.filter({ hasText: '/synthetic/missing' }).locator('td').last()).toHaveText('—')
  await expect(rows.filter({ hasText: '/synthetic/zero' }).locator('td').last()).toHaveText('0 ms')
})
