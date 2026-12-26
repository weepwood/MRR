import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'

async function assertSharedDialog(dialog: Locator) {
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(dialog.locator('.el-dialog__footer')).toHaveCount(0)
}

test.beforeEach(async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.route(/\/api\/v1\/oss\/migration\/readiness(?:\?|$)/, route => route.fulfill({ json: { code: 200, data: { ready: true, noActiveJob: true, ossConfigured: true, sourcePathReadable: true, warnings: [] } } }))
  await page.route(/\/api\/v1\/oss\/migration\/jobs(?:\?|$)/, route => route.fulfill({ json: { code: 200, data: { list: [], total: 0 } } }))
})

test('迁移影像预览共用弹窗，关闭释放影像，重开不复用旧 URL', async ({ page }) => {
  await page.route(/\/api\/v1\/oss\/migration\/management\/logs(?:\?|$)/, route => route.fulfill({ json: { code: 200, data: { list: [{ id: 101, scanId: 101, migrationStatus: 'success', localPath: 'SYNTHETIC' }], total: 1 } } }))
  await page.route('**/api/v1/img/content/101', route => route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" fill="blue"/></svg>' }))
  await page.goto('/oss-migration')
  const trigger = page.getByRole('button', { name: '查看当前影像', exact: true })
  await trigger.click()
  const dialog = page.getByRole('dialog', { name: '当前影像预览', exact: true })
  await assertSharedDialog(dialog)
  const img = dialog.getByRole('img', { name: '当前影像', exact: true })
  await expect.poll(() => img.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(40)
  const oldUrl = await img.getAttribute('src')
  expect(oldUrl).toMatch(/^blob:/)
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(img).toHaveCount(0)
  expect(await page.evaluate(async (url) => {
    try { await fetch(url!); return false }
    catch { return true }
  }, oldUrl)).toBe(true)
  await trigger.click()
  await expect(img).toBeVisible()
  expect(await img.getAttribute('src')).not.toBe(oldUrl)
  await dialog.locator('.el-dialog__headerbtn').click()
  await expect(dialog).toBeHidden()
})

test('手工上传结果共用弹窗，不新增提交按钮或重复上传', async ({ page }) => {
  let requests = 0
  await page.route('**/api/v1/oss/upload/archive/v2/bah/123456', (route) => {
    requests++
    return route.fulfill({ json: { code: 200, data: { total: 1, success: 1, failed: 0, waitingSjh: 0, results: [{ scanId: 101, status: 'success', fileSize: 1024 }] } } })
  })
  await page.goto('/oss-migration')
  await page.getByPlaceholder('输入病案号', { exact: true }).fill('123456')
  await page.getByRole('button', { name: '上传整份病案', exact: true }).click()
  await page.getByRole('button', { name: '开始上传', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '手工上传结果', exact: true })
  await assertSharedDialog(dialog)
  await expect(dialog.getByRole('group', { name: '上传结果汇总' }).locator('.mrr-status-tag')).toHaveCount(4)
  await expect(dialog.getByText('成功或跳过 1', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('cell', { name: '101', exact: true })).toBeVisible()
  await page.setViewportSize({ width: 375, height: 850 })
  await expect.poll(() => dialog.locator('.el-dialog').evaluate((el) => {
    const rect = el.getBoundingClientRect()
    return rect.left >= 0 && rect.right <= innerWidth + 1
  })).toBe(true)
  await dialog.locator('.el-dialog__headerbtn').click()
  await expect(dialog).toBeHidden()
  expect(requests).toBe(1)
})

test('高位整份上传须指定上架号，并且仅在确认后提交一次', async ({ page }) => {
  const requests: unknown[] = []
  await page.route('**/api/v1/oss/upload/archive/v2/bah/0010000000', (route) => {
    requests.push(route.request().postDataJSON())
    return route.fulfill({ json: { code: 200, data: {
      total: 3,
      success: 2,
      written: 1,
      reused: 1,
      registered: 0,
      confirmed: 0,
      failed: 0,
      deferred: 1,
      waitingSjh: 0,
      results: [
        { scanId: 102, status: 'success', outcome: 'WRITTEN' },
        { scanId: 103, status: 'success', outcome: 'REUSED' },
        { scanId: 104, status: 'skipped', outcome: 'DEFERRED' },
      ],
    } } })
  })
  await page.goto('/oss-migration')
  await page.getByPlaceholder('输入病案号', { exact: true }).fill('0010000000')
  const submit = page.getByRole('button', { name: '上传整份病案', exact: true })
  await submit.click()
  await expect(page.getByText('此病案号可能对应多次住院，请输入对应上架号')).toBeVisible()
  await page.getByPlaceholder('输入本次住院上架号', { exact: true }).fill('077001234')
  await submit.click()
  const confirm = page.getByRole('button', { name: '开始上传', exact: true })
  await expect(confirm).toBeVisible()
  expect(requests).toEqual([])
  await confirm.click()
  const summary = page.getByRole('group', { name: '上传结果汇总' })
  await expect(summary.getByText('本次新写入 1', { exact: true })).toBeVisible()
  await expect(summary.getByText('校验复用 1', { exact: true })).toBeVisible()
  await expect(summary.getByText('暂缓 1', { exact: true })).toBeVisible()
  await expect(summary.getByText(/成功或跳过/)).toHaveCount(0)
  expect(requests).toEqual([{ sjh: '077001234' }])
})

test('整份上传接口不兼容时停止，不回退旧路径或重传', async ({ page }) => {
  const paths: string[] = []
  await page.route('**/api/v1/oss/upload/**', (route) => {
    paths.push(`${route.request().method()} ${new URL(route.request().url()).pathname}`)
    return route.fulfill({ status: 404, json: { code: 404 } })
  })
  await page.goto('/oss-migration')
  await page.getByPlaceholder('输入病案号', { exact: true }).fill('0010000000')
  await page.getByPlaceholder('输入本次住院上架号', { exact: true }).fill('077001234')
  await page.getByRole('button', { name: '上传整份病案', exact: true }).click()
  await page.getByRole('button', { name: '开始上传', exact: true }).click()
  await expect(page.getByText(/请核对后端版本/)).toBeVisible()
  await expect(page.getByRole('button', { name: '上传整份病案', exact: true })).toBeEnabled()
  expect(paths).toEqual(['POST /proxy/api/v1/oss/upload/archive/v2/bah/0010000000'])
})

test('整案上传新旧 Mock 路由都在缺少上架号时拒绝请求', async ({ request }) => {
  for (const prefix of ['archive/v2/bah', 'bah']) {
    const response = await request.post(`/proxy/api/v1/oss/upload/${prefix}/0010000000`, { data: {} })
    expect(response.ok()).toBe(true)
    expect(await response.json()).toMatchObject({ code: 400, message: '请提供对应上架号' })
  }
})
