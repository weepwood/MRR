import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, nextBah, prepareReader } from './helpers/reader-sample'
import { keepReaderToolbarVisible, revealReaderToolbar } from './helpers/reading-settings'
import { settleGeometry } from './helpers/settled-geometry'

// Record only the synthetic image order emitted to the system frame. No device is used.
async function observeOutputFrame(page: Page, reorderOnFocus = false) {
  await page.evaluate((reorder) => {
    const append = document.body.appendChild.bind(document.body)
    const outputs: string[][] = []
    document.body.dataset.readerOutputs = '[]'
    document.body.appendChild = ((node: Node) => {
      const result = append(node)
      if (node instanceof HTMLIFrameElement && node.style.width === '0px' && node.contentWindow) {
        if (reorder) {
          reorder = false
          node.contentWindow.focus = () => {
            const [first, second] = Array.from(node.contentDocument!.images)
            second.after(first)
          }
        }
        node.contentWindow.print = () => {
          outputs.push(Array.from(node.contentDocument!.images, img => new URL(img.src).pathname))
          document.body.dataset.readerOutputs = JSON.stringify(outputs)
          node.contentWindow!.dispatchEvent(new Event('afterprint'))
        }
      }
      return result
    }) as typeof document.body.appendChild
  }, reorderOnFocus)
  return () => page.evaluate(() => JSON.parse(document.body.dataset.readerOutputs!))
}

// Hold the synthetic system printer until the test explicitly completes the job.
// This exercises the browser queue boundary without touching a physical printer.
async function observePendingPrintQueue(page: Page) {
  await page.evaluate(() => {
    const append = document.body.appendChild.bind(document.body)
    const queue: string[][] = []
    document.body.dataset.readerPrintQueue = '[]'
    ;(window as typeof window & { __mrrCompletePrint?: () => void }).__mrrCompletePrint = () => {}
    document.body.appendChild = ((node: Node) => {
      const result = append(node)
      if (node instanceof HTMLIFrameElement && node.style.width === '0px' && node.contentWindow) {
        node.contentWindow.print = () => {
          const output = Array.from(node.contentDocument!.images, img => new URL(img.src).pathname)
          queue.push(output)
          document.body.dataset.readerPrintQueue = JSON.stringify(queue)
          ;(window as typeof window & { __mrrCompletePrint?: () => void }).__mrrCompletePrint = () => {
            node.contentWindow!.dispatchEvent(new Event('afterprint'))
          }
        }
      }
      return result
    }) as typeof document.body.appendChild
  })
  return {
    queue: () => page.evaluate(() => JSON.parse(document.body.dataset.readerPrintQueue!)),
    complete: () => page.evaluate(() => (window as typeof window & { __mrrCompletePrint?: () => void }).__mrrCompletePrint?.()),
  }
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

test('打印本页只创建当前影像的预览快照，其他分类的选页及普通多选打印均保持', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}`)
  const outputs = await observeOutputFrame(page)
  const print = page.getByRole('button', { name: '打印本页', exact: true })
  await revealReaderToolbar(page)
  await expect(print).toBeEnabled()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const previews = dialog.locator('.print-thumbnail img')
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  const close = dialog.getByRole('button', { name: '取消', exact: true })
  await print.click()
  await expect(dialog).toContainText('仅本页')
  await expect(previews).toHaveCount(1)
  await expect(previews).toHaveAttribute('src', /-0\.svg$/)
  await expect(confirm).toBeEnabled()
  expect(await outputs()).toEqual([])
  await close.click()
  await expect(dialog).toHaveCount(0)
  const check = page.locator('.thumb-check')
  await check.nth(0).click()
  await check.nth(4).click()
  await page.locator('.thumb-item').nth(2).click()
  await expect(page.locator('.archive-image-position')).toHaveText('3 / 6 张')
  await revealReaderToolbar(page)
  await print.click()
  await expect(dialog).toContainText('仅本页，原已选 2 张保留')
  await expect(previews).toHaveCount(1)
  await expect(previews).toHaveAttribute('src', /-2\.svg$/)
  await expect(confirm).toBeEnabled()
  expect(await outputs()).toEqual([])
  await confirm.click()
  await expect.poll(outputs).toEqual([[`/reader-sample/${firstBah}-2.svg`]])
  await close.click()
  await expect(check.nth(0)).toHaveAttribute('aria-checked', 'true')
  await expect(check.nth(2)).toHaveAttribute('aria-checked', 'false')
  await expect(check.nth(4)).toHaveAttribute('aria-checked', 'true')
  await page.getByRole('button', { name: '打印选中页面（2）' }).click()
  await expect(dialog).not.toContainText('仅本页')
  await expect(previews).toHaveCount(2)
  await expect(previews.first()).toHaveAttribute('src', /-0\.svg$/)
  await expect(previews.last()).toHaveAttribute('src', /-4\.svg$/)
})

test('查阅打印按阅读区宽度保留本页入口，四位数选页不改变打印对象', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await prepareReader(page, { count: 1000 })
  await page.goto(`/archive?bah=${firstBah}&page=3`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await page.locator('.type-tabs .el-checkbox').first().click()
  const selected = page.getByRole('button', { name: '查看已选 1000 张影像' })
  await expect(selected).toBeVisible()
  const bar = page.locator('.mrr-inline-toolbar')
  const print = bar.getByRole('button', { name: '打印本页', exact: true })
  const more = bar.getByRole('button', { name: '更多工具', exact: true })
  // 375px 也覆盖桌面浏览器预留滚动条后，390px 窗口的实际可用宽度。
  for (const width of [1366, 1140, 1101, 1100, 390, 375, 320]) {
    await page.setViewportSize({ width, height: 768 })
    await settleGeometry(bar)
    const pinned = bar.locator('.reader-pinned-tools')
    await expect(pinned.locator('[data-tool-id=category]')).toHaveCount([1366, 1100].includes(width) ? 1 : 0)
    await expect(pinned.locator('[data-tool-id=printPage]')).toHaveCount(width === 320 ? 0 : 1)
    await expect.poll(() => bar.evaluate((el) => {
      const box = el.getBoundingClientRect()
      const host = el.closest('.preview-panel')!.getBoundingClientRect()
      return box.left >= host.left && box.right <= host.right && el.scrollWidth <= el.clientWidth + 1
    })).toBe(true)
    if (width <= 390) {
      // 聚焦保持回顶按钮可见，避免自动隐藏后点击才通过。
      const back = page.getByRole('button', { name: '回到顶部' })
      await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight))
      await back.focus()
      await expect(back).toBeInViewport({ ratio: 0.99 })
      await settleGeometry(back)
      for (const offset of [0, 32]) {
        await page.evaluate(d => window.scrollTo(0, document.documentElement.scrollHeight - innerHeight - d), offset)
        await expect.poll(() => more.evaluate((button) => {
          const box = button.getBoundingClientRect()
          return button.contains(document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2))
        }), { timeout: 2000 }).toBe(true)
      }
    }
    await more.click()
    await expect(print).toHaveCount(1)
    await expect(bar.getByTitle('当前影像缩放比例')).toHaveText(/^\d+%$/)
    await expect(bar.locator('.preview-type-select')).toHaveCount(1)
    await more.click()
  }
  await page.setViewportSize({ width: 1101, height: 768 })
  await print.click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog).toContainText('仅本页，原已选 1000 张保留')
  await expect(dialog.locator('.print-thumbnail img')).toHaveAttribute('src', /-2\.svg$/)
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(selected).toBeVisible()
})

test('打印本页等待显示原图和资料核对，有未提交的换号时禁用', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  const image = holdRequest()
  const patient = holdRequest()
  await prepareReader(page, { slowPatient: patient.ready })
  await page.route('**/reader-sample/*-1.svg', async (route) => {
    await image.ready
    await route.fallback()
  })
  try {
    await page.goto(`/archive?bah=${firstBah}`)
    const print = page.getByRole('button', { name: '打印本页', exact: true })
    await expect(page.locator('.inline-image-viewport img.is-loaded')).toBeVisible()
    await expect(print).toBeDisabled()
    patient.release()
    await expect(print).toBeEnabled()
    await page.locator('.preview-panel').press('ArrowRight')
    await expect(print).toBeDisabled()
    image.release()
    await expect(print).toBeEnabled()
    await page.locator('[name=archive-bah]').fill('00009402')
    await expect(print).toBeDisabled()
    await expect(page.getByRole('dialog', { name: '打印预览' })).toHaveCount(0)
  }
  finally { image.release(); patient.release() }
})

test('已有工具栏配置保持，打印本页可从更多打开，全屏不会出现错位打印入口', async ({ page }) => {
  await prepareReader(page)
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-viewer-toolbar-items', JSON.stringify(['selection'])))
  await page.goto(`/archive?bah=${firstBah}`)
  const reader = page.locator('.mrr-inline-toolbar')
  const print = (host: ReturnType<Page['locator']>) => host.getByRole('button', { name: '打印本页', exact: true })
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await revealReaderToolbar(page)
  await expect(print(reader)).toHaveCount(0)
  await reader.getByRole('button', { name: '更多工具', exact: true }).click()
  await print(reader).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog).toContainText('仅本页')
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await page.locator('.preview-panel').press('Space')
  const viewer = page.locator('.el-image-viewer__wrapper')
  await expect(viewer).toBeVisible()
  await revealReaderToolbar(page)
  await viewer.getByRole('button', { name: '更多工具', exact: true }).click()
  await expect(print(viewer)).toHaveCount(0)
  expect(await page.evaluate(() => localStorage.getItem('MRR-ADMIN:archive-viewer-toolbar-items'))).toBe('["selection"]')
})

test('预览或聚焦后清单换序均不送印，修正后仅手动确认的原序两张可输出', async ({ page }) => {
  await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  const outputs = await observeOutputFrame(page, true)
  await page.locator('.thumb-check').nth(0).click()
  await page.locator('.thumb-check').nth(4).click()
  await page.getByRole('button', { name: '打印选中页面（2）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  await expect(confirm).toBeEnabled()
  await dialog.locator('.print-paper-frame').evaluate((frame: HTMLIFrameElement) => {
    const [first, second] = Array.from(frame.contentDocument!.images)
    second.after(first)
  })
  await confirm.click()
  await expect(dialog).toContainText('预览影像与当前清单不一致')
  expect(await outputs()).toEqual([])
  await dialog.getByRole('button', { name: '重新加载', exact: true }).click()
  await confirm.click()
  await expect(dialog).toContainText('打印影像清单不符，未送印')
  expect(await outputs()).toEqual([])
  await dialog.getByRole('button', { name: '重试打印' }).click()
  await expect.poll(outputs).toEqual([['/reader-sample/00009401-0.svg', '/reader-sample/00009401-4.svg']])
  await expect(confirm).toBeEnabled()
})

test('打印确认前切换住院，失效的确认按钮不能把上次选页送印', async ({ page }) => {
  await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}`)
  const outputs = await observeOutputFrame(page)
  await page.locator('.thumb-check').first().click()
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  await expect(confirm).toBeEnabled()
  const oldButton = await confirm.elementHandle()
  await page.evaluate((bah) => {
    history.pushState(history.state, '', `/archive?bah=${bah}`)
    window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }))
  }, nextBah)
  await expect(dialog).toHaveCount(0)
  await expect(page.locator('.preview-image.is-loaded')).toHaveAttribute('src', new RegExp(`${nextBah}-0.svg$`))
  await oldButton.evaluate(button => (button as HTMLButtonElement).click())
  await expect(page.getByRole('button', { name: '打印选中页面（1）' })).toHaveCount(0)
  await expect(page.locator('.print-paper-frame')).toHaveCount(0)
  expect(await outputs()).toEqual([])
})

for (const change of ['换档', '撤权']) {
  test(`打印确认后等待服务器复核时${change}，迟到响应不能送印`, async ({ page }) => {
    await prepareReader(page)
    await page.goto(`/archive?bah=${firstBah}`)
    await expect(page.locator('.archive-download-all')).toBeEnabled()
    const outputs = await observeOutputFrame(page)
    await page.locator('.thumb-check').first().click()
    await page.getByRole('button', { name: '打印选中页面（1）' }).click()
    const dialog = page.getByRole('dialog', { name: '打印预览' })
    const confirm = dialog.getByRole('button', { name: '确认打印' })
    await expect(confirm).toBeEnabled()
    const started = holdRequest()
    const server = holdRequest()
    await page.route('**/api/v1/auth/me', async (route) => {
      const response = await route.fetch()
      const json = await response.json()
      if (change === '撤权') {
        json.data.roleCode = 'OPERATOR'
        json.data.permissions = ['search:read']
      }
      started.release()
      await server.ready
      await route.fulfill({ response, json })
    }, { times: 1 })
    const finished = page.waitForResponse('**/api/v1/auth/me')
    try {
      await confirm.click()
      await started.ready
      expect(await outputs()).toEqual([])
      if (change === '换档') {
        await page.evaluate((bah) => {
          history.pushState(history.state, '', `/archive?bah=${bah}`)
          window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }))
        }, nextBah)
        await expect(dialog).toHaveCount(0)
        await expect(page.locator('.preview-image.is-loaded')).toHaveAttribute('src', new RegExp(`${nextBah}-0.svg$`))
      }
    }
    finally { server.release() }
    await (await finished).finished()
    await expect(dialog).toHaveCount(0)
    await expect(page.locator('.print-paper-frame')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '打印选中页面（1）' })).toHaveCount(0)
    await settleGeometry(page.locator('body'))
    expect(await outputs()).toEqual([])
  })
}

test('打印队列在系统完成信号前只提交一次，完成后清理隐藏帧', async ({ page }) => {
  await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  const queue = await observePendingPrintQueue(page)
  await page.locator('.thumb-check').first().click()
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  await expect(confirm).toBeEnabled()
  await confirm.click()
  await expect.poll(queue.queue).toEqual([[`/reader-sample/${firstBah}-0.svg`]])
  await expect(confirm).toBeDisabled()
  await confirm.evaluate(button => (button as HTMLButtonElement).click())
  await expect.poll(queue.queue).toHaveLength(1)
  await queue.complete()
  await expect(confirm).toBeEnabled()
  await expect(page.locator('body > iframe[style*="width: 0px"]')).toHaveCount(0)
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toHaveCount(0)
})
