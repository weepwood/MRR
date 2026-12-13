import { expect, test } from '@playwright/test'

test('能力检测默认只读，写入必须确认，报告区分未确认结果', async ({ page }) => {
  const calls: unknown[] = []
  await page.route('**/api/v1/system/oss-capabilities', async (route) => {
    if (route.request().method() === 'GET') {
      await route.fulfill({ json: { code: 200, data: { configured: true, writeEnabled: true, loadedGeneration: 0, conditionalCreate: false, pathStyleAccess: true } } })
      return
    }
    const body = route.request().postDataJSON()
    calls.push(body)
    await route.fulfill({ json: { code: 200, data: { mode: body.mode, checkedAt: '2026-12-04T01:00:00Z', loadedGeneration: 0, checks: body.mode === 'read' ? [{ id: 'list', status: 'passed', message: '列表成功', elapsedMs: 12 }] : [{ id: 'conditional', status: 'unknown', message: '未确认真实防覆盖能力', elapsedMs: 18 }, { id: 'cleanup', status: 'unknown', message: '清理未确认', elapsedMs: 20 }], cleanup: body.mode === 'read' ? 'not_applicable' : 'unconfirmed', probePrefix: body.mode === 'write' ? 'mrr-capability-probe/test/' : null, payloadBytes: body.mode === 'write' ? 65536 : 0 } } })
  })
  await page.goto('/oss-browser')
  await page.getByRole('button', { name: '存储能力检测', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'OSS 存储能力检测' })
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(dialog.getByRole('button', { name: '开始只读检测' })).toBeEnabled()
  await expect(dialog.getByRole('button', { name: '开始隔离写入检测' })).toBeDisabled()
  await dialog.getByRole('button', { name: '开始只读检测' }).click()
  await expect(dialog.getByText('列表成功')).toBeVisible()
  await expect(dialog.locator('.mrr-status-tag--success')).toHaveText('通过')
  await dialog.getByText('确认测试 Bucket 专用且允许创建、删除合成对象', { exact: true }).click()
  await expect(dialog.getByRole('checkbox', { name: '确认测试 Bucket 专用且允许创建、删除合成对象' })).toBeChecked()
  await dialog.getByRole('button', { name: '开始隔离写入检测' }).click()
  await expect(dialog.getByText('未确认真实防覆盖能力')).toBeVisible()
  await expect(dialog.locator('.mrr-status-tag--warning')).toHaveCount(2)
  await expect(dialog.getByText('测试对象清理未确认，请运维检查专用测试 Bucket。')).toBeVisible()
  expect(calls).toEqual([{ mode: 'read', confirmed: false }, { mode: 'write', confirmed: true }])
  await expect(dialog.getByRole('button', { name: '开始隔离写入检测' })).toBeDisabled()
})

test('未配置测试 Bucket 时不允许写入', async ({ page }) => {
  await page.route('**/api/v1/system/oss-capabilities', route => route.fulfill({ json: { code: 200, data: { configured: true, writeEnabled: false, loadedGeneration: 0, conditionalCreate: false, pathStyleAccess: true } } }))
  await page.goto('/oss-migration')
  await page.getByRole('button', { name: '存储能力检测', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'OSS 存储能力检测' })
  await expect(dialog.getByText('尚未启用独立测试 Bucket', { exact: false })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '开始隔离写入检测' })).toBeDisabled()
})
