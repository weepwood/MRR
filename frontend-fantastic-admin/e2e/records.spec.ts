import { expect, test } from '@playwright/test'
import JSZip from 'jszip'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('免登录模式下可以查看扫描记录详情', async ({ page }) => {
  await page.route('**/api/v1/scan/cursor/condition?**', async (route) => {
    await route.fulfill({
      contentType: 'application/json',
      json: {
        code: 200,
        message: 'success',
        data: {
          list: [
            {
              id: 1,
              bah: 'E2E-2026-001',
              brxh: 'P001',
              sjh: 'S001',
              filename: 'synthetic-record.pdf',
              btype: 1,
              pages: 3,
              openerNo: 'tester',
              folder: '/synthetic/e2e',
              migrationStatus: 'verified',
            },
          ],
          hasMore: false,
          size: 20,
        },
      },
    })
  })

  await page.goto('/records', { waitUntil: 'domcontentloaded' })

  await expect(page).toHaveURL(/\/records$/)
  await expect(page.getByRole('heading', { name: '扫描页数据' })).toBeVisible({ timeout: 20_000 })
  await expect(page.getByRole('cell', { name: 'E2E-2026-001' })).toBeVisible({ timeout: 20_000 })

  await expect(page.locator('.records-table .mrr-status-tag--success')).toHaveText('已验证')
  await page.getByRole('button', { name: '详情' }).click()

  const detail = page.getByRole('dialog', { name: '记录详情' })
  await expect(detail).toContainText('synthetic-record.pdf', { timeout: 20_000 })
  await expect(detail.locator('.mrr-status-tag--success')).toHaveText('已验证')
  for (const width of [1440, 375]) {
    await page.setViewportSize({ width, height: 812 })
    await expect.poll(() => detail.locator('.el-dialog').evaluate((el) => {
      const r = el.getBoundingClientRect()
      // The fixed overlay uses the scrollbar-adjusted layout viewport.
      const overlay = el.closest('.el-overlay-dialog')!.getBoundingClientRect()
      return Math.abs(overlay.left) <= 1 && Math.abs(overlay.top) <= 1
        && Math.abs(overlay.right - document.documentElement.getBoundingClientRect().right) <= 1
        && Math.abs(overlay.bottom - innerHeight) <= 1
        && Math.abs(r.left + r.width / 2 - (overlay.left + overlay.width / 2)) <= 1
        && Math.abs(r.top + r.height / 2 - (overlay.top + overlay.height / 2)) <= 1
    })).toBe(true)
  }
})

test('扫描页与详情区分暂未分类、零上传标记和缺失值', async ({ page }) => {
  const cases = [
    { btype: 0, uploadFlag: 0, typeText: '00-暂未分类', flagText: '0' },
    { btype: '0', uploadFlag: '0', typeText: '00-暂未分类', flagText: '0' },
    { btype: undefined, uploadFlag: '', typeText: '-', flagText: '-' },
    { btype: null, uploadFlag: null, typeText: '-', flagText: '-' },
    { btype: '', uploadFlag: undefined, typeText: '-', flagText: '-' },
    { btype: 99, uploadFlag: 7, typeText: '类型 99', flagText: '7' },
    { btype: 1, uploadFlag: 1, typeText: '01-病案首页', flagText: '1' },
  ]
  const list = cases.map(({ btype, uploadFlag }, index) => ({ id: index + 1, bah: `SYN-TYPE-${index}`, btype, uploadFlag }))
  await page.route('**/api/v1/scan/cursor/condition?**', route => route.fulfill({
    json: { code: 200, data: { list, hasMore: false, size: 20 } },
  }))
  await page.goto('/records')
  const table = page.locator('.records-table')
  const rows = table.locator('tbody tr')
  await expect(rows).toHaveCount(cases.length)
  // 表体与固定表头分别渲染，行数就绪时表头可能仍在重排。
  const typeHeader = table.getByRole('columnheader', { name: '类型', exact: true }).first()
  await expect(typeHeader).toBeVisible()
  const typeIndex = await typeHeader.evaluate(cell => (cell as HTMLTableCellElement).cellIndex)
  expect(typeIndex).toBeGreaterThanOrEqual(0)
  const dialog = page.getByRole('dialog', { name: '记录详情' })
  for (const [index, entry] of cases.entries()) {
    const row = rows.filter({ hasText: `SYN-TYPE-${index}` })
    await expect(row.locator('td').nth(typeIndex)).toHaveText(entry.typeText, { useInnerText: true })
    await row.getByRole('button', { name: '查看详情' }).click()
    await expect(dialog).toBeVisible()
    const labels = await dialog.locator('.el-descriptions__label').allInnerTexts()
    const values = await dialog.locator('.el-descriptions__content').allInnerTexts()
    expect(values[labels.indexOf('类型')]).toBe(entry.typeText)
    expect(values[labels.indexOf('上传标记')]).toBe(entry.flagText)
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
  }
})

test('桌面扫描页首屏先呈现迁移状态，长文件名和目录仍可横向查看', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1280, height: 800 })
  const filename = `synthetic-${'scan'.repeat(32)}.jpg`
  const folder = `/synthetic/${'folder/'.repeat(16)}`
  await page.route('**/api/v1/scan/cursor/condition?**', route => route.fulfill({
    json: { code: 200, data: { list: [{ id: 1, bah: 'SYN-001', filename, folder, migrationStatus: 'waiting_sjh' }], hasMore: false, size: 20 } },
  }))
  await page.goto('/records')
  const table = page.locator('.records-table')
  const row = table.locator('tbody tr').first()
  await expect(row.locator('.mrr-status-tag')).toHaveText('等待上架号')
  const bound = await row.evaluate((el) => {
    const status = el.querySelector('td.mrr-table-status-column')!.getBoundingClientRect()
    const actions = el.querySelector('td:last-child')!.getBoundingClientRect()
    return { statusRight: status.right, actionsLeft: actions.left }
  })
  expect(bound.statusRight).toBeLessThanOrEqual(bound.actionsLeft + 1)
  await expect(row.locator('.mrr-status-tag')).toBeInViewport({ ratio: 0.95 })
  await expect(row.getByRole('button', { name: '查看详情' })).toBeInViewport({ ratio: 0.95 })
  await expect(row.getByText(filename, { exact: true })).toBeAttached()
  const path = row.getByText(folder, { exact: true })
  await path.scrollIntoViewIfNeeded()
  await expect(path).toBeInViewport()
  await expect(row.getByRole('button', { name: '查看详情' })).toBeInViewport()
})

test('迁移状态保留已知文案、未知值和缺失值', async ({ page }) => {
  const statuses = ['not_migrated', 'migrated', 'verified', 'future_status', null]
  await page.route('**/api/v1/scan/cursor/condition?**', route => route.fulfill({
    json: { code: 200, data: { list: statuses.map((status, index) => ({ id: index + 1, bah: `SYN-${index}`, migrationStatus: status })), hasMore: false } },
  }))
  await page.goto('/records')
  const table = page.locator('.records-table')
  for (const [index, label] of ['未迁移', '已迁移', '已验证', 'future_status'].entries()) {
    const row = table.locator('tbody tr').filter({ hasText: `SYN-${index}` })
    await expect(row.locator('.mrr-status-tag')).toHaveText(label)
  }
  const missing = table.locator('tbody tr').filter({ hasText: 'SYN-4' })
  await expect(missing.locator('.mrr-status-tag')).toHaveCount(0)
  await expect(missing.locator('.text-muted')).toHaveText('-')
})

test('编辑筛选不会把旧游标用于新条件，提交查询后从头读取', async ({ page }) => {
  const requests: { afterId: string | null, bah?: string }[] = []
  await page.route('**/api/v1/scan/cursor/condition?**', async (route) => {
    const url = new URL(route.request().url())
    requests.push({ afterId: url.searchParams.get('afterId'), bah: route.request().postDataJSON().bah })
    await route.fulfill({ json: { code: 200, data: { list: [{ id: 100, bah: '123', filename: 'synthetic.jpg' }], hasMore: true, nextCursorId: 100, size: 20 } } })
  })
  await page.goto('/records')
  await expect(page.getByRole('cell', { name: '123', exact: true })).toBeVisible()
  await expect(page.locator('label[for="records-bah"]')).toBeVisible()
  await page.getByLabel('病案号', { exact: true }).fill('000456')
  await expect(page.getByText('筛选条件已修改', { exact: false })).toBeVisible()
  // 没有已提交条件时不写「全部记录」占位，工具条里只剩这条「条件已修改」的提示。
  await expect(page.locator('.records-query-context__applied')).toHaveCount(0)
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect.poll(() => requests.length).toBe(2)
  expect(requests[1]).toEqual({ afterId: '100', bah: undefined })
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect.poll(() => requests.length).toBe(3)
  expect(requests[2]).toEqual({ afterId: '0', bah: '000456' })
  await expect(page.locator('.records-query-context')).toContainText('病案号 000456')
  await expect(page.getByText('筛选条件已修改', { exact: false })).toHaveCount(0)
})

test('兼容包含查询提交后重置游标并按同一条件翻批', async ({ page }) => {
  const requests: { afterId: string | null, legacy: string | null, bah?: string }[] = []
  await page.route('**/api/v1/scan/cursor/condition?**', async (route) => {
    const url = new URL(route.request().url())
    requests.push({ afterId: url.searchParams.get('afterId'), legacy: url.searchParams.get('legacyContains'), bah: route.request().postDataJSON().bah })
    await route.fulfill({ json: { code: 200, data: { list: [{ id: 100, bah: '001234', filename: 'synthetic.jpg' }], hasMore: true, nextCursorId: 100, size: 20 } } })
  })
  await page.goto('/records')
  await expect(page.getByRole('cell', { name: '001234', exact: true })).toBeVisible()
  expect(requests[0].legacy).toBe('false')
  // 「兼容包含查询」是低频开关，收在高级筛选折叠区里，先展开再操作。
  await page.getByRole('button', { name: /高级筛选/ }).click()
  const compatibility = page.getByRole('checkbox', { name: '兼容包含查询', exact: true })
  await compatibility.focus()
  await compatibility.press('Space')
  await expect(compatibility).toBeChecked()
  await page.getByText('兼容包含查询', { exact: true }).click()
  await expect(compatibility).not.toBeChecked()
  await page.getByText('兼容包含查询', { exact: true }).click()
  await expect(compatibility).toBeChecked()
  await page.getByLabel('病案号', { exact: true }).fill('00123')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect.poll(() => requests.length).toBe(2)
  expect(requests[1]).toEqual({ afterId: '0', legacy: 'true', bah: '00123' })
  await expect(page.locator('.records-query-context')).toContainText('兼容包含')
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect.poll(() => requests.length).toBe(3)
  expect(requests[2]).toEqual({ afterId: '100', legacy: 'true', bah: '00123' })
})

for (const theme of ['light', 'dark']) {
  test(`${theme} 主题下查询面板在宽窄屏保持可读`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript((scheme) => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        app: { colorScheme: scheme, pageTitleStyle: 'card' },
        layout: { enableMobileAdaptation: true },
      }))
    }, theme)
    await page.goto('/records')
    await expect(page.getByRole('heading', { name: '扫描页数据', exact: true })).toBeVisible()
    await expect(page.getByRole('region', { name: '扫描记录', exact: true })).toBeVisible()
    await expect(page.getByRole('heading', { name: '扫描记录', exact: true })).toHaveCount(0)
    for (const width of [1366, 375]) {
      await page.setViewportSize({ width, height: 900 })
      // 无条件时工具条整行不渲染，这里确认筛选栏本身在宽窄屏都没有被挤变形。
      await expect(page.locator('.records-filter-bar')).toBeVisible()
      await expect(page.locator('label[for="records-bah"]')).toBeVisible()
      await expect.poll(() => page.locator('.records-page').evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
    }
  })
}

test('跨批选择在真实表格换页后仍精确反映下载 ID，新查询清空选择', async ({ page }) => {
  await page.route('**/api/v1/scan/cursor/condition?**', async (route) => {
    const after = new URL(route.request().url()).searchParams.get('afterId')
    const second = after === '101'
    await route.fulfill({ json: { code: 200, data: {
      list: [{ id: second ? 202 : 101, bah: second ? 'SYN-B' : 'SYN-A', filename: 'synthetic.jpg' }],
      hasMore: !second,
      nextCursorId: second ? undefined : 101,
      size: 20,
    } } })
  })
  const zip = new JSZip()
  zip.file('first.txt', 'synthetic')
  const incomplete = await zip.generateAsync({ type: 'base64' })
  zip.file('second.txt', 'synthetic')
  const truncated = (await zip.generateAsync({ type: 'base64' })).slice(0, -8)
  const invalid = [incomplete, truncated]
  let savedCount = 0
  page.on('download', () => { savedCount++ })
  const downloads: unknown[] = []
  await page.route('**/api/v1/scan/batch-download', async (route) => {
    const base64 = invalid.shift()
    if (base64) {
      await route.fulfill({ json: { code: 200, data: { base64 } } })
      return
    }
    downloads.push(route.request().postDataJSON())
    await route.fallback()
  })
  await page.goto('/records')
  const table = page.locator('.records-table')
  const count = page.locator('.records-batch-actions__count')
  const select = (code: string) => table.locator('tbody tr').filter({ hasText: code }).locator('.el-checkbox')
  await expect(table.getByText('SYN-A', { exact: true })).toBeVisible()
  await select('SYN-A').click()
  await expect(count).toHaveText('已选 1 条')
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(table.getByText('SYN-B', { exact: true })).toBeVisible()
  await select('SYN-B').click()
  await expect(count).toHaveText('已选 2 条')
  await page.getByRole('button', { name: '上一页', exact: true }).click()
  await expect(table.getByText('SYN-A', { exact: true })).toBeVisible()
  await expect(select('SYN-A').locator('.el-checkbox__input')).toHaveClass(/is-checked/)
  const failed = page.getByText('下载包不完整，请重新下载', { exact: true })
  for (let i = 0; i < 2; i++) {
    await page.getByRole('button', { name: '批量下载' }).click()
    await expect(failed).toBeVisible()
    await expect(failed).toBeHidden()
    expect(savedCount).toBe(0)
  }
  const saved = page.waitForEvent('download')
  await page.getByRole('button', { name: '批量下载' }).click()
  expect((await saved).suggestedFilename()).toMatch(/^scan-batch-\d+\.zip$/)
  await expect.poll(() => downloads).toEqual([{ ids: [101, 202] }])
  await select('SYN-A').click()
  await expect(count).toHaveText('已选 1 条')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(count).toHaveText('已选 0 条')
  await expect(page.getByRole('button', { name: '批量下载' })).toBeDisabled()
})

test('延迟翻批只在成功后换页，失败保留已选行，重试仍用上次提交的条件', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 720 })
  let release!: () => void
  const pending = new Promise<void>((resolve) => { release = resolve })
  let finishRetry!: () => void
  const retry = new Promise<void>((resolve) => { finishRetry = resolve })
  const requests: Array<{ cursor: string | null, bah?: string }> = []
  await page.route('**/api/v1/scan/cursor/condition?**', async (route) => {
    const request = route.request()
    const cursor = new URL(request.url()).searchParams.get('afterId')
    requests.push({ cursor, bah: request.postDataJSON().bah })
    if (requests.length === 2) {
      await pending
      await route.fulfill({ json: { code: 500, message: '合成翻批失败' } })
      return
    }
    if (requests.length === 3) { await retry }
    const first = cursor === '0'
    const list = first
      ? Array.from({ length: 20 }, (_, index) => ({ id: index + 1, bah: index ? `SYN-${index}` : 'SYN-FIRST' }))
      : [{ id: 21, bah: 'SYN-NEXT' }]
    await route.fulfill({ json: { code: 200, data: { list, hasMore: first, nextCursorId: first ? 20 : undefined, size: 20 } } })
  })
  await page.goto('/records')
  const row = page.locator('.records-table tbody tr').filter({ hasText: 'SYN-FIRST' })
  const pager = page.locator('.mrr-cursor-pagination')
  const active = pager.locator('.el-pager .is-active')
  const count = page.locator('.records-batch-actions__count')
  const download = page.getByRole('button', { name: '批量下载' })
  await row.locator('.el-checkbox').click()
  await page.getByLabel('病案号', { exact: true }).fill('0099')
  await pager.getByRole('button', { name: '下一页' }).click()
  try {
    await expect.poll(() => requests.length).toBe(2)
    await expect(active).toHaveText('1')
    await expect(pager).toContainText('本页 20 条')
    await expect(row.getByRole('checkbox')).toBeChecked()
    await expect(row.getByRole('button', { name: '查看详情' })).toBeDisabled()
    await expect(download).toBeDisabled()
    await expect(page.getByRole('button', { name: '清空已选' })).toBeDisabled()
    await expect(page.locator('.mrr-data-table-panel__content')).toHaveAttribute('aria-busy', 'true')
  }
  finally {
    release()
  }
  const failure = page.locator('.records-page .app-error')
  await expect(failure).toContainText('仍显示第 1 页')
  await expect(active).toHaveText('1')
  await expect(row.getByRole('checkbox')).toBeChecked()
  await expect(pager).toContainText('本页 20 条')
  await expect(count).toHaveText('已选 1 条')
  await expect(download).toBeDisabled()
  const retryButton = failure.getByRole('button', { name: '重试' })
  await expect(retryButton).toBeInViewport({ ratio: 0.99, timeout: 3000 })
  await retryButton.click()
  try {
    await expect.poll(() => requests.length).toBe(3)
    await expect(active).toHaveText('1')
    await expect(row.getByRole('checkbox')).toBeChecked()
    await expect(pager).toContainText('本页 20 条')
    await expect(download).toBeDisabled()
  }
  finally {
    finishRetry()
  }
  await expect(active).toHaveText('2')
  await expect(page.getByText('SYN-NEXT', { exact: true })).toBeVisible()
  await expect(page.locator('.records-table td.mrr-table-sequence .cell').first()).toHaveText('21')
  await expect(pager).toContainText('本页 1 条')
  await expect(count).toHaveText('已选 1 条')
  await expect(download).toBeEnabled()
  await expect(failure).toHaveCount(0)
  expect(requests).toEqual([{ cursor: '0' }, { cursor: '20' }, { cursor: '20' }])
  await pager.getByRole('button', { name: '上一页' }).click()
  await expect(active).toHaveText('1')
  await expect(row.getByRole('checkbox')).toBeChecked()
})
