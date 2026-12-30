import { expect, test } from '@playwright/test'

test('管理员提交 OSS 凭据后清空输入并提示重启', async ({ page }) => {
  const profile = { id: 1, username: 'admin', displayName: '管理员', roleCode: 'ADMIN', status: 'active', permissions: ['record:manage', 'system:manage'] }
  await page.addInitScript((user) => {
    localStorage.setItem('token', 'synthetic-token')
    localStorage.setItem('profile', JSON.stringify(user))
    localStorage.setItem('permissions', JSON.stringify(user.permissions))
  }, profile)
  await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: profile } }))
  let body: unknown
  await page.route('**/api/v1/system/oss-credentials', async (route) => {
    if (route.request().method() === 'POST') {
      body = route.request().postDataJSON()
      await route.fulfill({ json: { code: 200, message: '已保存' } })
    }
    else {
      await route.fulfill({ json: { code: 200, data: { enabled: true, saved: false, pendingRestart: false, target: { endpoint: 'https://oss.example.test', bucket: 'mrr-demo', region: 'cn-hangzhou' }, targetLocked: false } } })
    }
  })
  await page.goto('/oss-browser')
  await page.getByRole('button', { name: '配置 OSS 存储' }).click()
  const dialog = page.getByRole('dialog', { name: '配置 OSS 存储' })
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await dialog.getByLabel('AccessKey ID').fill('synthetic-id')
  await dialog.getByLabel('AccessKey Secret').fill('synthetic-secret')
  await dialog.getByLabel('当前管理员密码').fill('synthetic-password')
  await dialog.getByRole('button', { name: '保存配置' }).click()
  await expect(dialog.getByText('凭据已保存，重启服务后生效。')).toBeVisible()
  await expect(dialog.getByLabel('AccessKey Secret')).toHaveValue('')
  expect(body).toEqual({ endpoint: 'https://oss.example.test', bucket: 'mrr-demo', region: 'cn-hangzhou', pathStyleAccess: true, accessKeyId: 'synthetic-id', accessKeySecret: 'synthetic-secret', currentPassword: 'synthetic-password' })
})

for (const viewport of [{ width: 1280, height: 720 }, { width: 1280, height: 500 }, { width: 390, height: 844 }]) {
  test(`OSS 长表单仅正文滚动 ${viewport.width}×${viewport.height}`, async ({ page }) => {
    await page.setViewportSize(viewport)
    await page.route('**/api/v1/system/oss-credentials', route => route.fulfill({ json: {
      code: 200,
      data: { enabled: true, saved: true, pendingRestart: true, targetLocked: true, target: { endpoint: 'https://oss.example.test', bucket: 'mrr-demo', region: 'cn-hangzhou' } },
    } }))
    await page.goto('/oss-browser')
    await page.getByRole('button', { name: '配置 OSS 存储' }).click()
    const overlay = page.getByRole('dialog', { name: '配置 OSS 存储' })
    const dialog = overlay.locator('.el-dialog')
    const body = dialog.locator('.el-dialog__body')
    const footer = dialog.locator('.el-dialog__footer')
    await expect(dialog.getByRole('heading', { name: '存储目标' })).toBeVisible()
    await expect.poll(() => footer.evaluate(el => el.getBoundingClientRect().bottom <= innerHeight)).toBe(true)
    await expect.poll(() => overlay.evaluate(el => el.scrollHeight <= el.clientHeight + 1)).toBe(true)
    await expect.poll(() => body.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
    // The enter transition translates the overlay; measure after the animation
    // completes so the assertion isolates wheel-induced movement.
    await expect.poll(() => overlay.evaluate(el => !el.closest('.dialog-fade-enter-active'))).toBe(true)
    const headerBefore = await dialog.locator('.el-dialog__header').boundingBox()
    const footerBefore = await footer.boundingBox()
    const pageScroll = await page.evaluate(() => window.scrollY)
    await body.hover()
    await page.mouse.wheel(0, 2000)
    await expect.poll(() => body.evaluate(el => el.scrollTop > 0)).toBe(true)
    expect(await overlay.evaluate(el => el.scrollTop)).toBe(0)
    expect(await page.evaluate(() => window.scrollY)).toBe(pageScroll)
    expect(await dialog.locator('.el-dialog__header').boundingBox()).toEqual(headerBefore)
    expect(await footer.boundingBox()).toEqual(footerBefore)
    await body.hover()
    await page.mouse.wheel(0, 2000)
    await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(pageScroll)
    await footer.getByRole('button', { name: '取消' }).click()
    await expect(overlay).toBeHidden()
  })
}

test('重启申请仅提交一次，并等待新 bootId 和配置生效', async ({ page }) => {
  let dispatched = false
  let requests = 0
  let probes = 0
  await page.route('**/api/v1/system/oss-credentials', route => route.fulfill({ json: {
    code: 200,
    data: { enabled: true, saved: true, pendingRestart: !(dispatched && probes >= 2), targetLocked: true, target: { endpoint: 'https://oss.example.test', bucket: 'mrr-demo', region: 'cn-hangzhou' } },
  } }))
  await page.route('**/api/v1/system/backend-restart', async (route) => {
    if (route.request().method() === 'POST') {
      requests++
      expect(route.request().postDataJSON()).toEqual({ currentPassword: 'synthetic-password', confirmed: true })
      dispatched = true
      await route.fulfill({ json: { code: 200, data: { bootId: 'old-boot', accepted: true, uncertain: false } } })
      return
    }
    if (dispatched) { probes++ }
    const changed = dispatched && probes >= 2
    await route.fulfill({ json: { code: 200, data: { available: true, databaseCheck: 'IDLE', bootId: changed ? 'new-boot' : 'old-boot', restarting: dispatched && !changed } } })
  })
  await page.goto('/oss-browser')
  await page.getByRole('button', { name: '配置 OSS 存储' }).click()
  const dialog = page.getByRole('dialog', { name: '配置 OSS 存储' })
  await dialog.getByRole('button', { name: '重启后端' }).click()
  await dialog.getByLabel('重启确认密码').fill('synthetic-password')
  await dialog.getByRole('button', { name: '确认重启' }).click()
  await expect(dialog.getByRole('heading', { name: '服务重启状态' })).toBeVisible()
  await expect(page.getByText('后端已恢复，新配置已加载。', { exact: true })).toBeVisible()
  expect(requests).toBe(1)
  expect(probes).toBeGreaterThanOrEqual(2)
  await expect(dialog.getByRole('button', { name: '重启后端' })).toHaveCount(0)
})
