import { expect, test } from '@playwright/test'

const reply = (data: unknown) => ({ code: 200, message: 'success', data })

const runningBatch = {
  id: 'synthetic-running',
  status: 'RUNNING',
  afterId: 0,
  upperId: 9002,
  cursorId: 100,
  maxPages: 10000,
  dispatchedCount: 120,
  processedCount: 80,
  successCount: 78,
  failedCount: 2,
  autoAppliedCount: 0,
  reviewRequiredCount: 0,
  autoApply: false,
  reasonCode: '',
}

/**
 * 行操作里的「取消」是不可逆操作（批次进入 CANCEL 流程后无法恢复执行）。
 * 与导出取消、脏表单离开一致，执行前必须弹确认框；
 * 统一 catch 不得吞掉服务端错误信息（半夜排障需要线索）。
 */

test('取消运行中批次必须先确认，保持运行则不发请求', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  let cancelRequested = false
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/cancel') && route.request().method() === 'POST') {
      cancelRequested = true
      await route.fulfill({ json: reply({ ...runningBatch, status: 'CANCEL_REQUESTED' }) })
    }
    else {
      await route.fulfill({ json: reply([runningBatch]) })
    }
  })
  await page.goto('/ocr-batches', { waitUntil: 'domcontentloaded' })
  await expect(page.getByRole('cell', { name: 'synthetic-running', exact: true })).toBeVisible()

  await page.getByRole('row', { name: /synthetic-running/ }).getByRole('button', { name: '取消' }).click()

  // 确认框先出现，且此时还没有发出取消请求
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('取消后批次「synthetic-running」')
  expect(cancelRequested).toBe(false)

  // 选择保持运行：关闭确认框，不发出请求
  await dialog.getByRole('button', { name: '保持运行' }).click()
  await expect(dialog).not.toBeVisible()
  await page.waitForTimeout(500)
  expect(cancelRequested).toBe(false)

  // Narrow layout must still require the exact same confirmation.
  await page.setViewportSize({ width: 768, height: 900 })
  await page.getByRole('row', { name: /synthetic-running/ }).getByRole('button', { name: '更多操作' }).click()
  await page.getByRole('menuitem', { name: '取消', exact: true }).click()
  await dialog.getByRole('button', { name: '取消批次' }).click()
  await expect.poll(() => cancelRequested).toBe(true)
})

test('操作失败时展示服务端错误信息而不是泛化文案', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/cancel') && route.request().method() === 'POST') {
      await route.fulfill({ status: 500, json: { code: 500, message: 'OCR 服务中断（合成错误）', data: null } })
    }
    else {
      await route.fulfill({ json: reply([runningBatch]) })
    }
  })
  await page.goto('/ocr-batches', { waitUntil: 'domcontentloaded' })
  await expect(page.getByRole('cell', { name: 'synthetic-running', exact: true })).toBeVisible()

  await page.getByRole('row', { name: /synthetic-running/ }).getByRole('button', { name: '取消' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await dialog.getByRole('button', { name: '取消批次' }).click()

  await expect(page.getByText('OCR 服务中断（合成错误）')).toBeVisible({ timeout: 10_000 })
})

test('完整批次翻到末尾保留原表，空任务有反馈，返回批次后收起明细', async ({ page }) => {
  const cursors: string[] = []
  const rows = Array.from({ length: 20 }, (_, i) => ({
    ...runningBatch,
    id: `batch-${String(i + 1).padStart(2, '0')}`,
    status: 'SUCCESS',
  }))
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    const url = new URL(route.request().url())
    const jobs = url.pathname.endsWith('/jobs')
    const cursor = url.searchParams.get('after') ?? ''
    if (!jobs) { cursors.push(cursor) }
    await route.fulfill({ json: reply(jobs || cursor ? [] : rows) })
  })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/ocr-batches')
  const first = page.getByRole('row', { name: /batch-01/ })
  const next = page.getByRole('button', { name: '下一页批次' })
  await expect(first).toBeVisible()
  await next.press('Enter')
  await expect(page.getByRole('status').filter({ hasText: '已到最后一页' })).toBeVisible()
  await expect(next).toBeDisabled()
  await expect(page.getByRole('status').filter({ hasText: '已到最后一页' })).toBeFocused()
  await expect(first).toBeVisible()
  await expect(page.getByText('暂无批次记录，可在上方创建')).toHaveCount(0)
  const actions = first.getByRole('button', { name: '更多操作' })
  await actions.press('Enter')
  await page.getByRole('menuitem', { name: '查看明细与审核' }).press('Enter')
  const details = page.getByRole('region', { name: '批次任务与人工审核' })
  await expect(details).toBeInViewport()
  await expect(details.getByText('此批次暂无病案任务')).toBeVisible()
  await expect(details.getByText('batch-01', { exact: true })).toBeVisible()
  await expect(details.getByRole('combobox')).toHaveCount(0)
  await page.setViewportSize({ width: 320, height: 760 })
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true)
  await details.getByRole('button', { name: '返回批次列表' }).press('Enter')
  await expect(details).toHaveCount(0)
  await expect(actions).toBeFocused()
  expect(cursors).toEqual(['', 'batch-20'])
})

test('批次首次加载、读取失败与空结果使用明确的独立反馈', async ({ page }) => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  let attempts = 0
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    attempts++
    if (attempts === 1) {
      await gate
      await route.fulfill({ status: 503, json: { code: 503, message: '合成失败' } })
    }
    else {
      await route.fulfill({ json: reply([]) })
    }
  })
  await page.goto('/ocr-batches')
  await expect(page.getByLabel('内容加载中')).toBeVisible()
  release()
  await expect(page.getByText('批次读取失败，请稍后刷新')).toBeVisible()
  await expect(page.getByText('暂无批次记录，可在上方创建')).toHaveCount(0)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByText('暂无批次记录，可在上方创建')).toBeVisible()
})

test('OCR 回退预览使用共享弹窗，关闭不发出回退请求', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  const batch = { ...runningBatch, status: 'PAUSED', autoApply: true, autoAppliedCount: 1 }
  let previews = 0
  let writes = 0
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/rollback/preview')) {
      previews++
      await route.fulfill({ json: reply([{ auditId: 1, scanId: 9201, newType: 2, typeVersion: 1, eligible: true }]) })
    }
    else if (/\/rollback(?:\/v2)?$/.test(url.pathname)) {
      writes++
      await route.fulfill({ json: reply({ reverted: 1, skipped: 0, nextAfterAuditId: 1 }) })
    }
    else {
      await route.fulfill({ json: reply([batch]) })
    }
  })
  await page.goto('/ocr-batches')
  await page.getByRole('row', { name: /synthetic-running/ }).getByRole('button', { name: '更多操作' }).click()
  await page.getByRole('menuitem', { name: '回退预览', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '自动归类回退预览' })
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(dialog.getByRole('cell', { name: '9201', exact: true })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '回退本页可撤销项（最多 50 页）' })).toBeEnabled()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  expect(previews).toBe(1)
  expect(writes).toBe(0)
})

test('OCR 回退只提交当前展示页，冲突时不降级重试', async ({ page }) => {
  const batch = { ...runningBatch, status: 'PAUSED', autoApply: true, autoAppliedCount: 2 }
  const rows = [
    { auditId: 3, scanId: 9201, newType: 2, typeVersion: 9, eligible: true },
    { auditId: 8, scanId: 9302, newType: 3, typeVersion: 7, eligible: false },
  ]
  const writes: unknown[] = []
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (request.method() === 'POST') {
      writes.push({ path: url.pathname.split('/batches/')[1], body: request.postDataJSON() })
      await route.fulfill({ status: 409, json: { code: 409, message: '回退范围或状态已变化，请重新预览' } })
      return
    }
    await route.fulfill({ json: reply(url.pathname.endsWith('/rollback/preview') ? rows : [batch]) })
  })
  await page.goto('/ocr-batches')
  await page.getByRole('row', { name: /synthetic-running/ }).getByRole('button', { name: '更多操作' }).click()
  await page.getByRole('menuitem', { name: '回退预览', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '自动归类回退预览' })
  await expect(dialog.getByRole('cell', { name: '9302', exact: true })).toBeVisible()
  const rollback = dialog.getByRole('button', { name: '回退本页可撤销项（最多 50 页）' })
  await rollback.click()
  await expect(page.getByText('回退范围或状态已变化，请重新预览', { exact: true }).first()).toBeVisible()
  await expect(rollback).toBeDisabled()
  expect(writes).toEqual([{ path: 'synthetic-running/rollback/v2', body: { afterAuditId: 0, limit: 50, expectedRows: rows } }])
})

test('登记失败说明暂停原因，拒绝访问后清除批次，恢复权限可重新读取', async ({ page }) => {
  let denied = false
  await page.route('**/api/v1/ocr/batches**', async (route) => {
    if (denied) {
      await route.fulfill({ status: 403, json: { code: 403, message: '无权读取' } })
      return
    }
    await route.fulfill({ json: reply([{ ...runningBatch, status: 'PAUSED', reasonCode: 'REGISTRATION_FAILED' }]) })
  })
  await page.goto('/ocr-batches')
  const row = page.getByRole('row', { name: /synthetic-running/ })
  await expect(row).toContainText('任务登记失败')
  denied = true
  await page.getByRole('button', { name: '刷新首批' }).click()
  await expect(row).toHaveCount(0)
  await expect(page.getByText('会话或权限已失效，请核对权限后刷新')).toBeVisible()
  denied = false
  await page.getByRole('button', { name: '刷新首批' }).click()
  await expect(row).toBeVisible()
})

test('实际终态展示完成、部分成功和失败，不能再暂停或取消', async ({ page }) => {
  await page.route('**/api/v1/ocr/batches**', route => route.fulfill({
    json: reply(['SUCCESS', 'PARTIAL_SUCCESS', 'FAILED'].map((status, i) => ({
      ...runningBatch,
      id: `synthetic-end-${i}`,
      status,
      processedCount: 120,
      successCount: 120 - i * 60,
      failedCount: i * 60,
    }))),
  }))
  await page.goto('/ocr-batches')
  for (const [i, label] of ['已完成', '部分成功', '失败'].entries()) {
    const row = page.getByRole('row').filter({ hasText: `synthetic-end-${i}` })
    await expect(row.getByText(label, { exact: true })).toBeVisible()
    await expect(row.getByRole('button', { name: /暂停|取消|续跑/ })).toHaveCount(0)
  }
})
