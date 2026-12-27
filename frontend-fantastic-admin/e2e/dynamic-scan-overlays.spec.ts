import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

test.beforeEach(async ({ page }) => {
  await page.route('**/__dynamic-scan-overlays?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/dynamic-scan-overlays.ts"></script></html>' }))
})

for (const [palette, scheme, width] of [['mrr', 'light', 1440], ['gr8r', 'dark', 390]] as const) {
  test(`${palette}/${scheme} 动态 OCR 抽屉关闭恢复焦点，迟到文本不可复现`, async ({ page }) => {
    let release!: () => void
    let requests = 0
    await page.route('**/api/v1/scan/11/ocr?*', async (route) => {
      requests++
      const first = requests === 1
      if (first) { await new Promise<void>((resolve) => { release = resolve }) }
      await route.fulfill({ json: { code: 200, data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: first ? '旧合成识别文本' : '新合成识别文本' } } }).catch(() => {})
    })
    await page.route('**/api/v1/archive-records/1/ocr/jobs', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/response-metrics/frontend/batch', route => route.fulfill({ json: { code: 200, data: null } }))
    await page.setViewportSize({ width, height: 844 })
    await page.goto(`/__dynamic-scan-overlays?palette=${palette}&scheme=${scheme}`)
    const trigger = page.getByRole('button', { name: '识别文字', exact: true })
    const drawer = page.getByRole('dialog', { name: '影像文字识别', exact: true })
    await trigger.click()
    await expect(drawer).toHaveClass(/mrr-drawer-shell--sized/)
    await expect(drawer.locator('.el-drawer__footer')).toHaveCount(0)
    expect(await drawer.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
    await expect.poll(async () => Math.abs((await drawer.boundingBox())!.width - Math.min(960, width * 0.95))).toBeLessThanOrEqual(1)
    await expect.poll(() => requests).toBe(1)
    await expect(drawer.getByText('正在读取', { exact: true })).toBeVisible()
    const aborted = page.waitForEvent('requestfailed', request => request.url().includes('/api/v1/scan/11/ocr?'))
    await page.keyboard.press('Escape')
    await aborted
    await expect(drawer).toBeHidden()
    await expect(trigger).toBeFocused()
    await trigger.click()
    const text = drawer.getByRole('textbox', { name: '识别原文，可选择复制' })
    await expect(text).toHaveValue('新合成识别文本')
    release()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(text).toHaveValue('新合成识别文本')
    await page.evaluate(() => window.dispatchEvent(new Event('mrr-test-revoke')))
    await expect(drawer).toHaveCount(0)
    await expect(page.getByRole('textbox', { name: '识别原文，可选择复制' })).toHaveCount(0)
    await expect.poll(() => page.locator('body').evaluate(el => !el.classList.contains('el-popup-parent--hidden'))).toBe(true)
  })
}

for (const [palette, scheme, width] of [['mrr', 'dark', 390], ['gr8r', 'light', 1366]] as const) {
  test(`${palette}/${scheme} 动态原图弹窗会话切换取消请求并清除旧影像`, async ({ page }) => {
    let release!: () => void
    let requests = 0
    await page.route('**/api/v1/img/content/11', async (route) => {
      const first = ++requests === 1
      if (first) { await new Promise<void>((resolve) => { release = resolve }) }
      const w = first ? 400 : 595
      await route.fulfill({ contentType: 'image/svg+xml', body: `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="842"><rect width="${w}" height="842" fill="white"/></svg>` }).catch(() => {})
    })
    await page.route('**/api/v1/response-metrics/frontend/batch', route => route.fulfill({ json: { code: 200, data: null } }))
    await page.setViewportSize({ width, height: 844 })
    await page.goto(`/__dynamic-scan-overlays?palette=${palette}&scheme=${scheme}`)
    const trigger = page.getByRole('button', { name: '打开影像核对', exact: true })
    const dialog = page.getByRole('dialog', { name: '影像核对 #11', exact: true })
    const closed = page.getByTestId('scan-close-count')
    await trigger.click()
    await expect(dialog.locator('.mrr-dialog-shell--detail')).toBeVisible()
    await expect(dialog.getByRole('status', { name: '内容加载中' })).toBeVisible()
    await expect.poll(() => requests).toBe(1)
    const aborted = page.waitForEvent('requestfailed', request => request.url().endsWith('/api/v1/img/content/11'))
    await page.evaluate(() => window.dispatchEvent(new Event('mrr-test-replace-token')))
    await aborted
    await expect(dialog).toHaveCount(0)
    await expect(closed).toHaveText('1')
    await expect.poll(() => page.locator('body').evaluate(el => !el.classList.contains('el-popup-parent--hidden'))).toBe(true)
    release()
    await trigger.click()
    const img = dialog.getByAltText('待核对影像')
    await expect.poll(() => img.evaluate((el: HTMLImageElement) => el.complete && el.naturalWidth === 595)).toBe(true)
    const url = await img.getAttribute('src')
    await page.evaluate(() => window.dispatchEvent(new Event('mrr-test-replace-token')))
    // A repeated event with an unchanged token is not a session change.
    await expect(dialog).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(dialog).toHaveCount(0)
    await expect(closed).toHaveText('2')
    await expect(trigger).toBeFocused()
    expect(await page.evaluate(async (source) => {
      try { await fetch(source!); return false }
      catch { return true }
    }, url)).toBe(true)
  })
}

test('同token重新登录关闭原图与OCR，释放原图资源并取消任务读取', async ({ page }) => {
  await page.route('**/api/v1/img/content/11', route => route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="595" height="842"><rect width="595" height="842" fill="white"/></svg>' }))
  await page.route('**/api/v1/scan/11/ocr?*', route => route.fulfill({ json: { code: 200, data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '旧会话合成文本' } } }))
  let release!: () => void
  let started = false
  await page.route('**/api/v1/archive-records/1/ocr/jobs', async (route) => {
    started = true
    await new Promise<void>((resolve) => { release = resolve })
    await route.fulfill({ json: { code: 200, data: [] } }).catch(() => {})
  })
  await page.route('**/api/v1/response-metrics/frontend/batch', route => route.fulfill({ json: { code: 200, data: null } }))
  try {
    await page.goto('/__dynamic-scan-overlays?palette=mrr&scheme=light')
    await page.getByRole('button', { name: '识别文字', exact: true }).click()
    const drawer = page.getByRole('dialog', { name: '影像文字识别', exact: true })
    await expect(drawer.getByRole('textbox', { name: '识别原文，可选择复制' })).toHaveValue('旧会话合成文本')
    await expect.poll(() => started).toBe(true)
    const aborted = page.waitForEvent('requestfailed', request => request.url().endsWith('/api/v1/archive-records/1/ocr/jobs'))
    await page.evaluate(() => window.dispatchEvent(new Event('mrr-test-replace-session')))
    await aborted
    await expect(drawer).toBeHidden()
    await expect(page.getByRole('textbox', { name: '识别原文，可选择复制' })).not.toBeVisible()
    release()
    await page.getByRole('button', { name: '打开影像核对', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '影像核对 #11', exact: true })
    const img = dialog.getByAltText('待核对影像')
    await expect.poll(() => img.evaluate((el: HTMLImageElement) => el.complete && el.naturalWidth === 595)).toBe(true)
    const url = await img.getAttribute('src')
    await page.evaluate(() => window.dispatchEvent(new Event('mrr-test-replace-session')))
    await expect(dialog).toHaveCount(0)
    await expect(page.getByTestId('scan-close-count')).toHaveText('1')
    expect(await page.evaluate(async (source) => {
      try { await fetch(source!); return false }
      catch { return true }
    }, url)).toBe(true)
    await expect.poll(() => page.locator('body').evaluate(el => !el.classList.contains('el-popup-parent--hidden'))).toBe(true)
  }
  finally { release?.() }
})

test('分类审核写入失败必须先刷新，拒绝状态不显示为错误', async ({ page }) => {
  let status = 'PENDING'
  let writes = 0
  let release!: () => void
  await page.route('**/api/v1/classification/jobs/synthetic-job-a/suggestions?*', route => route.fulfill({ json: { code: 200, data: [{ id: 1, scanId: 11, suggestedType: 1, ruleScore: 90, reviewStatus: status, autoStatus: 'NONE', reasonCode: 'SYNTHETIC' }] } }))
  await page.route('**/api/v1/ocr/jobs/synthetic-job-a/items?*', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/medical-record-types', route => route.fulfill({ json: { code: 200, data: [{ value: 1, label: '合成类型' }] } }))
  await page.route('**/api/v1/classification/suggestions/1/review', async (route) => {
    const attempt = ++writes
    if (attempt === 1) {
      await new Promise<void>((resolve) => { release = resolve })
      await route.fulfill({ status: 500, json: { code: 500, message: 'synthetic failure' } })
    }
    else {
      status = 'REJECTED'
      await route.fulfill({ json: { code: 200, data: null } })
    }
  })
  await page.route('**/api/v1/response-metrics/frontend/batch', route => route.fulfill({ json: { code: 200, data: null } }))
  try {
    await page.goto('/__dynamic-scan-overlays?palette=mrr&scheme=light&classification=1')
    const row = page.locator('.el-table__row').filter({ hasText: 'SYNTHETIC' })
    await expect(row.getByText('待审核', { exact: true })).toHaveClass(/mrr-status-tag__label/)
    const confirm = row.getByRole('button', { name: '确认', exact: true })
    const reject = row.getByRole('button', { name: '拒绝', exact: true })
    await confirm.click()
    await expect.poll(() => writes).toBe(1)
    await expect(reject).toBeDisabled()
    await expect(page.getByRole('button', { name: '返回首批 / 刷新' })).toBeDisabled()
    release()
    await expect(page.getByText('审核结果未确认，请刷新核对实际状态')).toBeVisible()
    await expect(confirm).toBeDisabled()
    await expect(reject).toBeDisabled()
    await page.getByRole('button', { name: '返回首批 / 刷新' }).click()
    await expect(reject).toBeEnabled()
    await reject.click()
    await expect(row.locator('.mrr-status-tag')).toHaveClass(/mrr-status-tag--neutral/)
    await expect(row.getByText('已拒绝', { exact: true })).toBeVisible()
    await expect(reject).toHaveCount(0)
    expect(writes).toBe(2)
  }
  finally { release?.() }
})

test('分类审核从建议和未匹配行打开原图后回到各自按钮', async ({ page }) => {
  await page.route('**/api/v1/classification/jobs/synthetic-job-a/suggestions?*', route => route.fulfill({ json: { code: 200, data: [{ id: 1, scanId: 11, suggestedType: 1, ruleScore: 90, reviewStatus: 'PENDING', autoStatus: 'NONE' }] } }))
  await page.route('**/api/v1/ocr/jobs/synthetic-job-a/items?*', route => route.fulfill({ json: { code: 200, data: [{ scanId: 12, status: 'NO_MATCH' }] } }))
  await page.route('**/api/v1/medical-record-types', route => route.fulfill({ json: { code: 200, data: [{ value: 1, label: '合成类型' }] } }))
  await page.route(/\/api\/v1\/img\/content\/(11|12)$/, route => route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="100" height="200"/>' }))
  await page.route('**/api/v1/response-metrics/frontend/batch', route => route.fulfill({ json: { code: 200, data: null } }))
  await page.goto('/__dynamic-scan-overlays?palette=mrr&scheme=light&classification=1')
  for (const id of [11, 12]) {
    const row = page.locator('.el-table__row').filter({ has: page.getByText(String(id), { exact: true }) })
    const trigger = row.getByRole('button', { name: '核对原图' })
    await trigger.click()
    const preview = page.getByRole('dialog', { name: `影像核对 #${id}`, exact: true })
    await expect(preview.getByAltText('待核对影像')).toBeVisible()
    if (id === 11) {
      await page.keyboard.press('Escape')
    }
    else {
      await preview.locator('.el-dialog__headerbtn').click()
    }
    await expect(preview).toHaveCount(0)
    await expect(trigger).toBeFocused({ timeout: 3000 })
  }
})
