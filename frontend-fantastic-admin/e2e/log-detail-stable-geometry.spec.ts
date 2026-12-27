import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

const targets = [
  { path: '/logs', endpoint: '/api/v1/logs/search', detail: '/api/v1/logs/101', title: '接口访问审计详情', action: '查看详情', failure: '无法读取访问日志详情，请重试', end: 'User-Agent' },
  { path: '/audit-images', endpoint: '/api/v1/logs/audit/images', detail: '/api/v1/logs/101', title: '审计详情', action: '查看审计详情', failure: '无法读取审计详情，请重试', end: '查询参数' },
  { path: '/runtime-errors', endpoint: '/api/v1/system-errors', detail: '/api/v1/system-errors/101', title: '运行错误详情', action: '详情', failure: '无法读取运行错误详情，请重试', end: '异常堆栈' },
] as const

for (const target of targets) {
  for (const [palette, scheme, width, height] of [
    ['mrr', 'light', 1440, 900],
    ['mrr', 'dark', 390, 844],
    ['gr8r', 'light', 1366, 768],
    ['gr8r', 'dark', 375, 700],
  ] as const) {
    test(`${palette}/${scheme} ${width}x${height} ${target.title} 加载、失败、重试及成功保持弹窗几何`, async ({ page }, info) => {
      await isolateLocalVisualSettings(page)
      await page.setViewportSize({ width, height })
      await page.addInitScript(({ palette, scheme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        app: { themePalette: palette, colorScheme: scheme, enableMotion: true },
        layout: { enableMobileAdaptation: true },
      })), { palette, scheme })
      const data = { ...(target.path === '/logs' ? { auditAction: 'REPAIR_EVENT', auditDescription: 'SUPERSEDED #9007199254740993, PROPOSED #9007199254740994' } : {}), id: 101, requestId: 'synthetic-geometry-101', username: 'synthetic', method: 'GET', responseStatus: 200, requestUri: `/synthetic/${'x'.repeat(240)}`, requestBody: 'synthetic\n'.repeat(80), userAgent: 'synthetic agent', queryString: 'synthetic='.repeat(120), errorId: 'ERR-SYNTHETIC-101', level: 'ERROR', occurrenceCount: 1, summary: 'synthetic summary', stackTrace: 'synthetic stack\n'.repeat(100) }
      await page.route(`**${target.endpoint}?*`, route => route.fulfill({ json: { code: 200, data: { list: [data], total: 1, page: 1, size: 20 } } }))
      let releaseFailure!: () => void
      let releaseSuccess!: () => void
      const failureGate = new Promise<void>((resolve) => { releaseFailure = resolve })
      const successGate = new Promise<void>((resolve) => { releaseSuccess = resolve })
      let requests = 0
      await page.route(`**${target.detail}`, async (route) => {
        if (++requests === 1) {
          await failureGate
          await route.fulfill({ status: 503, json: { code: 503, message: 'synthetic failure' } })
        }
        else {
          await successGate
          await route.fulfill({ json: { code: 200, data } })
        }
      })
      await page.goto(target.path)
      const trigger = page.locator('.mrr-data-table-panel__content').getByRole('button', {
        name: width < 900 ? '更多操作' : target.action,
        exact: true,
      }).first()
      if (width < 900) {
        await trigger.click()
        await page.getByRole('menuitem', { name: target.action, exact: true }).click()
      }
      else {
        await trigger.press('Enter')
      }
      const dialog = page.getByRole('dialog', { name: target.title, exact: true })
      const shell = dialog.locator('.el-dialog')
      await expect(shell).toHaveClass(/mrr-dialog-shell--detail/)
      const measure = async () => {
        const rect = await shell.boundingBox()
        expect(rect).not.toBeNull()
        return rect!
      }
      await expect(dialog.getByRole('status', { name: '内容加载中' })).toBeVisible()
      await expect(page.locator('.el-overlay:visible.dialog-fade-enter-active')).toHaveCount(0)
      const loading = await measure()
      releaseFailure()
      await expect(dialog.getByText(target.failure)).toBeVisible()
      const failed = await measure()
      await expect(dialog.locator('.el-descriptions')).toHaveCount(0)
      await dialog.getByRole('button', { name: '重试', exact: true }).click()
      await expect(dialog.getByRole('status', { name: '内容加载中' })).toBeVisible()
      const retrying = await measure()
      releaseSuccess()
      await expect(dialog.getByText(target.path === '/runtime-errors' ? 'ERR-SYNTHETIC-101' : 'synthetic-geometry-101', { exact: true })).toBeVisible()
      if (target.path === '/logs') {
        await expect(dialog).toContainText('旧单被替代 · 事件 #9007199254740993；提交工单 · 事件 #9007199254740994')
      }
      const loaded = await measure()
      const metrics = { loading, failed, retrying, loaded }
      await info.attach('dialog-geometry', { body: JSON.stringify(metrics), contentType: 'application/json' })
      for (const rect of [failed, retrying, loaded]) {
        for (const key of ['x', 'y', 'width', 'height'] as const) {
          expect(Math.abs(rect[key] - loading[key]), `${key}: ${JSON.stringify(metrics)}`).toBeLessThanOrEqual(1)
        }
      }
      expect(loaded.y).toBeGreaterThanOrEqual(0)
      expect(loaded.y + loaded.height).toBeLessThanOrEqual(height + 1)
      const body = dialog.locator('.el-dialog__body')
      if (target.path === '/logs' || width <= 760) {
        await expect.poll(() => body.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
      }
      await body.evaluate((el) => { el.scrollTop = el.scrollHeight })
      await expect(dialog.getByText(target.end, { exact: true })).toBeInViewport()
      await expect(dialog.locator('.el-dialog__headerbtn')).toBeInViewport()
      await page.keyboard.press('Escape')
      await expect(dialog).toBeHidden()
      await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
      await expect(trigger).toBeFocused()
      expect(requests).toBe(2)
    })
  }
}

test('影像审计按请求号精确检索，详情与列表对应同一请求', async ({ page }) => {
  await page.goto('/audit-images')
  const keyword = page.locator('#audit-keyword')
  const requestId = '0000000000000005'
  await keyword.fill(`request-id:${requestId}`)
  await keyword.press('Enter')
  const details = page.getByRole('button', { name: '查看审计详情' })
  await expect(details).toHaveCount(1)
  await details.click()
  await expect(page.getByRole('dialog', { name: '审计详情' })).toContainText(requestId)
})

for (const target of [...targets, { path: '/records', title: '记录详情', action: '查看详情' }]) {
  test(`${target.title} 跨断点关闭后回到第二行，行内按钮和更多操作均可继续使用`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.setViewportSize({ width: 1440, height: 800 })
    await page.goto(target.path)
    // 第二行可识别误回到表格第一个按钮的情况。图片审计上方还有独立的分析表。
    const actions = page.locator('.mrr-data-table-panel__content .el-table__row .mrr-table-actions').nth(1)
    const direct = actions.getByRole('button', { name: target.action, exact: true })
    const more = actions.getByRole('button', { name: '更多操作', exact: true })
    const dialog = page.getByRole('dialog', { name: target.title, exact: true })

    await direct.press('Enter')
    await expect(dialog).toBeVisible()
    await expect.poll(() => dialog.evaluate(el => el.contains(document.activeElement))).toBe(true)
    await page.setViewportSize({ width: 768, height: 800 })
    await expect(more).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(more).toBeFocused()
    await expect(more).toBeInViewport({ ratio: 0.9 })

    await page.keyboard.press('Enter')
    const item = page.getByRole('menuitem', { name: target.action, exact: true })
    await expect(item).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(dialog).toBeVisible()
    await expect(item).toBeHidden()
    await expect.poll(() => dialog.evaluate(el => el.contains(document.activeElement))).toBe(true)
    await page.setViewportSize({ width: 1440, height: 800 })
    await expect(direct).toBeVisible()
    await dialog.locator('.el-dialog__headerbtn').click()
    await expect(dialog).toBeHidden()
    await expect(direct).toBeFocused()
    await expect(direct).toBeInViewport({ ratio: 0.9 })
  })
}
