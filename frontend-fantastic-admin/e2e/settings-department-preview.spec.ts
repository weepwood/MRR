import { expect, test } from '@playwright/test'
import { resolveArchiveDepartmentTheme } from '../src/utils/archive-department-theme'

test('默认展示实际自动配色，主动自定义才产生草稿，不自动保存', async ({ page }) => {
  const names = ['内科', '外科', '儿科']
  await page.route('**/api/v1/statistics/departments', route => route.fulfill({ json: { code: 200, data: names } }))
  let writes = 0
  page.on('request', (request) => {
    if (request.method() !== 'GET' && /\/api\/v1\/settings/.test(request.url())) { writes++ }
  })
  await page.goto('/settings?section=department')
  const save = page.getByRole('button', { name: '保存科室配色', exact: true })
  await expect(page.locator('.department-preview-item')).toHaveCount(names.length)
  await expect(save).toBeDisabled()
  for (const name of names) {
    const card = page.locator('.department-preview-item').filter({ hasText: name })
    const theme = resolveArchiveDepartmentTheme(name, [])
    await expect(card).toContainText(theme.folderColor)
    await expect(card).toContainText(theme.stripColor)
    await expect(card).toContainText('自动配色')
    const rgb = (hex: string) => `rgb(${[1, 3, 5].map(i => Number.parseInt(hex.slice(i, i + 2), 16)).join(', ')})`
    await expect(card.locator('.archive-theme-preview > i')).toHaveCSS('background-color', rgb(theme.stripColor))
    await expect(card.locator('.folder-color-swatch')).toHaveCSS('background-color', rgb(theme.folderColor))
  }
  const first = page.locator('.department-preview-item').first()
  await first.getByRole('button', { name: '自定义 内科' }).click()
  await expect(page.locator('.theme-editor-row')).toHaveCount(1)
  await expect(page.getByText('待保存配色预览', { exact: true })).toBeVisible()
  await expect(save).toBeEnabled()
  await page.locator('.theme-editor-row').getByRole('button', { name: '删除' }).click()
  await expect(save).toBeDisabled()
  expect(writes).toBe(0)
})

test('科室接口失败明确显示参考色板，不生成虚假科室记录', async ({ page }) => {
  await page.route('**/api/v1/statistics/departments', route => route.fulfill({ status: 500, json: { code: 500, message: '合成失败' } }))
  await page.goto('/settings?section=department')
  await expect(page.getByText('科室列表读取失败，已配置的科室仍可预览。')).toBeVisible()
  await expect(page.locator('.department-preview-grid.is-example .department-preview-item')).toHaveCount(8)
  await expect(page.locator('.theme-editor-row')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '保存科室配色' })).toBeDisabled()
})

test('历史配色使用共享弹窗，关闭和恢复草稿不自动写入', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-department-theme-history', JSON.stringify([
    { savedAt: '2026-01-08T09:00:00.000Z', themes: [{ department: '内科', folderColor: '#d9e5f2', stripColor: '#577ba1' }] },
  ])))
  await page.route('**/api/v1/statistics/departments', route => route.fulfill({ json: { code: 200, data: ['内科'] } }))
  let writes = 0
  page.on('request', (request) => {
    if (request.method() !== 'GET' && /\/api\/v1\/settings/.test(request.url())) { writes++ }
  })
  await page.goto('/settings?section=department')
  const trigger = page.getByRole('button', { name: '历史配色', exact: true })
  await trigger.click()
  const dialog = page.getByRole('dialog', { name: '历史配色', exact: true })
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(dialog.getByText('1 个科室配色')).toBeVisible()
  await page.setViewportSize({ width: 375, height: 850 })
  await expect.poll(() => dialog.locator('.el-dialog').evaluate((el) => {
    const rect = el.getBoundingClientRect()
    return rect.left >= 0 && rect.right <= innerWidth + 1
  })).toBe(true)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(dialog).toBeHidden()
  await trigger.click()
  await dialog.getByRole('button', { name: '恢复', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByRole('button', { name: '保存科室配色', exact: true })).toBeEnabled()
  expect(writes).toBe(0)
})

test('科室配色冲突和重读失败保留草稿，保存回执丢失按实际服务端值核对', async ({ page }) => {
  const config = (folderColor: string) => JSON.stringify([{ department: '合成科室', folderColor, stripColor: '#112233' }])
  let stored = config('#123456')
  let readFailure = false
  const writes: { value: string, _expected: { archiveDepartmentThemes: string } }[] = []
  await page.route('**/api/v1/settings', async (route) => {
    if (route.request().method() !== 'GET') { return route.fallback() }
    if (readFailure) { return route.fulfill({ status: 503, json: { code: 503, message: '合成读取失败' } }) }
    await route.fulfill({ json: { code: 200, data: { archiveDepartmentThemes: stored } } })
  })
  await page.route('**/api/v1/settings/archiveDepartmentThemes', async (route) => {
    if (route.request().method() !== 'PUT') { return route.fallback() }
    const body = route.request().postDataJSON()
    writes.push(body)
    if (body._expected.archiveDepartmentThemes !== stored) {
      return route.fulfill({ status: 409, json: { code: 409, message: '合成原值冲突' } })
    }
    stored = body.value
    await route.fulfill({ status: 503, json: { code: 503, message: '合成回执中断' } })
  })
  await page.goto('/settings?section=department')
  const input = page.getByRole('textbox', { name: '档案袋主色值' }).first()
  const save = page.getByRole('button', { name: '保存科室配色' })
  const active = () => page.evaluate(() => localStorage.getItem('MRR-ADMIN:archive-department-themes'))
  await expect(input).toHaveValue('#123456')
  stored = config('#654321')
  await input.fill('#332211')
  await save.click()
  await expect(page.locator('.settings-actions')).toContainText('科室配色待重新核对')
  await expect(save).toBeDisabled()
  expect(await active()).toBe(config('#123456'))
  expect(writes).toHaveLength(1)
  expect(writes[0]._expected.archiveDepartmentThemes).toBe(config('#123456'))
  const reload = page.getByRole('button', { name: '重新读取配色' })
  const dialog = page.getByRole('dialog', { name: '重新读取配色' })
  await reload.click()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(input).toHaveValue('#332211')
  readFailure = true
  await reload.click()
  await dialog.getByRole('button', { name: '重新读取', exact: true }).click()
  await expect(page.getByText(/服务端配色读取失败/)).toBeVisible()
  await expect(input).toHaveValue('#332211')
  expect(await active()).toBe(config('#123456'))
  readFailure = false
  await reload.click()
  await dialog.getByRole('button', { name: '重新读取', exact: true }).click()
  await expect(input).toHaveValue('#654321')
  await input.fill('#332211')
  await save.click()
  await expect(page.locator('.settings-actions')).toContainText('科室配色已与服务器同步')
  expect(writes).toHaveLength(2)
  expect(writes[1]._expected.archiveDepartmentThemes).toBe(config('#654321'))
  expect(stored).toBe(config('#332211'))
  expect(await active()).toBe(stored)
})
