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

test('配置读取失败可重开，关闭清空写入确认，检测失败不自动重发', async ({ page }) => {
  let settingsReads = 0
  const commands: unknown[] = []
  await page.route('**/api/v1/system/oss-capabilities', async (route) => {
    if (route.request().method() === 'GET') {
      settingsReads++
      if (settingsReads === 1) {
        await route.fulfill({ status: 503, json: { code: 503, message: '合成配置故障' } })
        return
      }
      await route.fulfill({ json: { code: 200, data: { configured: true, writeEnabled: true, loadedGeneration: settingsReads, conditionalCreate: false, pathStyleAccess: true } } })
      return
    }
    commands.push(route.request().postDataJSON())
    await route.fulfill({ status: 503, json: { code: 503, message: '合成探测故障' } })
  })
  await page.goto('/oss-migration')
  const open = page.getByRole('button', { name: '存储能力检测', exact: true })
  const dialog = page.getByRole('dialog', { name: 'OSS 存储能力检测' })
  const write = dialog.getByRole('button', { name: '开始隔离写入检测' })
  const label = '确认测试 Bucket 专用且允许创建、删除合成对象'
  const confirmation = dialog.getByRole('checkbox', { name: label })
  const confirmLabel = dialog.getByText(label, { exact: true })
  await open.click()
  await expect(dialog.getByText('无法读取检测配置，请关闭后重试。')).toBeVisible()
  await expect(write).toBeDisabled()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await open.click()
  await confirmLabel.click()
  await expect(write).toBeEnabled()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await open.click()
  await expect(confirmLabel).toBeVisible()
  await expect(confirmation).not.toBeChecked()
  await expect(write).toBeDisabled()
  expect(commands).toEqual([])
  await confirmLabel.click()
  await write.click()
  await expect(dialog.getByText('检测结果未确认。若为写入检测，请检查测试 Bucket 和服务日志；不要立即重复执行。')).toBeVisible()
  await expect(confirmation).not.toBeChecked()
  await expect(write).toBeDisabled()
  expect(settingsReads).toBe(3)
  expect(commands).toEqual([{ mode: 'write', confirmed: true }])
})
