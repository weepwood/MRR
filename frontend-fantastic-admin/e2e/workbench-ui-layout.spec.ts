import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
})

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme: 'light', pageTitleStyle: 'card' },
      layout: { enableMobileAdaptation: true },
    }))
  })
  await page.goto('/data-relations')
  await expect(page.getByRole('heading', { name: '病案工作台' })).toBeVisible()
})

test('指标卡在移动视口保留图标与完整正文', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 812 })
  await expect.poll(() => page.evaluate(() => document.body.dataset.mode)).toBe('mobile')
  const card = page.locator('.mrr-metric-card').first()
  await expect(card).toBeVisible()
  const grid = page.getByRole('region', { name: '数据关系健康总览' })
  await expect.poll(() => grid.evaluate(el => getComputedStyle(el).gridTemplateColumns.split(' ').length)).toBe(2)
  await expect(card.locator('.mrr-metric-card__icon')).toHaveCSS('width', '32px')
  await expect.poll(() => grid.locator('.mrr-metric-card__body').evaluateAll(nodes => nodes.length === 4 && nodes.every((el) => {
    const parent = el.parentElement!
    const style = getComputedStyle(parent)
    const available = parent.clientWidth - Number.parseFloat(style.paddingLeft) - Number.parseFloat(style.paddingRight)
    return Math.abs(el.getBoundingClientRect().width - available) <= 1 && el.scrollWidth <= el.clientWidth + 1
  }))).toBe(true)
  await page.setViewportSize({ width: 320, height: 812 })
  await expect.poll(() => card.locator('.mrr-metric-card__body').evaluate(el => el.getBoundingClientRect().width)).toBeGreaterThan(160)
  await expect.poll(() => card.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
})

test('工作台字段有可访问名称，窄屏筛选与表格不撑开页面', async ({ page }) => {
  for (const width of [1366, 900, 768, 375]) {
    await page.setViewportSize({ width, height: 900 })
    await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('病案核对').click()
    await expect(page.getByRole('textbox', { name: '病案查询值', exact: true })).toBeVisible()
    await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('关系总览').click()
    await page.getByRole('tab', { name: '检查与异常', exact: true }).click()
    await expect(page.getByRole('combobox', { name: '异常级别筛选', exact: true })).toBeVisible()
    await expect(page.getByRole('textbox', { name: '异常关键字筛选', exact: true })).toBeVisible()
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
    const input = page.getByRole('textbox', { name: '异常关键字筛选', exact: true })
    await expect.poll(async () => (await input.boundingBox())!.width).toBeGreaterThan(180)
  }
})

for (const theme of ['light', 'dark']) {
  test(`${theme} 主题病案详情表格与预览抽屉在窄屏内滚动`, async ({ page }) => {
    await page.addInitScript(theme => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { colorScheme: theme, pageTitleStyle: 'card' },
      layout: { enableMobileAdaptation: true },
    })), theme)
    const archive = { id: 91001, bah: 'SYNTHETIC-001', sjh: '', patientName: '合成布局示例', scanCount: 1 }
    const issue = { id: 91001, severity: 'CRITICAL', checkName: '合成布局检查', entityType: 'mr_scan', entityId: '91001' }
    await page.route('**/api/v1/system/data-**/**', async (route) => {
      const url = route.request().url()
      const data = url.includes('/archives/search')
        ? [archive]
        : url.includes('/archives/91001')
          ? {
              archive,
              statistics: [],
              patients: [],
              boxes: [],
              scanSummary: {},
              scanSamples: [],
              migrationSummary: {},
              comparisons: [{ field: 'BAH', canonicalValue: archive.bah, source: 'mr_scan', sourceValue: archive.bah, status: 'EXACT' }],
              warnings: [],
            }
          : url.includes('/repair-preview')
            ? { issue, currentEntity: {}, candidateArchives: [], suggestedAction: '合成只读预览', deterministic: true, readOnly: true, canApply: false, reason: '仅验证布局' }
            : url.includes('/issues')
              ? [issue]
              : url.includes('/summary')
                ? { running: false, enabled: true, latestRun: { id: 91001, status: 'SUCCESS', total_issues: 1, critical_count: 1, warning_count: 0 }, checks: [] }
                : { relations: [], relationChecks: [], notes: [] }
      await route.fulfill({ json: { code: 200, data } })
    })
    await page.setViewportSize({ width: 375, height: 812 })
    await page.reload()
    await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('病案核对').click()
    await page.getByRole('textbox', { name: '病案查询值', exact: true }).fill(archive.bah)
    await page.getByRole('textbox', { name: '病案查询值', exact: true }).press('Enter')
    await expect(page.getByText('合成布局示例', { exact: true }).last()).toBeVisible()
    await page.getByRole('button', { name: '病案资料', exact: true }).press('Enter')
    const nested = page.locator('.archive-detail-stack .detail-tabs').getByRole('tablist')
    const inner = nested.getByRole('tab')
    await inner.first().focus()
    await page.keyboard.press('End')
    await expect(inner.last()).toBeFocused()
    await expect(inner.last()).toHaveAttribute('aria-selected', 'true')
    await expect(page.getByRole('radio', { name: '病案核对', exact: true })).toBeChecked()
    await page.keyboard.press('Home')
    await expect(inner.first()).toHaveAttribute('aria-selected', 'true')
    await expect(page.getByRole('heading', { name: '跨表字段对比' })).toBeVisible()
    await expect(page.locator('.archive-detail-stack .mrr-status-tag--success').filter({ hasText: '一致' })).toHaveCount(1)
    await expect.poll(() => page.locator('.relation-workbench').evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
    await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('关系总览').click()
    await page.getByRole('tab', { name: '检查与异常', exact: true }).click()
    await page.locator('.quality-stack').getByRole('button', { name: /更多/ }).click()
    await page.getByText('修复预览', { exact: true }).click()
    const drawer = page.getByRole('dialog', { name: '只读修复预览' })
    await expect(drawer).toHaveClass(/mrr-drawer-shell/)
    expect(await drawer.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
    await expect(drawer.locator('.el-drawer__footer')).toHaveCount(0)
    await expect(drawer).toBeVisible()
    await expect.poll(async () => (await drawer.boundingBox())!.x).toBeGreaterThanOrEqual(0)
    await expect.poll(() => drawer.evaluate(element => element.getBoundingClientRect().right <= document.documentElement.clientWidth + 1)).toBe(true)
  })
}

test('候选病案可通过键盘操作查看关系，并显示匹配方式', async ({ page }) => {
  const candidates = [
    { id: 91001, bah: '000123', matchType: 'EXACT' },
    { id: 91002, bah: '123', matchType: 'FORMAT_ONLY' },
  ]
  await page.route('**/api/v1/system/data-relations/archives/**', async (route) => {
    const data = route.request().url().includes('/search')
      ? candidates
      : { archive: candidates[1], statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.getByRole('radiogroup', { name: '病案核对与数据关系' }).getByText('病案核对').click()
  const input = page.getByRole('textbox', { name: '病案查询值', exact: true })
  await input.fill('000123')
  await input.press('Enter')
  await expect(page.getByText('格式差异', { exact: true })).toBeVisible()
  const action = page.getByRole('button', { name: '查看病案主档 91002 的关系' })
  await action.focus()
  await expect(action).toBeFocused()
  await action.press('Enter')
  await expect(page.getByText('病案主档 #91002', { exact: true })).toBeVisible()
  await expect(page.locator('.archive-header')).toContainText('病案号（BAH）：123')
  await expect(action).toBeVisible()
  await expect(action).toHaveAttribute('aria-pressed', 'true')
  await expect(page.locator('.archive-header')).toContainText('格式差异')
  await page.setViewportSize({ width: 375, height: 812 })
  await expect(page.locator('.archive-header')).toContainText('病案主档 #91002')
  await page.getByRole('button', { name: '更换病案' }).press('Enter')
  await expect(action).toBeFocused()
  await expect(action).toHaveAttribute('aria-pressed', 'false')
})

test('只读修复预览失败可重试且保留当前异常身份', async ({ page }) => {
  const issue = { id: 91001, severity: 'CRITICAL', checkName: '合成检查', entityType: 'mr_scan', entityId: '91001' }
  let calls = 0
  await page.route('**/api/v1/system/data-quality/issues**', async (route) => {
    const url = route.request().url()
    if (url.includes('/repair-preview')) {
      expect(url).toContain('/91001/repair-preview')
      calls++
      if (calls === 1) { await route.fulfill({ status: 503, json: { code: 503, message: '合成失败' } }); return }
      await route.fulfill({ json: { code: 200, data: { issue, currentEntity: {}, candidateArchives: [], suggestedAction: '人工核对', deterministic: false, readOnly: true, canApply: false, reason: '历史异常与当前记录不一致' } } })
      return
    }
    await route.fulfill({ json: { code: 200, data: [issue] } })
  })
  await page.setViewportSize({ width: 375, height: 812 })
  await page.reload()
  await page.getByRole('tab', { name: '检查与异常', exact: true }).click()
  await page.locator('.quality-stack').getByRole('button', { name: /更多/ }).click()
  await page.getByText('修复预览', { exact: true }).click()
  const drawer = page.getByRole('dialog', { name: '只读修复预览' })
  await expect(drawer.getByText('修复预览读取失败')).toBeVisible()
  await drawer.getByRole('button', { name: '重试' }).click()
  await expect(drawer.getByText('历史异常与当前记录不一致')).toBeVisible()
  expect(calls).toBe(2)
})
