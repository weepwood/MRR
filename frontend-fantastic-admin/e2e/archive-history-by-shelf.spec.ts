import { expect, test } from '@playwright/test'
import { holdRequest } from './helpers/reader-sample'

test('只输上架号自动关联同证件三次住院，跨病案号切换时保持当前选择', async ({ page }, info) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  const requests: string[] = []
  page.on('request', (request) => {
    if (request.url().endsWith('/search/archive-history')) { requests.push(request.postData() || '') }
  })
  await page.goto('/archive?sjh=88003002')
  const cases = page.locator('.archive-case-card .case-item')
  await expect(cases).toHaveCount(3)
  const header = page.locator('.case-history .case-header')
  await expect(header).toContainText('历史病案')
  const countLabel = header.locator('.history-count')
  await expect(countLabel).toHaveText('3 次住院')
  await countLabel.hover()
  const hint = page.locator('.mrr-tooltip:visible')
  await expect(hint).toHaveText('仅统计当前关联的住院病案，不代表患者全部住院次数。')
  await page.keyboard.press('Escape')
  await expect(hint).toHaveCount(0)
  expect(await header.evaluate((el) => {
    const title = el.querySelector('strong')!.getBoundingClientRect()
    const count = el.querySelector('.history-count')!.getBoundingClientRect()
    const centerOffset = (title.top + title.bottom - count.top - count.bottom) / 2
    return Math.abs(centerOffset) <= 1 && count.left > title.right && count.left - title.right <= 12
  })).toBe(true)
  await expect(cases.last()).toBeInViewport({ ratio: 0.95 })
  await expect(cases.first()).toContainText('88003002')
  await expect(page.locator('.history-columns')).toHaveText('入院日期科室病案号上架号')
  await expect.poll(() => cases.evaluateAll(rows => rows.every(row => row.clientHeight < 44 && row.scrollWidth <= row.clientWidth))).toBeTruthy()
  await expect(cases.first()).toHaveAttribute('aria-current', 'true')
  await expect(cases.first().locator('.admission-date')).toHaveCSS('font-weight', '400')
  await expect(cases.first().locator('.history-department')).toHaveCSS('font-weight', '400')
  expect(await cases.first().evaluate((row) => {
    const active = getComputedStyle(row)
    const normal = getComputedStyle(row.nextElementSibling!)
    return active.color !== normal.color && active.backgroundColor !== normal.backgroundColor
  })).toBe(true)
  await expect(page.locator('.archive-case-card')).not.toContainText('88003004')
  await expect(page.locator('.patient-card')).toContainText('普外科')
  await expect(page.locator('.patient-field--name .field-value')).toHaveCSS('font-weight', '400')
  const recordNumber = page.locator('.patient-field--record-number .field-value')
  const date = page.locator('.patient-field--admission-time .field-value')
  expect((await recordNumber.boundingBox())!.x).toBeCloseTo((await date.boundingBox())!.x, 0)
  const codes = cases.locator('.history-code')
  await expect(codes).toHaveCount(6)
  const mono = await recordNumber.evaluate(el => getComputedStyle(el).fontFamily)
  expect(mono).toContain('monospace')
  expect(await codes.evaluateAll((nodes, font) => nodes.every((node) => {
    const style = getComputedStyle(node)
    return style.fontFamily === font && style.fontWeight === '400' && node.clientHeight <= Number.parseFloat(style.lineHeight) + 1
  }), mono)).toBe(true)
  await expect(page.locator('.thumb-item')).toHaveCount(3)
  await page.screenshot({ path: info.outputPath('history.png') })
  await cases.filter({ hasText: '88003003' }).click()
  await expect(page.locator('.patient-card')).toContainText('骨科')
  await expect(page.locator('.case-item.active')).toContainText('88003003')
  await expect(page.locator('.thumb-item')).toHaveCount(3)
  await expect.poll(() => page.locator('.archive-sidebar').evaluate(el => el.clientWidth)).toBeGreaterThanOrEqual(350)
  await page.setViewportSize({ width: 1366, height: 720 })
  await expect(cases.last()).toBeInViewport({ ratio: 0.98 })
  await expect.poll(() => page.locator('.case-list').evaluate((el) => {
    const header = el.querySelector('.history-columns')!.getBoundingClientRect()
    const visible = Array.from(el.querySelectorAll('.case-item')).filter((row) => {
      const bounds = row.getBoundingClientRect()
      return bounds.top >= header.bottom - 1 && bounds.bottom <= el.getBoundingClientRect().bottom + 1
    })
    return visible.length
  })).toBeGreaterThanOrEqual(2)
  expect(requests.map(body => JSON.parse(body))).toEqual([{ sjh: '88003002' }, { sjh: '88003002' }])
  await page.goto('/archive?sjh=88003004')
  await expect(page.locator('.patient-card')).toContainText('眼科')
  await expect(cases).toHaveCount(0)
})

test('日期悬停可核对入院时分和秒，切换后不残留旧时间，只有日期时不补时间', async ({ page }) => {
  await page.goto('/archive?sjh=88003002')
  const dates = page.locator('.case-history .admission-date')
  const patient = page.locator('.patient-card .admission-date')
  const tip = page.locator('.mrr-tooltip:visible')
  await expect(dates).toHaveText(['2025-06-08', '2026-03-12', '2024-01-20'])
  await expect(patient).toHaveText('2025-06-08')
  await expect(patient).toHaveCSS('text-decoration-line', 'none')
  await expect(dates.first()).toHaveCSS('text-decoration-line', 'none')
  await expect(dates.nth(1)).toHaveCSS('text-decoration-line', 'none')
  await dates.last().hover()
  await expect(dates.last()).toHaveCSS('text-decoration-line', 'none')
  await dates.first().hover()
  await expect(dates.first()).toHaveCSS('text-decoration-line', 'underline')
  await expect(dates.first()).toHaveCSS('text-decoration-style', 'dashed')
  expect(await dates.first().evaluate(el => getComputedStyle(el).textDecorationColor === getComputedStyle(el).color)).toBe(true)
  await expect(tip).toHaveText('2025-06-08 09:35')
  await page.keyboard.press('Escape')
  await expect(tip).toHaveCount(0)
  await patient.hover()
  await expect(patient).toHaveCSS('text-decoration-line', 'underline')
  await expect(patient).toHaveCSS('text-decoration-style', 'dashed')
  await expect(dates.first()).toHaveCSS('text-decoration-line', 'none')
  await expect(tip).toHaveText('2025-06-08 09:35')
  await page.mouse.move(0, 0)
  await expect(patient).toHaveCSS('text-decoration-line', 'none')
  await expect(tip).toHaveCount(0)
  await dates.nth(1).click()
  await expect(patient).toHaveText('2026-03-12')
  await expect(page.locator('.mrr-tooltip:visible').filter({ hasText: '2025-06-08' })).toHaveCount(0)
  await patient.focus()
  await expect(patient).toHaveCSS('text-decoration-line', 'none')
  await expect(tip).toHaveText('2026-03-12 14:20:08')
  await dates.last().click()
  await expect(patient).toHaveText('2024-01-20')
  await expect(patient).not.toHaveAttribute('tabindex')
  await expect(patient).not.toHaveClass(/has-time/)
  await patient.hover()
  await expect(patient).toHaveCSS('text-decoration-line', 'none')
  await expect(tip).toHaveCount(0)
})

test('从 HIS 切换获准病案时只走外部会话，不发内部查询', async ({ page }) => {
  const returned = [
    { bah: '10800001', sjh: '88003002', department: '普外科', patientName: '测试患者', admissionTime: '2025-06-08T09:35' },
    { bah: '10800002', sjh: '88003003', department: '骨科', patientName: '测试患者' },
  ]
  const internal: string[] = []
  const opened: string[] = []
  page.on('request', (req) => {
    if (req.url().includes('/api/v1/search/')) { internal.push(req.url()) }
  })
  await page.route('**/api/v1/external/archive/context**', route => route.fulfill({ json: { code: 200, data: {
    clientId: 'synthetic',
    externalUserId: 'test',
    allowDownload: false,
    history: true,
    expiresIn: 60,
    cases: returned,
  } } }))
  await page.route('**/api/v1/external/archive/images**', (route) => {
    opened.push(new URL(route.request().url()).searchParams.get('sjh') || '')
    return route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.goto('/archive?external=ticket&bah=10800001&sjh=88003002')
  await expect.poll(() => opened).toEqual(['88003002'])
  await page.locator('.history-count').focus()
  await expect(page.locator('.mrr-tooltip:visible')).toContainText('不代表患者全部住院次数')
  await page.keyboard.press('Escape')
  await expect(page.locator('.mrr-tooltip:visible')).toHaveCount(0)
  const admission = page.locator('.case-item .admission-date').first()
  await expect(admission).toHaveCSS('text-decoration-line', 'none')
  await admission.hover()
  await expect(admission).toHaveCSS('text-decoration-line', 'underline')
  await expect(page.locator('.mrr-tooltip:visible')).toHaveText('2025-06-08 09:35')
  await page.locator('.case-item').filter({ hasText: '骨科' }).click()
  await expect.poll(() => opened).toEqual(['88003002', '88003003'])
  expect(internal).toEqual([])
})

test('HIS 测试台按上架号生成只读历史请求，不混入先前的批量条件和下载权限', async ({ page }) => {
  await page.goto('/auth-test')
  await page.getByRole('tab', { name: '外部影像票据', exact: true }).click()
  await page.getByRole('textbox', { name: '单个上架号' }).fill('88003002')
  await page.getByRole('textbox', { name: '多个病案号' }).fill('123456')
  const download = page.getByRole('switch', { name: '允许下载' })
  await download.press('Space')
  const generate = page.getByRole('button', { name: '从表单生成实际 JSON' })
  const body = page.getByRole('textbox', { name: '实际发送的原始 JSON' })
  await generate.click()
  expect(JSON.parse(await body.inputValue())).toMatchObject({ allowDownload: true, bahs: ['123456'] })
  await page.getByRole('switch', { name: '关联历史病案' }).press('Space')
  await expect(download).toBeDisabled()
  await expect(body).toHaveValue('')
  await generate.click()
  expect(JSON.parse(await body.inputValue())).toEqual({
    externalUserId: 'HIS-USER-10086',
    scope: 'HISTORY',
    sjh: '88003002',
    allowDownload: false,
  })
  await page.getByRole('textbox', { name: '单个上架号' }).fill('88003003')
  await expect(body).toHaveValue('')
})

test('历史列表独立滚动，换档重验时保持双列分类与操作位置，不保留旧病案影像', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  const longName = '骨科康复与关节置换术后综合医学治疗第三病区'
  const gate = holdRequest()
  let requests = 0
  await page.route('**/api/v1/search/archive-history**', async (route) => {
    requests++
    const reply = await route.fetch()
    const body = await reply.json()
    const rows = body.data
    rows[2].department = longName
    rows.splice(1, 0, ...Array.from({ length: 12 }, (_, index) => ({
      ...rows[1],
      sjh: String(89000000 + index),
      archiveId: String(11000 + index),
    })))
    if (requests === 2) { await gate.ready }
    await route.fulfill({ json: body })
  })
  const list = page.locator('.case-list')
  const selected = list.locator('.case-item').last()
  const positions = () => page.locator('.archive-case-card, .patient-card, .type-bar, .archive-bottom-actions').evaluateAll(
    nodes => nodes.map((node) => {
      const rect = node.getBoundingClientRect()
      return [Math.round(rect.top), Math.round(rect.height)]
    }),
  )
  await page.goto('/archive?sjh=88003002')
  await expect(list.locator('.case-item')).toHaveCount(15)
  await expect(page.locator('.preview-image.is-loaded')).toBeVisible()
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  for (const height of [720, 768]) {
    await page.setViewportSize({ width: 1366, height })
    await expect.poll(() => page.locator('.type-bar').evaluate(el => el.scrollHeight - el.clientHeight)).toBe(0)
    await expect(page.locator('.type-tab').last()).toBeInViewport({ ratio: 1 })
    await expect(page.locator('.archive-download-all')).toBeInViewport({ ratio: 1 })
    expect(await list.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
  }
  await selected.scrollIntoViewIfNeeded()
  const department = selected.locator('.history-department')
  await expect(department).toHaveAttribute('title', longName)
  expect(await department.evaluate(el => el.scrollWidth > el.clientWidth && getComputedStyle(el).textOverflow === 'ellipsis')).toBe(true)
  expect(await selected.evaluate(el => el.scrollWidth <= el.clientWidth && el.offsetHeight < 42)).toBe(true)
  const previous = await positions()
  expect(previous).toHaveLength(4)
  const offset = await list.evaluate(el => el.scrollTop)
  expect(offset).toBeGreaterThan(0)
  try {
    await selected.click()
    await expect.poll(() => requests).toBe(2)
    await expect(page.locator('.history-loading')).toBeAttached()
    await expect(page.locator('.preview-image, .thumb-item')).toHaveCount(0)
    await expect(page.locator('.patient-card')).not.toContainText('普外科')
    await expect(page.locator('.archive-download-all')).toBeDisabled()
    await expect(selected).toHaveAttribute('aria-current', 'true')
    await expect(selected).toHaveCSS('box-shadow', 'none')
    expect(await positions()).toEqual(previous)
    expect(await list.evaluate(el => el.scrollTop)).toBe(offset)
  }
  finally {
    gate.release()
  }
  await expect(page.locator('.patient-card')).toContainText(longName)
  const fullDepartment = page.getByRole('button', { name: '查看完整科室' })
  await expect(fullDepartment).toBeVisible()
  const field = (await page.locator('.patient-field--department .field-value').boundingBox())!
  expect(field.x).toBeCloseTo((await page.locator('.patient-field--name .field-value').boundingBox())!.x, 0)
  expect((await fullDepartment.boundingBox())!.x).toBeGreaterThanOrEqual(field.x + field.width - 1)
  await fullDepartment.click()
  await expect(page.locator('.mrr-info-tip-content:visible')).toHaveText(longName)
  await page.keyboard.press('Escape')
  await expect(page.locator('.preview-image.is-loaded')).toBeVisible()
  expect(await positions()).toEqual(previous)
  expect(await list.evaluate(el => el.scrollTop)).toBe(offset)
  await selected.click()
  await expect(page.locator('.preview-image.is-loaded')).toBeVisible()
  expect(requests).toBe(2)
})

test('目录重验不再包含目标住院时清空旧目录，不读取目标影像', async ({ page }) => {
  const images: string[] = []
  let requests = 0
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (url.pathname.endsWith('/img/search')) { images.push(url.searchParams.get('sjh') || '') }
  })
  await page.route('**/api/v1/search/archive-history**', async (route) => {
    if (++requests === 1) { await route.continue(); return }
    await route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.goto('/archive?sjh=88003002')
  await page.locator('.case-item').last().click()
  await expect(page.getByText('历史病案关联已变化，请重新查询')).toBeVisible()
  await expect(page.locator('.case-item, .preview-image, .patient-card, .archive-download-all')).toHaveCount(0)
  expect(images).toEqual(['88003002'])
})

test('自动关联临时失败只重试历史目录，保留患者与当前影像', async ({ page }) => {
  let images = 0
  let queries = 0
  page.on('request', (r) => {
    if (new URL(r.url()).pathname.endsWith('/img/search')) { images++ }
  })
  await page.route('**/api/v1/search/archive-history**', route => ++queries === 1
    ? route.fulfill({ status: 503, json: { code: 503, message: '暂时不可用' } })
    : route.continue())
  await page.goto('/archive?sjh=88003002')
  await expect(page.locator('.patient-card')).toContainText('普外科')
  await expect(page.locator('.preview-image').first()).toBeVisible()
  const status = page.locator('.archive-history-notice')
  await expect(status).toContainText('历史病案加载失败')
  await status.getByRole('button', { name: '重试' }).click()
  await expect(page.locator('.archive-case-card .case-item')).toHaveCount(3)
  await expect(status).toHaveCount(0)
  await expect(page.locator('.patient-card')).toContainText('普外科')
  expect([images, queries]).toEqual([1, 2])
})

test('历史目录超限保留本次影像，只显示简短提示', async ({ page }) => {
  await page.route('**/api/v1/search/archive-history**', route => route.fulfill({
    status: 409,
    json: { code: 409, message: '历史病案数量超过上限，请分次指定病案' },
  }))
  await page.goto('/archive?sjh=88003002')
  const status = page.locator('.archive-history-notice')
  await expect(status).toContainText('历史病案数量超过上限')
  await expect(status.getByRole('button')).toHaveCount(0)
  await expect(page.locator('.patient-card')).toContainText('普外科')
  await expect(page.locator('.preview-image').first()).toBeVisible()
})

test('换账号后旧住院目录迟到也不能恢复患者、选页、影像和输出入口', async ({ page }) => {
  const gate = holdRequest()
  const pending = holdRequest()
  const delivered = holdRequest()
  let requests = 0
  await page.route('**/api/v1/search/archive-history**', async (route) => {
    if (++requests === 1) { await route.continue(); return }
    const response = await route.fetch()
    pending.release()
    await gate.ready
    try {
      await route.fulfill({ response })
    }
    finally {
      delivered.release()
    }
  })
  try {
    await page.goto('/archive?sjh=88003002')
    await expect(page.locator('.case-item')).toHaveCount(3)
    await expect(page.locator('.patient-card')).toContainText('普外科')
    await expect(page.locator('.preview-image.is-loaded')).toBeVisible()
    await page.locator('.thumb-check').first().click()
    await expect(page.locator('.archive-selection-count')).toContainText('已选 1 张')
    await page.locator('.case-item').filter({ hasText: '88003003' }).click()
    await pending.ready
    await expect(page.locator('.preview-image, .thumb-item')).toHaveCount(0)
    await page.evaluate(async () => {
      const path = '/src/store/modules/user.ts'
      const { useUserStore } = await import(path)
      useUserStore().setSession({
        token: 'synthetic-reader-replacement',
        user: { id: 91002, username: 'synthetic-reader', permissions: ['search:read', 'record:read', 'record:download'] },
      })
    })
    await expect(page.locator('.preview-image, .thumb-item, .patient-card')).toHaveCount(0)
  }
  finally {
    gate.release()
  }
  await delivered.ready
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(page.locator('.case-item, .preview-image, .thumb-item, .patient-card, .archive-download-all, .archive-selection-count')).toHaveCount(0)
  expect(await page.evaluate(() => Object.keys(localStorage).filter(key => key.startsWith('MRR-ADMIN:archive-selection:')))).toEqual([])
})
