import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, prepareReader } from './helpers/reader-sample'

// Record only the synthetic image order emitted to the system frame. No device is used.
async function observeOutputFrame(page: Page) {
  await page.evaluate(() => {
    const append = document.body.appendChild.bind(document.body)
    const outputs: string[][] = []
    document.body.dataset.readerOutputs = '[]'
    document.body.appendChild = ((node: Node) => {
      const result = append(node)
      if (node instanceof HTMLIFrameElement && node.style.width === '0px' && node.contentWindow) {
        node.contentWindow.print = () => {
          outputs.push(Array.from(node.contentDocument!.images, img => new URL(img.src).pathname))
          document.body.dataset.readerOutputs = JSON.stringify(outputs)
          node.contentWindow!.dispatchEvent(new Event('afterprint'))
        }
      }
      return result
    }) as typeof document.body.appendChild
  })
  return () => page.evaluate(() => JSON.parse(document.body.dataset.readerOutputs!))
}

test('确认打印后缺图阻止系统打印，定位原选图并明确重试一次，保持排序与设置', async ({ page }) => {
  await prepareReader(page)
  let delayed = false
  const gate = holdRequest()
  await page.route('**/reader-sample/**', async (route) => {
    const request = route.request()
    if (delayed && request.frame().parentFrame() && request.url().includes('-0.svg')) { await gate.ready }
    await route.fulfill({
      contentType: 'image/svg+xml',
      headers: { 'cache-control': 'no-store' },
      body: '<svg width="200" height="260" xmlns="http://www.w3.org/2000/svg"><text x="20" y="40">合成样张</text></svg>',
    })
  })
  try {
    await page.goto(`/archive?bah=${firstBah}`)
    await expect(page.locator('.archive-download-all')).toBeEnabled()
    const outputs = await observeOutputFrame(page)
    await page.locator('.thumb-check').nth(0).click()
    await page.locator('.thumb-check').nth(4).click()
    await page.getByRole('button', { name: '打印选中页面（2）' }).click()
    const dialog = page.getByRole('dialog', { name: '打印预览' })
    await dialog.locator('.print-drag').first().press('Alt+ArrowDown')
    const margin = dialog.getByRole('spinbutton', { name: '上边距' })
    await margin.fill('7')
    await margin.press('Tab')
    const confirm = dialog.getByRole('button', { name: '确认打印' })
    await expect(confirm).toBeEnabled()
    delayed = true
    await confirm.click()
    await expect(dialog).toContainText('已就绪 1/2，等待选图 1 · P1')
    await expect(dialog).toContainText('选图 1 · P1 加载超时')
    expect(await outputs()).toEqual([])
    delayed = false
    gate.release()
    await expect(margin).toHaveValue('7')
    await expect(dialog.locator('.print-thumbnail b')).toHaveText(['选图 2 · P1', '选图 1 · P1'])
    await dialog.getByRole('button', { name: '重试打印', exact: true }).click()
    await expect.poll(outputs).toEqual([['/reader-sample/00009401-4.svg', '/reader-sample/00009401-0.svg']])
    await expect(dialog).not.toContainText('加载超时')
    await expect(confirm).toBeEnabled()
    await expect(page.locator('.archive-selection-count')).toContainText('已选 2 张')
  }
  finally {
    gate.release()
  }
})

test('预览帧缺图明确指出原选图，不允许打印或保存排版 PDF', async ({ page }) => {
  await prepareReader(page)
  await page.route('**/reader-sample/**', async (route) => {
    if (route.request().frame().parentFrame() && route.request().url().includes('-1.svg')) {
      return route.fulfill({ status: 404, body: '' })
    }
    await route.fallback()
  })
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await page.locator('.thumb-check').nth(0).click()
  await page.locator('.thumb-check').nth(1).click()
  await page.getByRole('button', { name: '打印选中页面（2）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog).toContainText('选图 2 · P1 加载失败')
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeDisabled()
  await expect(dialog.getByRole('button', { name: '保存排版 PDF' })).toBeDisabled()
})
