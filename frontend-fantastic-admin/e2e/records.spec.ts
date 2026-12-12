import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'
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
    await expect(page.getByRole('heading', { name: '扫描记录', exact: true })).toBeVisible()
    for (const width of [1366, 375]) {
      await page.setViewportSize({ width, height: 900 })
      // 无条件时工具条整行不渲染，这里确认筛选栏本身在宽窄屏都没有被挤变形。
      await expect(page.locator('.records-filter-bar')).toBeVisible()
      await expect(page.locator('label[for="records-bah"]')).toBeVisible()
      await expect.poll(() => page.locator('.records-page').evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
    }
  })
}

test('跨批选择在真实表格重建后仍精确反映下载 ID，新查询清空选择', async ({ page }) => {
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
  const downloads: unknown[] = []
  await page.route('**/api/v1/scan/batch-download', async (route) => {
    downloads.push(route.request().postDataJSON())
    await route.fulfill({ contentType: 'application/zip', body: Buffer.from('synthetic') })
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
  await page.getByRole('button', { name: '批量下载' }).click()
  await expect.poll(() => downloads).toEqual([{ ids: [101, 202] }])
  await select('SYN-A').click()
  await expect(count).toHaveText('已选 1 条')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(count).toHaveText('已选 0 条')
  await expect(page.getByRole('button', { name: '批量下载' })).toBeDisabled()
})
