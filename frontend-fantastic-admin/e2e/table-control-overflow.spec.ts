import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { visitVisualRoute } from './helpers/visual-route'

test('业务表格的标签与操作控件完整显示', async ({ page }) => {
  test.setTimeout(180_000)
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.route('**/api/v1/ocr/batches**', route => route.fulfill({ json: { code: 200, data: [{ id: 'synthetic-style', status: 'RUNNING', cursorId: 100, processedCount: 80, dispatchedCount: 120, successCount: 78, failedCount: 2, autoAppliedCount: 0, reviewRequiredCount: 0, autoApply: false }] } }))
  const controlsSelector = 'td.el-table__cell .mrr-status-tag, td.el-table__cell .el-tag, td.el-table__cell .mrr-table-actions, td.el-table__cell .el-progress, td.el-table__cell .el-switch, td.el-table__cell .copy-link, td.el-table__cell .mrr-table-text-link'
  const measure = () => page.evaluate(async (selector) => {
    await document.fonts.ready
    await new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve())))
    const findings: unknown[] = []
    const controls = [...document.querySelectorAll<HTMLElement>(selector)]
    let measured = 0
    for (const control of controls) {
      const cell = control.closest<HTMLElement>('.cell')
      if (!cell || !control.getClientRects().length || !control.getBoundingClientRect().width) { continue }
      measured++
      const label = control.querySelector('.mrr-status-tag__label')
      if (label && /^(?:ERROR|WARNING|CRITICAL|WARN|INFO)$/.test(label.textContent?.trim() ?? '')) {
        const range = document.createRange()
        range.selectNodeContents(label)
        if (range.getClientRects().length > 1) {
          findings.push({ wrapped: label.textContent, column: cell.parentElement?.className })
        }
      }
      const r = control.getBoundingClientRect()
      const c = cell.getBoundingClientRect()
      const cs = getComputedStyle(cell)
      const right = c.right - Number.parseFloat(cs.paddingRight)
      const left = c.left + Number.parseFloat(cs.paddingLeft)
      if (r.right > right + 1.5 || r.left < left - 1.5 || control.scrollWidth > control.clientWidth + 1) {
        findings.push({ text: control.textContent, control: control.className, width: Math.round(r.width), available: Math.round(right - left), excess: Math.round(Math.max(r.right - right, left - r.left, control.scrollWidth - control.clientWidth)), column: cell.parentElement?.className })
      }
    }
    return { count: controls.length, measured, findings: [...new Map(findings.map(x => [JSON.stringify(x), x])).values()] }
  }, controlsSelector)
  const issues: unknown[] = []
  for (const route of ['records', 'users', 'patients', 'logs', 'audit-images', 'archive-boxes', 'runtime-errors', 'statistics-archives', 'ocr-batches', 'oss-migration', 'operations-center', 'monitoring', 'data-relations', 'response-analysis', 'ui-components']) {
    await visitVisualRoute(page, `/${route}`)
    if (['records', 'users', 'patients', 'logs', 'audit-images', 'archive-boxes', 'runtime-errors', 'ocr-batches', 'oss-migration'].includes(route)) {
      await expect(page.locator('td.el-table__cell .mrr-status-tag, td.el-table__cell .el-tag, td.el-table__cell .mrr-table-actions').first()).toBeVisible()
    }
    else if (route === 'statistics-archives') {
      await expect(page.getByRole('columnheader', { name: '设备 ID（CID）', exact: true }).first()).toBeVisible()
    }
    else if (route === 'data-relations') {
      // 概览、规则与样本分批返回，不能把先出现的概览标签当成整页就绪。
      const labels = page.locator('td.mrr-table-status-column .mrr-status-tag__label')
      await expect(labels.filter({ hasText: /^WARNING$/ }).first()).toBeVisible()
      const overview = await measure()
      expect(overview.measured).toBeGreaterThanOrEqual(1)
      issues.push(...overview.findings.map(issue => ({ route, tab: 'overview', issue })))
      await page.getByRole('tab', { name: '检查与异常', exact: true }).click()
      for (const severity of [/^WARNING$/, /^CRITICAL$/, /^警告$/, /^严重$/]) {
        await expect(labels.filter({ hasText: severity, visible: true }).first()).toBeVisible()
      }
    }
    else {
      await expect(page.locator(controlsSelector).filter({ visible: true }).first()).toBeVisible()
    }
    const result = await measure()
    if (route === 'data-relations') {
      // 合成基线至少包含概览标签、三条规则、两条样本及各自操作。
      expect(result.count).toBeGreaterThanOrEqual(8)
      expect(result.measured).toBeGreaterThanOrEqual(7)
    }
    if (route === 'records') {
      await expect(page.locator('.records-table .mrr-status-tag').filter({ hasText: '等待上架号' }).first()).toBeVisible()
    }
    await test.info().attach(route, { body: JSON.stringify(result), contentType: 'application/json' })
    issues.push(...result.findings.map(x => ({ route, issue: x })))
  }
  expect(issues).toEqual([])
})

test('超长未知迁移状态保留完整标签，长 Request ID 保留复制按钮', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  const code = 'future_migration_status_with_an_unexpected_long_code'
  await page.route('**/api/v1/scan/cursor/condition**', route => route.fulfill({ json: { code: 200, data: { list: [{ id: 1, bah: '00123', brxh: '0001', sjh: 'INVALID-1', filename: 'synthetic.jpg', btype: 8, pages: 1, migrationStatus: code }], hasMore: false, size: 20 } } }))
  await page.goto('/records')
  const badge = page.locator('.records-table .mrr-status-tag')
  await expect(badge).toHaveText(code)
  await expect(badge).toHaveAttribute('title', code)
  for (const width of [1440, 375]) {
    await page.setViewportSize({ width, height: 900 })
    await expect.poll(() => badge.evaluate((el) => {
      const cell = el.closest('.cell')!
      const label = el.querySelector('.mrr-status-tag__label')!
      const dot = el.querySelector('.mrr-status-tag__dot')!
      const rect = el.getBoundingClientRect()
      const box = cell.getBoundingClientRect()
      return rect.right <= box.right - Number.parseFloat(getComputedStyle(cell).paddingRight) + 1
        && label.scrollWidth <= label.clientWidth + 1
        && label.scrollHeight <= label.clientHeight + 1
        && Math.abs(dot.getBoundingClientRect().width - 6) < 1
    })).toBe(true)
  }
  const requestId = `synthetic-request-${'1234567890'.repeat(12)}`
  await page.route('**/api/v1/logs/search**', route => route.fulfill({ json: { code: 200, data: { list: [{ id: 1, requestId, username: 'synthetic', method: 'GET', requestUri: '/test', responseStatus: 200, accessTime: '2026-11-26T10:00:00' }], total: 1, page: 1, size: 20 } } }))
  await page.goto('/logs')
  const group = page.locator('.mrr-table-inline-content')
  await expect(group.locator('.mrr-table-inline-content__text')).toHaveAttribute('title', requestId)
  await expect(group.getByRole('button', { name: '复制 Request ID' })).toBeVisible()
  await expect.poll(() => group.evaluate((el) => {
    const text = el.querySelector('.mrr-table-inline-content__text')!
    const button = el.querySelector('button')!
    return text.scrollWidth > text.clientWidth && button.getBoundingClientRect().right <= el.getBoundingClientRect().right + 1
  })).toBe(true)
})

test('HTTP 传输结果状态颜色统一，未知值不冒充成功', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const samples = [200, 304, 403, 503, 0, 600]
  await page.route('**/api/v1/logs/search**', route => route.fulfill({ json: {
    code: 200,
    data: { list: samples.map((responseStatus, index) => ({ id: index + 1, requestId: `synthetic-${index}`, username: 'synthetic', method: 'GET', requestUri: `/test/${index}`, responseStatus, accessTime: '2026-11-26T10:00:00' })), total: samples.length, page: 1, size: 20 },
  } }))
  await page.goto('/logs')
  for (const [index, tone] of ['success', 'success', 'warning', 'danger', 'neutral', 'neutral'].entries()) {
    const row = page.getByRole('row').filter({ hasText: `/test/${index}` })
    const tag = row.locator('.mrr-status-tag')
    await expect(tag).toHaveText(String(samples[index] || '-'))
    await expect(tag).toHaveClass(new RegExp(`mrr-status-tag--${tone}`))
    await expect(row.locator('.el-tag')).toHaveText('GET')
  }
})

test('运行错误与关联检查的级别单行完整，固定列仅在遮挡时显示边缘阴影', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1080, height: 800 })
  for (const [route, level] of [['runtime-errors', 'ERROR'], ['data-relations', 'WARNING']]) {
    await visitVisualRoute(page, `/${route}`)
    const badge = page.locator('td.mrr-table-status-column .mrr-status-tag__label').filter({ hasText: level }).first()
    await expect(badge).toBeVisible()
    await expect.poll(() => badge.evaluate((label) => {
      const range = document.createRange()
      range.selectNodeContents(label)
      return range.getClientRects().length
    })).toBe(1)
    if (route !== 'runtime-errors') { continue }
    const table = page.locator('.el-table').filter({ has: badge }).first()
    const edge = table.locator('td.el-table-fixed-column--right.is-first-column').first()
    const opacity = () => edge.evaluate(el => getComputedStyle(el, '::before').opacity)
    await expect.poll(opacity).toBe('1')
    const scroll = table.locator('.el-table__body-wrapper .el-scrollbar__wrap').first()
    await scroll.evaluate((el) => { el.scrollLeft = el.scrollWidth })
    await expect.poll(opacity).toBe('0')
    await scroll.evaluate((el) => { el.scrollLeft = 0 })
    await expect.poll(opacity).toBe('1')
  }
})
