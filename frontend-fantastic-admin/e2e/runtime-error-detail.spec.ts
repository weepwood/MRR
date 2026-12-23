import { expect, test } from '@playwright/test'

test('运行错误详情拒绝错位响应、可重试且关闭后清除旧详情', async ({ page }) => {
  let attempt = 0
  await page.route('**/api/v1/system-errors/1', async (route) => {
    attempt++
    if (attempt === 1) {
      await route.fulfill({ json: { code: 200, data: { id: 2, errorId: 'DEMO-ERR-002', stackTrace: 'OTHER-SYNTHETIC-STACK' } } })
      return
    }
    await route.fallback()
  })
  await page.goto('/runtime-errors')
  const first = page.getByRole('row').filter({ hasText: 'DEMO-ERR-001' })
  await first.getByRole('button', { name: '详情', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '运行错误详情' })
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(dialog.locator('.el-dialog__footer')).toHaveCount(0)
  await expect(dialog.getByText('无法读取运行错误详情，请重试')).toBeVisible()
  await expect(dialog.getByText('OTHER-SYNTHETIC-STACK')).toHaveCount(0)
  await dialog.getByRole('button', { name: /重试/ }).click()
  await expect(dialog.getByText('合成异常摘要：无真实运行堆栈')).toBeVisible()
  await expect(dialog.getByText('DEMO-ERR-001', { exact: true })).toBeVisible()
  await expect(dialog.locator('.mrr-status-tag--danger')).toHaveText('ERROR')
  await page.keyboard.press('Escape')
  await expect(dialog).not.toBeVisible()
  await page.getByRole('row').filter({ hasText: 'DEMO-ERR-002' }).getByRole('button', { name: '详情', exact: true }).click()
  await expect(dialog.getByText('DEMO-ERR-002', { exact: true })).toBeVisible()
  await expect(dialog.getByText('DEMO-ERR-001', { exact: true })).toHaveCount(0)
  expect(attempt).toBe(2)
})

test('运行错误概览故障不阻塞列表，独立重试恢复指标', async ({ page }) => {
  let releaseOverview!: () => void
  const overviewGate = new Promise<void>((resolve) => { releaseOverview = resolve })
  let fail = true
  let listRequests = 0
  await page.route(/\/api\/v1\/system-errors(?:\?|$)/, async (route) => {
    listRequests++
    await route.fallback()
  })
  await page.route('**/api/v1/system-errors/overview', async (route) => {
    await overviewGate
    if (fail) {
      await route.fulfill({ status: 503, json: { code: 503, message: 'synthetic overview outage' } })
      return
    }
    await route.fallback()
  })
  await page.goto('/runtime-errors')
  const overview = page.getByRole('region', { name: '运行错误概览' })
  try {
    await expect(page.getByRole('row').filter({ hasText: 'DEMO-ERR-001' })).toBeVisible()
    await expect(overview.getByText('—', { exact: true })).toHaveCount(4)
  }
  finally {
    releaseOverview()
  }
  await expect(page.getByText('概览加载失败，不影响错误列表。')).toBeVisible()
  await expect(page.getByRole('row').filter({ hasText: 'DEMO-ERR-001' })).toBeVisible()
  const previousListRequests = listRequests
  fail = false
  await page.getByRole('button', { name: '重试概览' }).click()
  await expect(page.getByText('概览加载失败，不影响错误列表。')).toHaveCount(0)
  await expect(overview.getByText('—', { exact: true })).toHaveCount(0)
  expect(listRequests).toBe(previousListRequests)
})

test('运行错误折叠筛选显示已应用级别，草稿和重置不混淆', async ({ page }) => {
  await page.goto('/runtime-errors')
  const panel = page.locator('.runtime-errors-page')
  const summary = panel.locator('.mrr-filter-bar__summary')
  await expect(panel.getByText('DEMO-ERR-001', { exact: true })).toBeVisible()
  await panel.getByRole('button', { name: /点击仅看 WARN/ }).click()
  await expect(summary).toContainText('列表已应用 1 项高级条件 · WARN')
  await panel.locator('.mrr-filter-bar__disclosure').click()
  await panel.locator('.el-select').filter({ has: page.getByRole('combobox', { name: '级别' }) }).locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: 'ERROR', exact: true }).click()
  await expect(summary).toContainText('WARN · 当前高级条件与列表结果不同')
  await panel.getByRole('button', { name: /点击仅看 ERROR/ }).click()
  await expect(summary).toHaveText('列表已应用 1 项高级条件 · ERROR')
  await panel.getByRole('button', { name: '重置', exact: true }).click()
  await expect(summary).toHaveCount(0)
})

test('运行错误自动刷新失败保留列表，恢复后清除旧数据提示', async ({ page }) => {
  await page.clock.install()
  await page.goto('/runtime-errors')
  const row = page.getByRole('row').filter({ hasText: 'DEMO-ERR-001' })
  await expect(row).toBeVisible()
  const outage = /\/api\/v1\/system-errors(?:\?|$)/
  await page.route(outage, route => route.fulfill({ json: { code: 500, message: '合成错误列表故障' } }))
  await page.clock.fastForward(30_100)
  const stale = page.getByText('列表自动刷新失败，显示上次成功的数据。')
  await expect(stale).toBeVisible()
  await expect(row).toBeVisible()
  await page.unroute(outage)
  await page.clock.fastForward(30_100)
  await expect(stale).toHaveCount(0)
  await expect(row).toBeVisible()
})
