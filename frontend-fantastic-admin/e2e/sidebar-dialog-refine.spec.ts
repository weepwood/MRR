import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { settleGeometry } from './helpers/settled-geometry'
import { openHomeWithDelayedFonts } from './helpers/startup-font'

for (const [palette, theme, delayedFonts] of [
  ['mrr', 'light'],
  ['mrr', 'dark'],
  ['gr8r', 'light'],
  ['gr8r', 'dark'],
  ['gr8r', 'dark', true],
] as const) {
  test(`${palette}/${theme}${delayedFonts ? ' 系统字体回退' : ''} 侧栏等高与个人设置弹窗`, async ({ page }, info) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(({ palette, theme }) => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { themePalette: palette, colorScheme: theme, enableMotion: false }, menu: { mode: 'single' }, layout: { enableMobileAdaptation: true } })), { palette, theme })
    if (delayedFonts) { await openHomeWithDelayedFonts(page) }
    else { await page.goto('/') }
    const account = page.locator('.account-area .account-trigger')
    await expect(account).toBeVisible()
    const height = await page.locator('#mrr-sub-navigation').evaluate(el => ({
      top: el.querySelector('.sidebar-logo')!.getBoundingClientRect().height,
      bottom: el.querySelector('.account-area')!.getBoundingClientRect().height,
    }))
    expect(height.bottom).toBe(height.top)
    await account.click()
    await page.getByRole('menuitem', { name: '个人设置' }).click()
    const dialog = page.getByRole('dialog', { name: '个人设置' })
    await expect(dialog).toBeVisible()
    await expect(dialog.locator('input[type="password"]')).toHaveCount(3)
    await expect(dialog.locator('.password-settings__title')).toHaveCSS('font-size', '16px')
    const footer = dialog.locator('.el-dialog__footer.mrr-overlay-footer')
    const save = footer.getByRole('button', { name: '保存', exact: true })
    await expect(footer).toHaveCount(1)
    await expect(footer).toHaveCSS('border-top-width', '1px')
    await expect(dialog.locator('.password-settings__actions')).toHaveCount(0)
    expect(await save.evaluate((el: HTMLButtonElement) => el.form?.id === el.getAttribute('form') && !!el.form?.closest('.password-settings'))).toBe(true)
    const inputs = dialog.locator('input[type="password"]')
    const messages = dialog.locator('.password-settings__message')
    const geometry = () => dialog.locator('.el-dialog').evaluate((el) => {
      const rect = (node: Element) => {
        const r = node.getBoundingClientRect()
        return [r.x, r.y, r.width, r.height]
      }
      return [el, ...el.querySelectorAll('.password-settings__field-head, .el-input__wrapper, .mrr-overlay-footer')].flatMap(rect)
    })
    for (const width of [1440, 375, 320]) {
      await page.setViewportSize({ width, height: 850 })
      await inputs.nth(0).fill('Old-Synthetic-123')
      await inputs.nth(1).fill('New-Synthetic-456')
      await inputs.nth(2).fill('New-Synthetic-456')
      await expect(messages).toHaveCount(0)
      await settleGeometry(dialog)
      const baseline = await geometry()
      for (let i = 0; i < 3; i++) { await inputs.nth(i).fill('') }
      await save.click()
      await expect(messages).toHaveCount(3)
      await expect(dialog.getByText('请输入原密码', { exact: true })).toBeVisible()
      await expect.poll(async () => Math.max(...(await geometry()).map((v, i) => Math.abs(v - baseline[i]!)))).toBeLessThanOrEqual(1)
      // The complete message fits in the label row at supported viewport sizes.
      await expect.poll(() => messages.evaluateAll(nodes => nodes.every((el) => {
        const text = el.getBoundingClientRect()
        const label = el.parentElement!.querySelector('.password-settings__label')!.getBoundingClientRect()
        const input = el.closest('.password-settings__field')!.querySelector('.el-input__wrapper')!.getBoundingClientRect()
        return text.left >= label.right - 1 && Math.abs(text.right - input.right) <= 1 && text.bottom <= input.top + 1 && el.scrollWidth <= el.clientWidth + 1
      }))).toBe(true)
      await inputs.nth(0).fill('Old-Synthetic-123')
      await inputs.nth(1).fill('Old-Synthetic-123')
      await inputs.nth(2).fill('Mismatch-789')
      await save.click()
      await expect(dialog.getByText('新密码不能与原密码相同', { exact: true })).toBeVisible()
      await expect(dialog.getByText('两次输入的密码不一致', { exact: true })).toBeVisible()
      await expect.poll(async () => Math.max(...(await geometry()).map((v, i) => Math.abs(v - baseline[i]!)))).toBeLessThanOrEqual(1)
      await expect.poll(() => messages.evaluateAll(nodes => nodes.every(el => el.scrollWidth <= el.clientWidth + 1))).toBe(true)
      const rect = await dialog.locator('.el-dialog').count() ? await dialog.locator('.el-dialog').boundingBox() : await dialog.boundingBox()
      expect(rect!.x).toBeGreaterThanOrEqual(0)
      expect(rect!.x + rect!.width).toBeLessThanOrEqual(width + 1)
      await expect.poll(() => footer.evaluate((el) => {
        const shell = el.closest('.el-dialog')!.getBoundingClientRect()
        const edge = el.getBoundingClientRect()
        return Math.max(Math.abs(edge.left - shell.left), Math.abs(edge.right - shell.right))
      })).toBeLessThanOrEqual(1)
      await expect(save).toBeInViewport()
      await page.screenshot({ path: info.outputPath(`profile-${width}.png`) })
    }
    await dialog.locator('.el-dialog__headerbtn').click()
    await expect(dialog).toBeHidden()
  })
}

test('查询记录独立标题、筛选条、关闭按钮及历史隐私', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: { code: 200, data: [{ id: 1, bah: '94001', sjh: '1234', imageCount: 0, queryCount: 0, success: false, searchedAt: new Date(Date.now() - 1000).toISOString(), favorite: false }] } }))
  await page.goto('/archive/embed')
  const all = page.getByRole('button', { name: '全部记录', exact: true })
  await expect(all).toBeVisible()
  await all.click()
  const dialog = page.getByRole('dialog', { name: '查询记录' })
  await expect(dialog).toBeVisible()
  await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
  expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(dialog.locator('.el-dialog__footer')).toHaveCount(0)
  await expect(dialog.getByText('暂无成功查询记录')).toBeVisible()
  const header = dialog.locator('.el-dialog__header')
  const filters = dialog.getByRole('group', { name: '筛选搜索记录' })
  const close = dialog.locator('.el-dialog__headerbtn')
  for (const width of [1440, 375]) {
    await page.setViewportSize({ width, height: 850 })
    const h = (await header.boundingBox())!
    const f = (await filters.boundingBox())!
    const c = (await close.boundingBox())!
    expect(f.y).toBeGreaterThanOrEqual(h.y + h.height)
    expect(f.y).toBeGreaterThanOrEqual(c.y + c.height)
    await dialog.getByRole('button', { name: /失败查询/ }).click()
    await expect(dialog.getByText('病案号 94001')).toBeVisible()
    await filters.getByRole('button', { name: /收藏病案/ }).click()
    await expect(dialog.getByText('暂无收藏病案')).toBeVisible()
    await page.screenshot({ path: info.outputPath(`history-${width}.png`) })
  }
  await close.click()
  await expect(dialog).toBeHidden()
})
