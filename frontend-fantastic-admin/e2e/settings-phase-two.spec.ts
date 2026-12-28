import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { firstBah, holdRequest, prepareReader } from './helpers/reader-sample'
import { chooseReadingSetting, revealReaderToolbar } from './helpers/reading-settings'

const double = {
  archivePrintTemplate: 'double',
  archivePrintDoubleMargin: '9',
  archivePrintDoubleOrientation: 'landscape',
  archivePrintDoubleAutoRotate: 'false',
  archivePrintDoublePageNumbers: 'true',
}

test('发布双图时核对整套参数，旧版本冲突后重新确认。恢复打印组不修改阅读默认值', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  let current: Record<string, string> = { archiveLayoutMode: 'wall' }
  const writes: Record<string, unknown>[] = []
  await page.route('**/api/v1/settings', (route) => {
    if (route.request().method() === 'PUT') {
      const body = route.request().postDataJSON()
      writes.push(body)
      if (writes.length === 1) {
        current.archivePrintDoubleMargin = '8'
        return route.fulfill({ status: 409, json: { code: 409, message: '设置已变化' } })
      }
      const { _expected, ...patch } = body
      expect(_expected.archivePrintDoubleMargin).toBe('8')
      current = { ...current, ...patch }
    }
    return route.fulfill({ json: { code: 200, data: current } })
  })
  await page.goto('/settings?section=print')
  const panel = page.locator('.print-section')
  await expect(panel.locator('svg[role=img]')).toHaveCount(2)
  await panel.locator('.el-segmented').first().getByText('A4 双图').click()
  await panel.getByRole('switch', { name: 'A4 双图页码' }).press('Space')
  await expect(panel.locator('.layout.active')).toContainText('A4 双图')
  const submit = async () => {
    await page.getByRole('button', { name: '保存设置', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '确认保存设置' })
    await expect(dialog).toContainText('默认打印模板')
    await dialog.getByRole('button', { name: '确认保存', exact: true }).click()
  }
  expect(writes).toHaveLength(0)
  await submit()
  const margin = panel.getByRole('spinbutton', { name: 'A4 双图页边距' })
  await expect(margin).toHaveValue('8')
  expect(writes).toEqual([{
    archivePrintTemplate: 'double',
    archivePrintDoublePageNumbers: 'true',
    _expected: Object.fromEntries(Object.keys(double).map(key => [key, null])),
  }])
  await submit()
  await expect(page.locator('.section-save-summary')).toContainText('已与服务器同步')
  expect(current).toEqual({ archiveLayoutMode: 'wall', archivePrintTemplate: 'double', archivePrintDoubleMargin: '8', archivePrintDoublePageNumbers: 'true' })
  await expect(page.locator('.el-message')).toHaveCount(0)
  await panel.screenshot({ path: info.outputPath('templates.png'), animations: 'disabled' })
  // 另一位管理员可能已更新正在使用的模板。仅编辑备用模板时不能宣称当前默认参数。
  current.archivePrintDoubleMargin = '12'
  await panel.getByRole('switch', { name: 'A4 单图页码' }).press('Space')
  await page.getByRole('button', { name: '保存设置', exact: true }).click()
  const confirm = page.getByRole('dialog', { name: '确认保存设置' })
  await expect(confirm).toContainText('仅调整备用打印模板')
  await expect(confirm).not.toContainText('四边 8 mm')
  await confirm.getByRole('button', { name: '返回修改' }).click()
  await page.getByRole('button', { name: '恢复默认', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '确认恢复' }).click()
  await expect(margin).toHaveValue('2')
  await expect(panel.locator('.layout.active')).toContainText('A4 单图')
  await page.locator('.settings-nav-item').filter({ hasText: '档案浏览' }).click()
  await expect(page.locator('.el-segmented__item.is-selected').filter({ hasText: '全景平铺' })).toBeVisible()
  expect(writes).toHaveLength(2)
})

test('打印本页和多选在打开时各读取一次。恢复沿用快照，下一次采用新模板，读取失败回退', async ({ page }) => {
  await prepareReader(page)
  let count = 0
  await page.route('**/api/v1/settings/archive', (route) => {
    count++
    if (count === 3) { return route.abort('failed') }
    if (count === 4) { return route.fulfill({ status: 403, json: { code: 403 } }) }
    return route.fulfill({ json: { code: 200, data: count === 1 ? double : { archivePrintSingleMargin: '6' } } })
  })
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.thumb-check').first().click()
  await page.locator('.thumb-check').nth(1).click()
  await revealReaderToolbar(page)
  await page.getByRole('button', { name: '打印本页', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const margin = dialog.getByRole('spinbutton', { name: '上边距' })
  const cancel = dialog.getByRole('button', { name: '取消', exact: true })
  await expect(dialog).toContainText('仅本页，原已选 2 张保留')
  await expect(dialog).toContainText('全院 A4 双图')
  await expect(dialog.frameLocator('.print-paper-frame').locator('footer')).toHaveText('1 / 1')
  const paper = dialog.frameLocator('.print-paper-frame').locator('.print-page').first()
  const size = await paper.evaluate(el => [el.clientWidth, el.clientHeight].map(px => Math.round(px * 25.4 / 96)))
  expect(size).toEqual([297, 209]) // 纸高预留 0.6 mm 防止浏览器分页舍入多出一张。
  await expect(dialog.getByRole('radio', { name: '横向' })).toBeChecked()
  await expect(dialog.getByRole('radio', { name: '2 张', exact: true })).toBeChecked()
  await expect(dialog.getByRole('checkbox', { name: '自动旋转影像' })).not.toBeChecked()
  await expect(margin).toHaveValue('9')
  await dialog.getByRole('radio', { name: '4 张', exact: true }).press('Space')
  await dialog.getByRole('button', { name: '恢复默认', exact: true }).click()
  await expect(dialog.getByRole('radio', { name: '2 张', exact: true })).toBeChecked()
  await expect(margin).toHaveValue('9')
  expect(count).toBe(1)
  await cancel.click()
  const print = page.getByRole('button', { name: '打印选中页面（2）' })
  await print.click()
  await expect(dialog).toContainText('共 2 张影像 · 2 页')
  await expect(margin).toHaveValue('6')
  await cancel.click()
  await print.click()
  await expect(dialog).toContainText('内置 A4 单图')
  await expect(margin).toHaveValue('2')
  expect(count).toBe(3)
  await cancel.click()
  await print.click()
  await expect(page.getByText('阅片访问已被拒绝，请重新确认权限')).toBeVisible()
  await expect(dialog).toHaveCount(0)
})

test('等待模板时取消不会被迟到响应重新打开。切换本机四图不自动套用命名预设', async ({ page }) => {
  await prepareReader(page)
  const pending = holdRequest()
  let reads = 0
  await page.route('**/api/v1/settings/archive', async (route) => {
    reads++
    await pending.ready
    await route.fulfill({ json: { code: 200, data: double } })
  })
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.thumb-check').first().click()
  const print = page.getByRole('button', { name: '打印选中页面（1）' })
  await print.click()
  await expect.poll(() => reads).toBe(1)
  await page.keyboard.press('Escape')
  pending.release()
  await page.getByRole('button', { name: '更多显示设置' }).click()
  await chooseReadingSetting(page, '初始打印排版', '本机 A4 四图')
  await page.getByRole('button', { name: '完成', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog).toHaveCount(0)
  await print.click()
  await expect(dialog).toContainText('本机 A4 四图')
  await expect(dialog.getByRole('radio', { name: '4 张', exact: true })).toBeChecked()
  expect(reads).toBe(1)
})

test('全院平铺和长图可逐项跟随，保留本机工具栏覆盖。空白页焦点和折叠不触发查询', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const queries = await prepareReader(page)
  await page.route('**/api/v1/settings', route => route.fulfill({ json: { code: 200, data: {
    archiveLayoutMode: 'wall',
    archiveToolbarAutoHide: 'false',
    archiveFullscreenAutoLong: 'true',
  } } }))
  await page.addInitScript(() => {
    if (localStorage.getItem('seeded')) { return }
    localStorage.setItem('seeded', 'true')
    localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'standard' }))
    localStorage.setItem('MRR-ADMIN:archive-toolbar-auto-hide', 'true')
    localStorage.setItem('MRR-ADMIN:archive-fullscreen-auto-long', 'false')
  })
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.thumb-item').first()).toBeVisible()
  await page.getByRole('button', { name: '更多显示设置' }).click()
  const settings = page.locator('.archive-reading-settings-dialog')
  await expect(settings.locator('.reading-source')).toContainText('全院设置')
  await expect(settings.getByRole('radio', { name: '整图预览' })).toBeChecked()
  await settings.getByRole('button', { name: '全屏阅读跟随全院' }).click()
  await expect(settings.getByRole('radio', { name: '自动长图阅读' })).toBeChecked()
  await settings.getByRole('button', { name: '布局跟随全院' }).click()
  await expect(settings.getByRole('radio', { name: '全景平铺' })).toBeChecked()
  await expect(settings.getByRole('switch', { name: '自动隐藏工具栏' })).toBeChecked()
  await settings.getByRole('button', { name: '工具栏自动隐藏跟随全院' }).click()
  await expect(settings.getByRole('switch', { name: '自动隐藏工具栏' })).not.toBeChecked()
  await chooseReadingSetting(page, '空白页初始焦点', '上架号')
  await settings.getByRole('switch', { name: '空白页默认折叠最近查询' }).press('Space')
  await settings.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-wall')).toBeVisible()
  await page.goto('/archive')
  await expect(page.getByRole('textbox', { name: '上架号' })).toBeFocused()
  await page.getByRole('button', { name: '展开最近查询' }).click()
  await expect(page.locator('.archive-empty-recent')).toBeVisible()
  expect(queries).toHaveLength(1)
})

test('共用工作站切换已核验账号，个人排版和工具栏互不覆盖', async ({ page }) => {
  await prepareReader(page)
  let account = 801
  await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: {
    id: account,
    username: `synthetic-${account}`,
    roleCode: 'ADMIN',
    status: 'active',
    mustChangePassword: false,
  } } }))
  await page.route('**/api/v1/settings', route => route.fulfill({ json: { code: 200, data: { archiveToolbarAutoHide: 'true' } } }))
  const panel = page.locator('.archive-reading-settings-dialog')
  const open = async () => {
    await page.goto(`/archive?bah=${firstBah}`)
    await page.getByRole('button', { name: '更多显示设置' }).click()
    await expect(panel.locator('.reading-source')).toContainText('全院设置')
  }
  await open()
  const toggle = panel.getByRole('switch', { name: '自动隐藏工具栏' })
  await toggle.press('Space')
  await chooseReadingSetting(page, '初始打印排版', '本机 A4 双图')
  await expect(toggle).not.toBeChecked()
  account = 802
  await open()
  await expect(toggle).toBeChecked()
  await expect(panel.locator('[aria-label="查询与输出"]')).toContainText('跟随全院')
  await chooseReadingSetting(page, '初始打印排版', '本机 A4 四图')
  account = 801
  await open()
  await expect(toggle).not.toBeChecked()
  await expect(panel.locator('[aria-label="查询与输出"]')).toContainText('本机 A4 双图')
})
