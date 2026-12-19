import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.describe('首次登录菜单', () => {
  test.use({ storageState: 'e2e/.auth/anonymous.json' })

  test('首次登录及刷新后，关闭手风琴时侧栏目录分别展开', async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      menu: { mode: 'single', subMenuUniqueOpened: false },
    })))
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto('/login')
    await page.locator('#login-account').fill('admin')
    await page.locator('#login-password').fill('demo-password')
    await page.getByRole('button', { name: '登录系统' }).click()
    const sidebar = page.locator('.sub-sidebar-container')
    const group = (name: string) => sidebar.locator(`.menu-item-container[title="${name}"]`)
    const leaf = (name: string) => sidebar.locator(`.menu-item-container[title="${name}"]`)
    await expect(group('系统')).toBeVisible({ timeout: 30_000 })
    for (const afterReload of [false, true]) {
      if (afterReload) {
        await page.reload()
        await expect(group('系统')).toBeVisible()
      }
      // 首页可能自动展开所在目录，先显式收起各组，确保测试初始状态一致。
      for (const [name, child] of [['系统', '用户管理'], ['业务', '病案扫描统计'], ['数据治理', '数据导入导出'], ['运维', '运维诊断中心']]) {
        if (await leaf(child!).isVisible()) { await group(name!).click() }
        await expect(leaf(child!)).not.toBeVisible()
      }
      await group('业务').click()
      await expect(leaf('病案扫描统计')).toBeVisible()
      await expect(leaf('病案图片访问审计')).toBeVisible({ timeout: 5_000 })
      for (const name of ['病案工作台', '数据表浏览', '历史影像识别', 'OSS 迁移管理']) {
        await expect(leaf(name)).not.toBeVisible()
      }
      await expect(leaf('数据关系工作台')).toHaveCount(0)
      await expect(leaf('数据导入导出')).not.toBeVisible()
      await expect(leaf('运维诊断中心')).not.toBeVisible()
      await group('数据治理').click()
      await expect(leaf('病案扫描统计')).toBeVisible()
      await expect(leaf('数据导入导出')).toBeVisible()
      for (const [name, path] of [['病案工作台', '/archive-workbench'], ['数据表浏览', '/database-browse'], ['历史影像识别', '/ocr-batches'], ['OSS 迁移管理', '/oss-migration']]) {
        await expect(leaf(name!)).toBeVisible()
        await expect(leaf(name!)).toHaveAttribute('href', path!)
      }
      await expect(leaf('运维诊断中心')).not.toBeVisible()
      await group('业务').click()
      await expect(leaf('病案扫描统计')).not.toBeVisible()
      await expect(leaf('数据导入导出')).toBeVisible()
    }
  })
})

test.describe('业务与治理分组的权限', () => {
  for (const [permission, groupName, item, pathname, denied] of [
    ['log:read', '业务', '病案图片访问审计', '/audit-images', '/database-browse'],
    ['system:read', '数据治理', '病案工作台', '/data-relations', '/database-browse'],
    ['system:db:browse', '数据治理', '数据表浏览', '/database-browse', '/audit-images'],
    ['record:read', '数据治理', 'OSS 迁移管理', '/oss-migration', '/audit-images'],
    ['ocr:batch-run', '数据治理', '历史影像识别', '/ocr-batches', '/database-browse'],
  ]) {
    test(`${permission} 仅按原权限看到移组后的入口`, async ({ page }) => {
      await isolateLocalVisualSettings(page)
      await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ menu: { mode: 'single' } })))
      await page.route('**/api/v1/auth/me', route => route.fulfill({
        json: { code: 200, data: { id: 28, username: 'group-review', status: 'active', permissions: [permission] } },
      }))
      await page.goto('/')
      const sidebar = page.locator('.sub-sidebar-container')
      const entry = sidebar.getByRole('link', { name: item, exact: true })
      const group = sidebar.locator(`.menu-item-container[title="${groupName}"]`)
      await expect(group).toBeVisible()
      if (!await entry.isVisible()) { await group.click() }
      await expect(entry).toHaveAttribute('href', pathname!)
      await expect(entry).toBeVisible()
      await page.goto(denied!)
      await expect(page.locator('[data-error-code="403"]')).toBeVisible()
    })
  }
})
