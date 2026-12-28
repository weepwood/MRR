import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('搜索业务词可聚焦说明。恢复档案浏览保留其他分区草稿，取消与放弃均不写入', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  const writes: string[] = []
  page.on('request', (request) => {
    if (request.method() !== 'GET' && request.url().includes('/api/v1/settings')) { writes.push(request.method()) }
  })
  await page.goto('/settings?section=system')
  const name = page.getByRole('textbox', { name: '系统名称', exact: true })
  await expect(name).toBeEditable()
  const original = await name.inputValue()
  await name.fill('合成草稿')
  const search = page.getByRole('textbox', { name: '搜索设置' })
  for (const [query, anchor] of [
    ['自动隐藏', 'archive-tools'],
    ['打印预设', 'archive-print'],
    ['ＺＩＰ', 'archive-export'],
    ['PDF 导出进度', 'archive-export'],
    ['原始尺寸', 'archive-auto-fit'],
  ]) {
    await search.fill(query)
    await expect(page.getByRole('option').first()).toBeVisible()
    await search.press('Enter')
    const target = page.locator(`[data-settings-search-target="${anchor}"]`)
    await expect(target).toBeFocused()
    await expect(target).toBeInViewport()
  }
  const fit = page.getByRole('switch', { name: '不放大小图' })
  await expect(fit).toBeChecked()
  await page.getByText('不放大小图', { exact: true }).click()
  await expect(fit).not.toBeChecked()
  await page.getByRole('button', { name: '恢复默认', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '恢复「档案浏览」默认值' })
  await expect(dialog).toContainText('单页小图缩放')
  await expect(dialog).not.toContainText('合成草稿')
  await dialog.getByRole('button', { name: '确认恢复' }).click()
  await expect(fit).toBeChecked()
  await page.locator('.settings-nav-item').filter({ hasText: '系统信息' }).click()
  await expect(name).toHaveValue('合成草稿')
  await page.getByRole('button', { name: '更多恢复选项' }).click()
  await page.getByText('恢复全部普通分区的默认值').click()
  await page.getByRole('dialog').getByRole('button', { name: '取消', exact: true }).click()
  await expect(name).toHaveValue('合成草稿')
  await page.getByRole('button', { name: '放弃本组修改' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '确认放弃' }).click()
  await expect(name).toHaveValue(original)
  expect(writes).toEqual([])
})

test('阅读设置可单独清除四项本机覆盖，保留其余阅读偏好', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
    archiveFitMode: 'height',
    archivePreviewMode: 'single',
    archiveViewMode: 'list',
    archiveThumbnailSize: 320,
    archiveNotifySelected: true,
  })))
  await page.route('**/api/v1/settings', route => route.fulfill({ json: { code: 200, data: { archiveAutoFit: 'false', archiveThumbnailSize: '240' } } }))
  await page.goto('/archive?bah=00800003')
  await page.getByRole('button', { name: '更多显示设置' }).click()
  const panel = page.locator('.archive-reading-settings-dialog')
  await expect(panel.locator('.reading-source')).toContainText('全院设置')
  await expect(panel.locator('.reading-source')).toContainText('已在本机调整影像列表、缩略图宽度、预览模式、小图缩放')
  await expect(panel.getByRole('radio', { name: '不放大小图' })).toBeChecked()
  await panel.getByRole('button', { name: '跟随默认值' }).click()
  await expect(panel.getByRole('radio', { name: '允许放大' })).toBeChecked()
  await expect(panel.locator('.reading-source')).not.toContainText('已在本机调整')
  const stored = await page.evaluate(() => JSON.parse(localStorage.getItem('MRR-ADMIN:archive-local-preferences')!))
  expect(stored).toEqual({ archiveNotifySelected: true })
})
