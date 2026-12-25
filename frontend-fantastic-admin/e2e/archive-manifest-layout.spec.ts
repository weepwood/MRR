import { expect, test } from '@playwright/test'

test('完整性报告与异常分页独立，筛选已加载数据且窄屏布局不溢出', async ({ page }) => {
  const base = '/api/v1/operations/archive-manifests'
  const latest = { version: 1001, archiveId: 1, status: 'COMPLETED', snapshotCount: 150, processed: 150, verified: 49, anomalies: 101, completeDigestAvailable: false, createdAt: '2026-11-25T00:00:00Z', updatedAt: '2026-11-25T00:00:00Z' }
  let fail = true
  let latestRequests = 0
  await page.route(`**${base}?*`, (route) => {
    latestRequests++
    return route.fulfill({ json: { code: 200, data: { enabled: false, latest } } })
  })
  await page.route(`**${base}/1001/report?*`, route => route.fulfill({ json: { code: 200, data: { ...latest, segments: [{ number: 1, firstOrdinal: 1, lastOrdinal: 150, planned: 150, processed: 150, verified: 49, anomalies: 101 }], anomalyCounts: { TIMEOUT: 100, MISSING_OR_UNREADABLE: 1 } } } }))
  await page.route(`**${base}/1001/anomalies?*`, (route) => {
    const after = Number(new URL(route.request().url()).searchParams.get('after') ?? 0)
    if (after && fail) {
      return route.fulfill({ status: 400, json: { code: 400, message: 'synthetic pagination failure' } })
    }
    const row = (cursor: number) => ({ cursor, scanId: 1000 + cursor, status: cursor === 101 ? 'MISSING_OR_UNREADABLE' : 'TIMEOUT', bytesRead: 0, digestAvailable: false, checkedAt: latest.updatedAt })
    return route.fulfill({ json: { code: 200, data: after ? [row(101)] : Array.from({ length: 100 }, (_, i) => row(i + 1)) } })
  })
  await page.goto('/archive-workbench')
  const search = page.getByRole('textbox', { name: '病案查询值' })
  await search.fill('26070000')
  await search.press('Enter')
  await page.getByRole('button', { name: '文件完整性', exact: true }).press('Enter')
  const report = page.getByRole('region', { name: '完整性报告', exact: true })
  const anomalies = page.getByRole('region', { name: '已加载异常', exact: true })
  await report.getByRole('button', { name: '查看完整性报告' }).click()
  await expect(report.getByRole('button', { name: '下载完整性报告 JSON' })).toBeVisible()
  await expect(anomalies.getByText('已加载 100 / 101')).toBeVisible()
  const initialLatestRequests = latestRequests
  await anomalies.getByRole('button', { name: '加载更多异常', exact: true }).click()
  await expect(anomalies.getByText('更多异常读取失败，已加载结果保留。')).toBeVisible()
  await expect(report.getByRole('button', { name: '下载完整性报告 JSON' })).toBeVisible()
  fail = false
  await anomalies.getByRole('button', { name: '重试加载更多' }).click()
  await expect(anomalies.getByText('已加载 101 / 101')).toBeVisible()
  expect(latestRequests).toBe(initialLatestRequests)
  await anomalies.locator('.manifest-base-select .el-select__wrapper').click()
  await page.getByRole('option', { name: 'MISSING_OR_UNREADABLE', exact: true }).click()
  await expect(anomalies.getByText('仅筛选已加载的 101 条异常，当前 1 条；不是全量筛选。')).toBeVisible()
  await expect(anomalies.getByRole('row').filter({ hasText: '1101' })).toBeVisible()
  await expect(anomalies.getByRole('row').filter({ hasText: '1001' })).toHaveCount(0)
  await page.screenshot({ path: test.info().outputPath('manifest-layout-desktop.png'), fullPage: true })
  const trigger = anomalies.getByRole('button', { name: '查看影像', exact: true })
  let release!: () => void
  let attempts = 0
  await page.route('**/api/v1/img/content/1101', async (route) => {
    attempts++
    if (attempts === 1) {
      await new Promise<void>((resolve) => { release = resolve })
      await route.fulfill({ status: 400, contentType: 'application/json', body: '{}' })
    }
    else {
      await route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="595" height="842"><rect width="595" height="842" fill="white"/></svg>' })
    }
  })
  await trigger.click()
  const preview = page.getByRole('dialog', { name: '影像核对 #1101', exact: true })
  await expect(preview.locator('.mrr-dialog-shell--detail')).toBeVisible()
  await expect(preview.getByRole('status', { name: '内容加载中' })).toBeVisible()
  expect(await preview.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(preview.locator('.el-dialog__footer')).toHaveCount(0)
  await expect.poll(() => attempts).toBe(1)
  const geometry = () => preview.locator('.el-dialog').evaluate((el) => {
    const r = el.getBoundingClientRect()
    return [r.x, r.y, r.width, r.height]
  })
  await expect(page.locator('.el-overlay:visible.dialog-fade-enter-active')).toHaveCount(0)
  const baseline = await geometry()
  const stable = async () => {
    await expect.poll(async () => Math.max(...(await geometry()).map((value, index) => Math.abs(value - baseline[index]!)))).toBeLessThanOrEqual(1)
  }
  release()
  await expect(preview.getByRole('alert')).toContainText('影像不可读')
  await stable()
  await preview.getByRole('button', { name: '重试' }).click()
  const original = preview.getByAltText('待核对影像')
  await expect.poll(() => original.evaluate((el: HTMLImageElement) => el.complete && el.naturalWidth === 595)).toBe(true)
  await stable()
  const blobUrl = await original.getAttribute('src')
  await preview.getByRole('button', { name: '放大', exact: true }).click()
  await expect(preview.getByText('125%', { exact: true })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(preview).toHaveCount(0)
  await expect(trigger).toBeFocused()
  expect(await page.evaluate(async (url) => {
    try { await fetch(url!); return false }
    catch { return true }
  }, blobUrl)).toBe(true)
  await expect.poll(() => page.locator('body').evaluate(el => !el.classList.contains('el-popup-parent--hidden'))).toBe(true)
  await page.setViewportSize({ width: 390, height: 844 })
  await trigger.click()
  await expect(preview.getByAltText('待核对影像')).toBeVisible()
  await expect.poll(() => preview.locator('.el-dialog').evaluate((el) => {
    const r = el.getBoundingClientRect()
    return r.left >= 0 && r.right <= innerWidth + 1 && r.top >= 0 && r.bottom <= innerHeight + 1
  })).toBe(true)
  await preview.locator('.el-dialog__headerbtn').click()
  await expect(preview).toHaveCount(0)
  await expect(trigger).toBeFocused()

  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(() => page.locator('.archive-stack--workspace').evaluate(el => el.scrollWidth <= el.clientWidth + 2)).toBe(true)
  await expect(report.getByRole('button', { name: '下载完整性报告 JSON' })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('manifest-layout-mobile.png'), fullPage: true })
})
