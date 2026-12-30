import type { Page } from '@playwright/test'
import { readFile } from 'node:fs/promises'
import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, nextBah, prepareReader } from './helpers/reader-sample'

const jobs = '**/api/v1/archive-exports/jobs'
const reply = (data: unknown) => ({ json: { code: 200, data } })
const exportsToStart = [
  { label: '整档 ZIP', name: /下载病案/, id: 'whole', format: 'ZIP', whole: true },
  { label: '选页 ZIP', name: /导出选中 ZIP/, id: 'zip', format: 'ZIP', whole: false },
  { label: '选页 PDF', name: /导出选中 PDF/, id: 'pdf', format: 'PDF', whole: false },
]

async function interceptJobs(page: Page, offline = false) {
  const creations: string[] = []
  const cancellations: string[] = []
  const polls: string[] = []
  await prepareReader(page)
  await page.route('**/api/v1/archive-exports/plan/pdf/selection', route => route.fulfill(reply({
    format: 'PDF',
    wholeArchive: false,
    selectedCount: 1,
    executionMode: 'BACKEND_JOB',
  })))
  await page.route(jobs, (route) => {
    const { format, ids, bah } = route.request().postDataJSON()
    expect(bah).toBe(firstBah)
    if (ids) { expect(ids).toEqual(['9100']) }
    const id = ids ? format.toLowerCase() : 'whole'
    creations.push(id)
    return route.fulfill(reply({
      id,
      format,
      scope: ids ? 'SELECTED_IMAGES' : 'WHOLE_ARCHIVE',
      status: 'PENDING',
      plannedCount: ids ? 1 : 6,
      processedCount: 0,
      failedCount: 0,
      cancelRequested: false,
    }))
  })
  for (const item of exportsToStart) {
    const { id, whole, format } = item
    const info = {
      id,
      format,
      scope: whole ? 'WHOLE_ARCHIVE' : 'SELECTED_IMAGES',
      plannedCount: whole ? 6 : 1,
      processedCount: whole ? 3 : 0,
      failedCount: 0,
    }
    await page.route(`${jobs}/${id}`, (route) => {
      expect(route.request().method()).toBe('GET')
      polls.push(id)
      if (polls.filter(job => job === id).length <= 3) {
        return offline ? route.abort('internetdisconnected') : route.fulfill({ status: 503, json: { code: 503 } })
      }
      return route.fulfill(reply({ ...info, status: 'PROCESSING', cancelRequested: false }))
    })
    await page.route(`${jobs}/${id}/cancel`, (route) => {
      cancellations.push(id)
      return route.fulfill(reply({ ...info, status: 'CANCELLED', cancelRequested: true }))
    })
  }
  return { creations, polls, cancellations }
}

test('三类导出创建已受理但响应丢失，再次点击分别复用原键', async ({ page }) => {
  const { creations } = await interceptJobs(page)
  const accepted = new Map<string, string>()
  await page.route(jobs, (route) => {
    const { format, ids, idempotencyKey } = route.request().postDataJSON()
    const id = ids ? format.toLowerCase() : 'whole'
    expect(idempotencyKey).toMatch(/^(pdf|zip):.+/)
    if (!accepted.has(id)) {
      accepted.set(id, idempotencyKey)
      return route.abort('connectionreset')
    }
    expect(idempotencyKey).toBe(accepted.get(id))
    return route.fallback()
  })
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.thumb-check').first().click()
  const actions = page.locator('.archive-bottom-actions')
  for (const { name, id } of exportsToStart) {
    const start = actions.getByRole('button', { name })
    const lost = page.waitForEvent('requestfailed', request => request.url().endsWith('/archive-exports/jobs'))
    await start.click()
    await lost
    await start.click()
    await expect.poll(() => creations.includes(id)).toBe(true)
  }
  expect(new Set(accepted.values()).size).toBe(3)
  expect(creations).toEqual(['whole', 'zip', 'pdf'])
})

for (const wall of [false, true]) {
  test(`${wall ? '全景断网' : '侧栏 503'}，三类任务分别恢复且不重复创建，取消另需确认`, async ({ page }) => {
    const { creations, polls, cancellations } = await interceptJobs(page, wall)
    await page.addInitScript(isWall => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify(
      isWall ? { archiveLayoutMode: 'wall' } : { archiveCompactExport: true },
    )), wall)
    await page.goto(`/archive?bah=${firstBah}`)
    const actions = page.locator(wall ? '.archive-wall-toolbar' : '.archive-bottom-actions')
    await expect(actions.getByRole('button', { name: /下载病案/ })).toBeEnabled()
    if (wall) { await page.locator('.archive-wall-image-stage').first().click({ modifiers: ['Control'] }) }
    else { await page.locator('.thumb-check').first().click() }
    for (const item of exportsToStart) {
      await actions.getByRole('button', { name: item.name }).click()
      await expect.poll(() => creations.includes(item.id)).toBe(true)
    }
    await expect(actions).toContainText('修改选页将停止本次导出')
    const recover = actions.getByRole('button', { name: /^重新查询.*进度$/ })
    await expect(recover).toHaveCount(3)
    await expect(actions.locator('.output-notices.is-compact')).toHaveCount(wall ? 0 : 1)
    // 同时出现三项进度时，容器本身可以完全放得下，但动作文字仍可能被图标挤掉。
    for (const width of [1366, 320]) {
      await page.setViewportSize({ width, height: wall && width === 320 ? 568 : 768 })
      await expect.poll(() => actions.evaluate((el) => {
        const labels = [...el.querySelectorAll('.archive-selection-actions .el-button > span')]
        return {
          fits: [el, ...el.querySelectorAll('.output-notices, .notice-row, .notice-row > span, .notice-row button')]
            .every(node => node.scrollWidth <= node.clientWidth + 1),
          readable: labels.filter(node => node.clientWidth && node.scrollWidth <= node.clientWidth + 1).length,
        }
      })).toEqual({ fits: true, readable: 3 })
      if (wall) {
        // 浮层下方也有影像，实际可读高度只算到浮层上沿。
        const top = await actions.evaluate(el => el.getBoundingClientRect().top)
        const grid = page.locator('.archive-wall')
        if (width === 1366) {
          expect(await grid.evaluate((el, y) => (y - el.getBoundingClientRect().top) / window.innerHeight, top)).toBeGreaterThanOrEqual(0.8)
          await grid.evaluate((el) => { el.scrollTop = el.scrollHeight })
        }
        else {
          await grid.locator('.archive-wall-card').first().press('End')
        }
        await expect.poll(() => grid.locator('.archive-wall-card').last().evaluate(el => el.getBoundingClientRect().bottom)).toBeLessThanOrEqual(top)
      }
    }
    await page.setViewportSize({ width: 1366, height: 768 })
    // 前两项恢复后，最后一项的重查按钮仍应在原位。
    const initialPosition = wall ? await recover.last().boundingBox() : null
    for (const { id, label } of exportsToStart) {
      expect(polls.filter(value => value === id)).toHaveLength(3)
      const retry = actions.getByRole('button', { name: `重新查询${label}进度`, exact: true })
      if (wall && id === 'pdf') { expect(await retry.boundingBox()).toEqual(initialPosition) }
      if (wall) { await retry.click() }
      else { await retry.press('Enter') }
      await expect.poll(() => polls.filter(value => value === id).length).toBe(4)
      if (id === 'whole') {
        await expect(actions.getByRole('status').filter({ hasText: label })).toBeFocused()
        await page.keyboard.press('Shift+Enter')
        await expect(actions.getByRole('button', { name: '查看已选 1 张影像' })).toBeVisible()
      }
    }
    await expect(recover).toHaveCount(0)
    await expect(actions).toContainText('3/6')
    expect(creations).toEqual(['whole', 'zip', 'pdf'])
    expect(cancellations).toEqual([])
    await actions.getByRole('button', { name: /取消整档 ZIP/ }).click()
    await page.getByRole('button', { name: '取消任务', exact: true }).click()
    await expect.poll(() => cancellations).toEqual(['whole'])
    await expect(actions.getByRole('button', { name: /下载病案/ })).toBeEnabled()
    if (!wall) {
      await actions.getByRole('button', { name: '查看已选 1 张影像' }).click()
      const dialog = page.getByRole('dialog', { name: '已选影像' })
      await expect(dialog).toContainText('修改选页将停止本次导出')
      await dialog.getByRole('button', { name: '取消勾选原档第 1 张' }).click()
      await expect(page.getByText('选页已更改，已停止接收原选页导出结果', { exact: true })).toBeVisible()
      await expect.poll(() => cancellations.toSorted()).toEqual(['pdf', 'whole', 'zip'])
      await expect(actions).not.toContainText('修改选页将停止本次导出')
    }
  })
}

test('整档恢复过程中切换病案，不自动交付迟到的旧文件', async ({ page }) => {
  const { creations, polls } = await interceptJobs(page)
  const gate = holdRequest()
  const downloads: string[] = []
  await page.route(`${jobs}/whole`, async (route) => {
    if (polls.length < 3) { return route.fallback() }
    polls.push('recovery')
    await gate.ready
    await route.fulfill(reply({
      id: 'whole',
      format: 'ZIP',
      scope: 'WHOLE_ARCHIVE',
      status: 'SUCCESS',
      plannedCount: 6,
      processedCount: 6,
      outputBytes: 3,
    }))
  })
  await page.route(`${jobs}/whole/download`, (route) => {
    downloads.push('whole')
    return route.fulfill({ contentType: 'application/zip', body: 'old' })
  })
  try {
    await page.goto(`/archive?bah=${firstBah}`)
    await page.locator('.archive-download-all').click()
    await page.getByRole('button', { name: '重新查询整档 ZIP进度' }).click()
    await expect.poll(() => polls.at(-1)).toBe('recovery')
    const input = page.locator('[name=archive-bah]')
    await input.fill(nextBah)
    await input.press('Enter')
    await expect(page.locator('.patient-field--record-number .field-value')).toHaveText(nextBah)
    const response = page.waitForResponse(res => res.url().endsWith('/jobs/whole'))
    gate.release()
    await (await response).finished()
    await expect(page.locator('.archive-download-all')).toContainText('下载病案（整份）')
    expect(creations).toEqual(['whole'])
    expect(downloads).toEqual([])
  }
  finally { gate.release() }
})

test('输入校验失败后返回同一病案，也不能复活已失效的整档任务', async ({ page }) => {
  const { creations } = await interceptJobs(page)
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.archive-download-all').click()
  const retry = page.getByRole('button', { name: '重新查询整档 ZIP进度' })
  await expect(retry).toBeVisible()
  const refresh = page.waitForResponse(res => res.url().includes('/img/search?'))
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await refresh
  await expect(retry).toBeEnabled()
  const input = page.locator('[name=archive-bah]')
  await input.fill('10000000')
  await input.press('Enter')
  await expect(page.locator('.thumb-item')).toHaveCount(0)
  await input.fill(firstBah)
  await input.press('Enter')
  await expect(page.locator('.patient-field--record-number .field-value')).toHaveText(firstBah)
  await expect(page.locator('.archive-download-all')).toContainText('下载病案（整份）')
  await expect(retry).toHaveCount(0)
  expect(creations).toEqual(['whole'])
})

test('取消请求返回 500 后原任务生成成功，只有主动下载才交付一次', async ({ page }) => {
  const { creations } = await interceptJobs(page)
  await page.addInitScript(() => Object.defineProperty(window, 'showSaveFilePicker', { configurable: true, value: undefined }))
  let cancels = 0
  let transfers = 0
  const payload = 'synthetic-manual-only'
  await page.route(`${jobs}/whole/cancel`, (route) => {
    cancels++
    return route.fulfill({ status: 500, json: { code: 500, message: '未获得取消确认' } })
  })
  await page.route(`${jobs}/whole`, route => route.fulfill(reply({
    id: 'whole',
    format: 'ZIP',
    scope: 'WHOLE_ARCHIVE',
    plannedCount: 6,
    processedCount: cancels ? 6 : 1,
    failedCount: 0,
    status: cancels ? 'SUCCESS' : 'PROCESSING',
    outputBytes: cancels ? payload.length : 0,
    cancelRequested: false,
    fileName: 'synthetic.zip',
  })))
  await page.route(`${jobs}/whole/download`, (route) => {
    transfers++
    return route.fulfill({ contentType: 'application/zip', body: payload })
  })
  await page.goto(`/archive?bah=${firstBah}`)
  const button = page.locator('.archive-download-all')
  await button.click()
  await expect(button).toHaveAccessibleName('取消整档 ZIP')
  await button.click()
  await page.getByRole('button', { name: '取消任务', exact: true }).click()
  await expect(button).toHaveAccessibleName(/下载病案（6 张/)
  await expect(button).toBeEnabled()
  expect(cancels).toBe(1)
  expect(transfers).toBe(0)
  await expect(page.getByText('导出文件已生成，未自动下载，可按需手动下载', { exact: true })).toBeVisible()
  const [file] = await Promise.all([page.waitForEvent('download'), button.click()])
  expect(await readFile(await file.path(), 'utf8')).toBe(payload)
  expect(transfers).toBe(1)
  expect(creations).toEqual(['whole'])
})

test('紧凑提示同时保留失败、过期和可下载文件有效期，不增加任务', async ({ page }) => {
  const { creations } = await interceptJobs(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveCompactExport: true })))
  for (const { id, format, whole } of exportsToStart) {
    await page.route(`${jobs}/${id}`, route => route.fulfill(reply({
      id,
      format,
      scope: whole ? 'WHOLE_ARCHIVE' : 'SELECTED_IMAGES',
      plannedCount: whole ? 6 : 1,
      processedCount: 1,
      failedCount: 0,
      status: whole ? 'FAILED' : id === 'zip' ? 'EXPIRED' : 'SUCCESS',
      expiresAt: '2030-03-22T11:30:00',
      outputBytes: 32,
    })))
  }
  await page.route(`${jobs}/pdf/download**`, route => route.fulfill({ status: 500 }))
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.thumb-check').first().click()
  const actions = page.locator('.archive-bottom-actions')
  for (const { name } of exportsToStart) {
    await actions.getByRole('button', { name }).click()
  }
  const notices = actions.locator('.output-notices.is-compact')
  await expect(notices).toContainText('整档 ZIP · 生成失败')
  await expect(notices).toContainText('选页 ZIP · 任务已过期')
  await expect(notices).toContainText('选页 PDF · 有效至 03-22 11:30')
  await expect(actions.getByRole('button', { name: '下载已生成的 PDF' })).toBeEnabled()
  expect(creations).toEqual(['whole', 'zip', 'pdf'])
})
