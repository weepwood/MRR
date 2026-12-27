import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('外观设置与展厅开关使用唯一实现，键盘及禁用状态保持正常', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/settings?section=appearance')
  const motion = page.getByRole('switch', { name: '动态效果', exact: true })
  await expect(motion).toHaveCount(1)
  await expect(page.locator('.app-config-panel .el-switch').first()).toBeVisible()
  await expect(page.locator('.app-config-panel .fa-switch')).toHaveCount(0)
  await expect(page.locator('.app-config-panel .el-switch')).not.toHaveCount(0)
  const initial = await motion.getAttribute('aria-checked')
  await motion.focus()
  await motion.press('Space')
  await expect(motion).toHaveAttribute('aria-checked', initial === 'true' ? 'false' : 'true')
  await expect(motion).toBeChecked({ checked: initial !== 'true' })
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('MRR-ADMIN:app-settings') || '{}').app?.enableMotion ?? true)).toBe(initial !== 'true')
  await page.reload()
  await expect(motion).toHaveAttribute('aria-checked', initial === 'true' ? 'false' : 'true')
  await motion.focus()
  await motion.press('Space')
  await expect(motion).toHaveAttribute('aria-checked', initial!)
  await expect(motion).toBeChecked({ checked: initial === 'true' })
  await page.goto('/ui-components')
  const input = page.getByLabel('查找组件', { exact: true })
  await input.fill('ElSwitch')
  await expect(page.getByRole('heading', { name: '选择与开关', exact: true })).toBeVisible()
  const demo = page.getByRole('switch', { name: '启用示例', exact: true })
  const before = await demo.getAttribute('aria-checked')
  await page.locator('.example-row').filter({ has: demo }).locator('.el-switch__core').first().click()
  await expect(demo).toHaveAttribute('aria-checked', before === 'true' ? 'false' : 'true')
  await expect(page.getByRole('switch', { name: '禁用开关', exact: true })).toBeDisabled()
  await expect(page.locator('.fa-switch')).toHaveCount(0)
})

test('切换迁移刷新方式后，文字、滑块、原生复选状态与辅助技术读数一致', async ({ page, browserName }) => {
  const name = '自动刷新迁移状态'
  const refresh = page.getByRole('switch', { name })
  const root = page.locator('.el-switch').filter({ has: refresh })
  const client = browserName === 'chromium' ? await page.context().newCDPSession(page) : undefined
  const check = async (enabled: boolean) => {
    await expect(refresh).toHaveAttribute('aria-checked', String(enabled))
    await expect(root.locator('.el-switch__inner-wrapper')).toHaveText(enabled ? '自动' : '手动')
    await expect.poll(() => root.evaluate(el => el.classList.contains('is-checked'))).toBe(enabled)
    // 浏览器可能优先采用原生 checked，即使 aria-checked 和文字已经更新。
    await expect.poll(async () => {
      const checked = await refresh.isChecked()
      if (!client) { return { checked } }
      const { nodes } = await client.send('Accessibility.getFullAXTree')
      const control = nodes.find(node => !node.ignored && node.role?.value === 'switch' && node.name?.value === name)
      const accessible = control?.properties?.find(property => property.name === 'checked')?.value.value
      return { checked, accessible }
    }, { timeout: 3000 }).toEqual(client ? { checked: enabled, accessible: String(enabled) } : { checked: enabled })
  }
  await page.goto('/oss-migration')
  await check(true)
  await refresh.press('Space')
  await check(false)
  await expect(refresh).toBeFocused()
  await refresh.press('Space')
  await check(true)
  await refresh.press('Enter')
  await check(false)
  await root.locator('.el-switch__core').click()
  await check(true)
})
