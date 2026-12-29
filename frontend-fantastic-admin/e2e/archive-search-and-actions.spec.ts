import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'

const reply = (data: unknown) => ({ code: 200, message: 'success', data })

const TINY_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==',
  'base64',
)

async function mockArchive(page: import('@playwright/test').Page, history: unknown[] = []) {
  await page.route('**/mock/scan-*.png', route => route.fulfill({ status: 200, contentType: 'image/png', body: TINY_PNG }))
  await page.route('**/api/v1/img/search?**', route => route.fulfill({
    json: reply([1, 2].map(page => ({
      id: 94000 + page,
      brxh: 'SYNTH-94000',
      bah: '00009401',
      sjh: '',
      filename: `synthetic-${page}.png`,
      btype: 3,
      pages: 1,
      uploadFlag: 1,
      img_url: `/mock/scan-${page}.png`,
    }))),
  }))
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({
    json: reply({ bah: '00009401', name: '合成患者', department: '合成科室' }),
  }))
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({
    json: reply(route.request().method() === 'GET' ? history : {}),
  }))
}

test('未查询时：字段有可见标签与辅助规则说明，不显示刷新，最近查询可直接打开', async ({ page }) => {
  const searchedAt = new Date(Date.now() - 60_000).toISOString()
  await mockArchive(page, [
    { id: 1, bah: '00009401', sjh: '', success: true, imageCount: 2, queryCount: 3, favorite: false, searchedAt },
    { id: 2, bah: '00009402', sjh: '', success: false, imageCount: 0, queryCount: 0, favorite: false, searchedAt },
  ])
  await page.goto('/archive')

  await expect(page.getByRole('heading', { name: '住院病案' })).toBeVisible({ timeout: 20_000 })
  const searchCard = page.locator('.search-card')
  await expect(searchCard).toHaveClass(/is-labelled/)
  await expect(page.locator('.archive-title__icon')).toBeVisible()
  await expect(searchCard.locator('.search-field__label')).toHaveText(['病案号', '上架号', '身份证号'])
  await expect(searchCard.locator('.search-hint')).toContainText('10000000')
  await expect(searchCard.locator('.search-hint')).toHaveClass(/sr-only/)
  const rules = page.getByRole('button', { name: '查询规则', exact: true })
  await rules.focus()
  await expect(page.locator('.mrr-info-tip-content:visible')).toContainText('10000000')
  await page.keyboard.press('Escape')
  await expect(page.locator('.mrr-info-tip-content:visible')).toHaveCount(0)
  await expect(rules).toBeFocused()
  await expect.poll(() => searchCard.getByRole('button', { name: '查询', exact: true }).evaluate(el => el.getBoundingClientRect().width)).toBeGreaterThanOrEqual(96)
  await expect(page.getByRole('button', { name: '刷新', exact: true })).toHaveCount(0)

  // 病案号 ≥ 10000000 时上架号标签提示必填。
  await page.locator('input[name="archive-bah"]').fill('10000001')
  await expect(searchCard.locator('.search-field__label').nth(1)).toContainText('（必填）')
  await page.locator('input[name="archive-bah"]').fill('')

  const recent = page.locator('.archive-empty-recent')
  await expect(recent.getByRole('heading', { name: '最近查询', level: 3 })).toBeVisible()
  const rows = recent.locator('.recent-lookups__item')
  await expect(rows).toHaveCount(1)
  await expect(rows.first()).toContainText('00009401')

  await rows.first().click()
  await expect.poll(() => new URL(page.url()).searchParams.get('bah')).toBe('00009401')
  await expect(page.locator('.inline-image-viewport img.preview-image')).toBeVisible()

  // 查询后回到紧凑侧栏：标签与说明收起，刷新与最近查询弹层入口恢复。
  await expect(searchCard).not.toHaveClass(/is-labelled/)
  await expect(page.locator('.archive-title__icon')).toHaveCount(0)
  await expect(searchCard.locator('.search-hint')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '刷新', exact: true })).toBeVisible()
})

test('底部操作区：选中数量只显示一次，选择前三项导出禁用，整份下载始终可用', async ({ page }) => {
  await mockArchive(page)
  await page.goto('/archive?bah=00009401')

  const actions = page.locator('.archive-bottom-actions')
  await expect(actions).toBeVisible({ timeout: 20_000 })
  await expect(actions.locator('.archive-selection-count')).toHaveText(/已选\s*0\s*张/)

  const selection = actions.getByRole('group', { name: /对已选 0 张影像的操作/ })
  for (const name of [/导出选中 ZIP（0）/, /打印选中页面（0）/, /导出选中 PDF（0）/]) {
    await expect(selection.getByRole('button', { name })).toBeDisabled()
  }
  await expect(actions.getByRole('button', { name: /下载病案/ })).toBeEnabled()

  await page.locator('.thumb-item').first().hover()

  await page.locator('.thumb-check').first().click()
  await expect(actions.locator('.archive-selection-count')).toHaveText(/已选\s*1\s*张/)
  await expect(actions.getByRole('button', { name: /导出选中 ZIP（1）/ })).toBeEnabled()
  await expect(actions.getByRole('button', { name: /打印选中页面（1）/ })).toBeEnabled()
  await expect(actions.getByRole('button', { name: /导出选中 PDF（1）/ })).toBeEnabled()

  // 三个按钮与整份下载都在 320px 侧栏内，不溢出。
  const overflow = await actions.evaluate((element) => {
    const box = element.getBoundingClientRect()
    return [...element.querySelectorAll('.el-button')].some((button) => {
      const rect = button.getBoundingClientRect()
      return rect.left < box.left - 1 || rect.right > box.right + 1
    })
  })
  expect(overflow).toBe(false)
})

test('影像已返回但病案信息尚在加载时，整份下载等待查询完成', async ({ page }) => {
  await mockArchive(page)
  let release!: () => void
  const gate = new Promise<void>((resolve) => { release = resolve })
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, async (route) => {
    await gate
    await route.fulfill({ json: reply([]) }).catch(() => {})
  })
  try {
    await page.goto('/archive?bah=00009401')
    const whole = page.locator('.archive-bottom-actions').getByRole('button', { name: /下载病案/ })
    await expect(whole).toBeVisible()
    await expect(whole).toBeDisabled({ timeout: 1500 })
    release()
    await expect(whole).toBeEnabled()
  }
  finally { release() }
})

test('整档任务由预估三页核定为两页后继续轮询并下载一次', async ({ page }) => {
  await mockArchive(page)
  const id = 'synthetic-whole-replan'
  const payload = Buffer.from('synthetic-whole-export')
  const job = {
    id,
    format: 'ZIP',
    scope: 'WHOLE_ARCHIVE',
    plannedCount: 2,
    processedCount: 0,
    failedCount: 0,
    estimatedBytes: payload.length,
    outputBytes: 0,
    cancelRequested: false,
    fileName: 'synthetic.zip',
  }
  const path = '**/api/v1/archive-exports/jobs'
  await page.route(path, route => route.fulfill({ json: reply({ ...job, status: 'PENDING', plannedCount: 3 }) }))
  let polls = 0
  await page.route(`${path}/${id}`, route => route.fulfill({
    json: reply(++polls === 1
      ? { ...job, status: 'PROCESSING', processedCount: 1 }
      : { ...job, status: 'SUCCESS', processedCount: 2, outputBytes: payload.length }),
  }))
  let downloads = 0
  await page.route(`${path}/${id}/download`, (route) => {
    downloads++
    return route.fulfill({ contentType: 'application/zip', body: payload })
  })
  await page.goto('/archive?bah=00009401')
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.locator('.archive-bottom-actions').getByRole('button', { name: /下载病案/ }).click(),
  ])
  const chunks = []
  for await (const chunk of await download.createReadStream()) { chunks.push(chunk) }
  expect(Buffer.concat(chunks)).toEqual(payload)
  expect(polls).toBe(2)
  expect(downloads).toBe(1)
})

test('异步导出下载拒绝过期内容版本，手动重试正确版本后保存', async ({ page }) => {
  await mockArchive(page)
  await page.addInitScript(() => Object.defineProperty(window, 'showSaveFilePicker', { configurable: true, value: undefined }))
  const id = 'synthetic-representation-job'
  const sha256 = 'a'.repeat(64)
  const payload = Buffer.from('synthetic-export')
  const job = {
    id,
    format: 'ZIP',
    scope: 'SELECTED_IMAGES',
    plannedCount: 1,
    processedCount: 1,
    failedCount: 0,
    estimatedBytes: payload.length,
    outputBytes: payload.length,
    sha256,
    cancelRequested: false,
    fileName: 'synthetic.zip',
  }
  await page.route('**/api/v1/archive-exports/jobs', route => route.fulfill({ json: reply({ ...job, status: 'PENDING' }) }))
  let polls = 0
  await page.route(`**/api/v1/archive-exports/jobs/${id}`, (route) => {
    polls++
    if (polls === 1) {
      return route.fulfill({ status: 503, json: { code: 503, message: 'synthetic transient failure' } })
    }
    return route.fulfill({ json: reply({ ...job, status: 'SUCCESS' }) })
  })
  let downloads = 0
  let matching = false
  await page.route(`**/api/v1/archive-exports/jobs/${id}/download`, (route) => {
    downloads++
    return route.fulfill({ status: 200, contentType: 'application/zip', headers: { etag: `"${matching ? sha256 : 'b'.repeat(64)}"` }, body: payload })
  })
  let saved = 0
  page.on('download', () => { saved++ })
  await page.goto('/archive?bah=00009401')
  await page.locator('.thumb-item').first().hover()
  await page.locator('.thumb-check').first().click()
  await page.getByRole('button', { name: /导出选中 ZIP（1）/ }).click()
  await expect(page.getByText('导出文件已生成，但下载未完成：导出文件版本已变化，请刷新任务后重试', { exact: true })).toBeVisible()
  expect(polls).toBe(2)
  expect(downloads).toBe(1)
  expect(saved).toBe(0)
  matching = true
  const result = page.waitForEvent('download')
  await page.getByRole('button', { name: '重新下载选中 ZIP', exact: true }).click()
  const download = await result
  const stream = await download.createReadStream()
  const chunks = []
  for await (const chunk of stream) { chunks.push(chunk) }
  expect(Buffer.concat(chunks)).toEqual(payload)
  expect(downloads).toBe(2)
})

test('浏览器拒绝删除选页记录时仍能刷新且不会恢复旧勾选', async ({ page }) => {
  await mockArchive(page)
  await page.goto('/archive?bah=00009401')
  await page.locator('.thumb-item').first().hover()
  await page.locator('.thumb-check').first().click()
  await expect(page.locator('.archive-selection-count')).toHaveText(/已选\s*1\s*张/)
  await page.evaluate(() => {
    const remove = Storage.prototype.removeItem
    Storage.prototype.removeItem = function (key) {
      if (key.startsWith('MRR-ADMIN:archive-selection:')) { throw new DOMException('synthetic', 'SecurityError') }
      remove.call(this, key)
    }
  })
  const refresh = page.waitForRequest(req => new URL(req.url()).pathname.endsWith('/img/search'), { timeout: 5000 })
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await refresh
  await expect(page.locator('.thumb-item')).toHaveCount(2)
  await expect(page.locator('.archive-selection-count')).toHaveText(/已选\s*0\s*张/)
})

test('选中 ZIP 进度被拒后撤下任务，重新选择不能取消旧任务', async ({ page }) => {
  await mockArchive(page)
  const job = {
    id: 'synthetic-denied',
    format: 'ZIP',
    scope: 'SELECTED_IMAGES',
    status: 'PROCESSING',
    plannedCount: 1,
    processedCount: 0,
    failedCount: 0,
    estimatedBytes: 12,
    outputBytes: 0,
    cancelRequested: false,
  }
  const gate = Promise.withResolvers<void>()
  const unexpected: string[] = []
  await page.route('**/api/v1/archive-exports/jobs', route => route.fulfill({ json: reply(job) }))
  await page.route('**/api/v1/archive-exports/jobs/synthetic-denied/**', (route) => {
    unexpected.push(route.request().url())
    return route.abort()
  })
  await page.route('**/api/v1/archive-exports/jobs/synthetic-denied', async (route) => {
    await gate.promise
    await route.fulfill({ status: 403, json: { code: 403, message: '合成拒绝' } })
  })
  await page.goto('/archive?bah=00009401')
  await page.locator('.thumb-item').first().hover()
  await page.locator('.thumb-check').first().click()
  const start = page.getByRole('button', { name: /导出选中 ZIP（1）/ })
  await start.click()
  try {
    await expect(page.getByRole('button', { name: /取消选中 ZIP/ })).toBeVisible()
  }
  finally { gate.resolve() }
  await expect(page.getByText('导出访问已被拒绝，请重新确认权限', { exact: true })).toBeVisible()
  await expect(start).toBeVisible()
  await page.locator('.thumb-item').nth(1).hover()
  await page.locator('.thumb-check').nth(1).click()
  await expect(page.getByRole('button', { name: /导出选中 ZIP（2）/ })).toBeVisible()
  expect(unexpected).toEqual([])
})

test('查询与导出按权限原位置灰，部分授权不影响打印及其他按钮', async ({ page }) => {
  test.setTimeout(90000)
  await mockArchive(page)
  let permissions = ['record:read']
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enablePermission: true, enableMotion: false },
  })))
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: reply({ id: 315, username: 'synthetic-reader', roleCode: 'OPERATOR', status: 'active', permissions, mustChangePassword: false }),
  }))
  const requests: string[] = []
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname
    if (path.includes('/archive-exports/') || path.endsWith('/search/archive-cases')) { requests.push(path) }
  })
  const identity = page.locator('[name=archive-id-card]')
  const controls = page.locator('.archive-bottom-actions')
  const zip = controls.getByRole('button', { name: /导出选中 ZIP/ })
  const pdf = controls.getByRole('button', { name: /导出选中 PDF/ })
  const whole = controls.getByRole('button', { name: /下载病案/ })
  const print = controls.getByRole('button', { name: /打印选中页面/ })
  const positions = new Map<number, number[][]>()
  for (const grants of [[], ['record:download'], ['record:pdf:export', 'search:read'], ['record:download', 'record:pdf:export', 'search:read']]) {
    permissions = ['record:read', ...grants]
    await page.setViewportSize({ width: 1366, height: 768 })
    await page.goto('/archive?bah=00009401')
    await expect(whole).toBeVisible()
    // 同一账号重新进入可恢复勾选，四种授权均在只选首张时测量。
    const first = page.locator('.thumb-check').first()
    await expect(first).not.toHaveAttribute('aria-disabled', 'true')
    if (await first.getAttribute('aria-checked') !== 'true') { await first.click() }
    await expect(controls.locator('.archive-selection-count')).toHaveText(/已选\s*1\s*张/)
    await expect(print).toBeEnabled()
    for (const [button, allowed] of [[zip, grants.includes('record:download')], [whole, grants.includes('record:download')], [pdf, grants.includes('record:pdf:export')]] as const) {
      if (allowed) { await expect(button).toBeEnabled() }
      else {
        await expect(button).toBeDisabled()
        await expect(button).toHaveAccessibleDescription(/无.*权限/)
        await expect(button.locator('.lucide-lock-keyhole')).toBeVisible()
        await button.dispatchEvent('click')
      }
    }
    await expect(identity).toBeEnabled({ enabled: grants.includes('search:read') })
    await expect(page.locator('[name=archive-bah]')).toBeEnabled()
    await expect(page.locator('[name=archive-sjh]')).toBeEnabled()
    for (const width of [1440, 1366, 1100, 1024, 768, 390, 320]) {
      await page.setViewportSize({ width, height: 768 })
      await page.evaluate(async () => {
        await document.fonts.ready
        await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
      })
      // 比较整个输入框边界。Element Plus 会给可输入状态的清除按钮预留内部空间。
      const geometry = await page.locator('.archive-bottom-actions button, .search-card .archive-identifier-input, .id-card-search-fields button').evaluateAll(els => els.map((el) => {
        const r = el.getBoundingClientRect()
        return [r.x, r.y, r.width, r.height].map(Math.round)
      }))
      expect(geometry).toHaveLength(9)
      if (!grants.length) { positions.set(width, geometry) }
      else { expect(geometry).toEqual(positions.get(width)) }
    }
  }
  expect(requests).toEqual([])
})
