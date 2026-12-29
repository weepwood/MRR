import type { Locator, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, prepareReader } from './helpers/reader-sample'
import { revealReaderToolbar } from './helpers/reading-settings'

async function openExternal(page: Page, layout: 'standard' | 'wall', history: boolean, allowDownload: boolean) {
  await page.setViewportSize({ width: 1366, height: 768 })
  const queries = await prepareReader(page)
  await page.addInitScript((mode) => {
    localStorage.setItem('MRR-ADMIN:archive-local-preferences:external', JSON.stringify({ archiveLayoutMode: mode }))
    localStorage.setItem('MRR-ADMIN:archive-viewer-toolbar-items:external', JSON.stringify(['selection', 'printPage', 'zoom', 'category']))
  }, layout)
  const entry = { bah: firstBah, sjh: '88003002', department: '普外科', admissionTime: '2025-06-08' }
  await page.route('**/api/v1/external/archive/context**', route => route.fulfill({ json: { code: 200, data: {
    clientId: 'synthetic',
    externalUserId: 'test',
    allowDownload,
    history,
    expiresIn: 120,
    cases: history ? [entry, { ...entry, sjh: '88003001', department: '心内科' }] : [entry],
  } } }))
  await page.route('**/api/v1/external/archive/images**', route => route.fulfill({ json: {
    code: 200,
    data: [{ ...entry, id: 9100, filename: 'sample-0.svg', btype: 3, pages: 1, img_url: '/reader-sample/0.svg' }],
  } }))
  await page.goto('/archive?external=ticket&bah=00009401&sjh=88003002')
  await expect(page.locator(layout === 'wall' ? '.archive-wall-card img' : '.preview-image.is-loaded')).toBeVisible()
  return queries
}

async function expectProtected(image: Locator) {
  await expect(image).toBeVisible()
  expect(await image.evaluate(node => ['contextmenu', 'dragstart', 'copy'].map(type =>
    node.dispatchEvent(new Event(type, { bubbles: true, cancelable: true }))))).toEqual([false, false, false])
}

for (const layout of ['standard', 'wall'] as const) {
  test(`外调历史在${layout}只提供阅读工具，保护预览和全屏图片`, async ({ page }) => {
    // 即使异常上下文同时给出历史和下载标志，也不能在历史调阅中提供下载。
    const queries = await openExternal(page, layout, true, true)
    await expect(page.getByRole('button', { name: '退出调阅' })).toHaveCount(0)
    await expect(page.locator('.archive-download-all, .thumb-check, .type-bar .el-checkbox, .archive-wall-check')).toHaveCount(0)
    if (layout === 'standard') {
      await expectProtected(page.locator('.thumb-media img'))
      await expectProtected(page.locator('.preview-image'))
      const centers = await page.locator('.archive-heading > div').evaluateAll(nodes =>
        nodes.map(node => Math.round(node.getBoundingClientRect().top + node.clientHeight / 2)))
      expect(centers).toHaveLength(2)
      expect(Math.abs(centers[0] - centers[1])).toBeLessThanOrEqual(1)
      await expect(page.locator('.case-item.active')).toContainText('88003002')
      await page.locator('.preview-panel').focus()
    }
    else {
      await expectProtected(page.locator('.archive-wall-card img'))
      await page.locator('.archive-wall-card').focus()
    }
    await page.keyboard.press('Space')
    const viewer = page.locator('.el-image-viewer__wrapper')
    await expectProtected(viewer.locator('img.el-image-viewer__img'))
    await revealReaderToolbar(page)
    await viewer.getByRole('button', { name: '更多工具', exact: true }).click()
    await expect(viewer.locator('.viewer-selection-action, .preview-type-select')).toHaveCount(0)
    await viewer.getByRole('button', { name: '自定义工具栏' }).click()
    const editor = viewer.locator('.reader-toolbar-editor')
    await expect(editor).toContainText('缩放')
    await expect(editor).not.toContainText(/查阅打印|影像整理|选中影像|影像分类|打印本页/)
    await page.emulateMedia({ media: 'print' })
    await expect(viewer).toBeHidden()
    await expect(page.locator('.archive-page')).toBeHidden()
    expect(queries).toEqual([])
  })
}

test('外调限制页面另存和打印，设置只说明可用操作，内部阅读保持原样', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await openExternal(page, 'standard', false, false)
  const shortcuts = () => page.evaluate(() => ['s', 'p'].flatMap(key =>
    [{ ctrlKey: true }, { metaKey: true }].map(modifier => document.dispatchEvent(
      new KeyboardEvent('keydown', { key, ...modifier, cancelable: true, bubbles: true }),
    ))))
  expect(await shortcuts()).toEqual([false, false, false, false])
  await expect(page.locator('.archive-download-all')).toHaveCount(0)
  await page.getByRole('button', { name: '更多显示设置' }).click()
  const settings = page.locator('.archive-reading-settings-dialog')
  await expect(settings).not.toContainText(/查询与输出|操作反馈|初始打印排版/)
  await settings.getByRole('button', { name: '快捷键与操作说明' }).click()
  await expect(settings).toContainText('结束本次外部调阅')
  await expect(settings).not.toContainText(/选中当前影像|撤销最近一次选中|缩略图勾选/)
  await page.goto('/archive?bah=00009401')
  await expect(page.locator('.preview-image.is-loaded')).toBeVisible()
  await expect(page.locator('.thumb-check').first()).toBeAttached()
  expect(await shortcuts()).toEqual([true, true, true, true])
  expect(errors).toEqual([])
})

test('非历史票据明确允许下载时，仅提供当前整档 ZIP', async ({ page }) => {
  await openExternal(page, 'standard', false, true)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await expect(page.locator('.archive-selection-actions, .preview-type-select')).toHaveCount(0)
})
