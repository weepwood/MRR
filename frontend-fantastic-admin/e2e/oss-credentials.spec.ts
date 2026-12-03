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
      await route.fulfill({ json: { code: 200, data: { enabled: true, saved: false, pendingRestart: false } } })
    }
  })
  await page.goto('/oss-browser')
  await page.getByRole('button', { name: '配置 OSS 凭据' }).click()
  const dialog = page.getByRole('dialog', { name: '配置 OSS 凭据' })
  await dialog.getByLabel('AccessKey ID').fill('synthetic-id')
  await dialog.getByLabel('AccessKey Secret').fill('synthetic-secret')
  await dialog.getByLabel('当前管理员密码').fill('synthetic-password')
  await dialog.getByRole('button', { name: '保存凭据' }).click()
  await expect(dialog.getByText('凭据已保存，重启服务后生效。')).toBeVisible()
  await expect(dialog.getByLabel('AccessKey Secret')).toHaveValue('')
  expect(body).toEqual({ accessKeyId: 'synthetic-id', accessKeySecret: 'synthetic-secret', currentPassword: 'synthetic-password' })
})
