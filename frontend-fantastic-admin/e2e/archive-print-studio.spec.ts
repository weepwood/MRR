import { expect, test } from '@playwright/test'

test('打印工作台冻结选页、共享纸张排版并确认后才调用系统打印', async ({ page }, info) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  const cards = page.locator('.thumb-item')
  for (const index of [0, 2, 4]) {
    await cards.nth(index).locator('.thumb-media').click({ modifiers: ['Meta'] })
  }
  await expect(page.locator('.archive-selection-actions')).toContainText('已选 3 张')
  // Observe the native-print boundary without sending a job to a printer.
  await page.evaluate(() => {
    const append = document.body.appendChild.bind(document.body)
    document.body.appendChild = ((node: Node) => {
      const result = append(node)
      if (node instanceof HTMLIFrameElement && node.style.width === '0px' && node.contentWindow) {
        node.contentWindow.print = () => {
          document.body.dataset.testPrintHtml = node.contentDocument?.documentElement.outerHTML || ''
          document.body.dataset.testPrintTitle = document.title
        }
      }
      return result
    }) as typeof document.body.appendChild
  })
  await page.getByRole('button', { name: '打印选中页面（3）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog).toBeVisible()
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  await expect(confirm).toBeEnabled()
  await expect(dialog.locator('.print-thumbnail-row')).toHaveCount(3)
  const filename = '00800001-00800001-测试患者甲'
  await expect(dialog.locator('.print-output-filename')).toHaveText(`${filename}.pdf`)
  expect(await dialog.locator('.print-paper-frame').evaluate((el: HTMLIFrameElement) => el.contentDocument?.title)).toBe(filename)
  const appTitle = await page.title()
  expect(await dialog.locator('.print-studio-body').evaluate(el => getComputedStyle(el).padding)).toBe('0px')
  for (const side of ['上', '下', '左', '右']) {
    await expect(dialog.getByRole('spinbutton', { name: `${side}边距` })).toHaveValue('2')
  }
  await expect(dialog.getByRole('spinbutton', { name: '边框宽度' })).toHaveValue('0.2')
  const advanced = dialog.locator('.el-collapse-item')
  await expect(advanced.nth(0)).not.toHaveClass(/is-active/)
  await expect(advanced.nth(1)).not.toHaveClass(/is-active/)
  await expect(dialog.getByRole('textbox', { name: '附加水印文字' })).toBeHidden()
  await expect(dialog.getByRole('checkbox', { name: '显示打印页码' })).toBeHidden()
  const rows = await dialog.locator('.print-thumbnail-row').evaluateAll(elements => elements.map((el) => {
    const { x, y, width, height } = el.getBoundingClientRect()
    return { x, y, width, height }
  }))
  expect(rows.every((row, i) => Math.abs(row.x - rows[0].x) < 1 && (i === 0 || row.y >= rows[i - 1].y + rows[i - 1].height))).toBe(true)
  expect(await dialog.locator('.print-thumbnail-list').evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  const frame = page.frameLocator('.print-paper-frame')
  await expect(frame.locator('.print-page:visible')).toHaveCount(1)
  await expect(frame.locator('.print-watermark, footer, header')).toHaveCount(0)
  expect(await page.locator('body').getAttribute('data-test-print-html')).toBeNull()
  await dialog.getByRole('button', { name: '下一打印页' }).click()
  await expect(frame.locator('.print-page:visible')).toHaveAttribute('data-sheet', '1')
  await dialog.getByRole('button', { name: /^移除原始影像/ }).first().click()
  await expect(dialog.locator('.print-thumbnail-row')).toHaveCount(2)
  await expect(confirm).toBeEnabled()
  await dialog.locator('.el-radio-button').filter({ hasText: /^2 张$/ }).click()
  await expect(confirm).toBeEnabled()
  await expect(dialog.locator('.print-footer')).toContainText('2 张影像 · 1 页')
  await dialog.locator('.el-radio-button').filter({ hasText: /^横向$/ }).click()
  await expect(confirm).toBeEnabled()
  await dialog.getByRole('button', { name: '页眉与页脚', exact: true }).click()
  await expect(dialog.getByRole('checkbox', { name: '显示打印页码' })).not.toBeChecked()
  await dialog.getByRole('button', { name: '页眉与页脚', exact: true }).click()
  await dialog.getByRole('button', { name: '打印水印', exact: true }).click()
  await dialog.getByRole('textbox', { name: '附加水印文字' }).fill('合成测试专用')
  await expect(confirm).toBeEnabled()
  await expect(frame.locator('.print-watermark').last()).toContainText('合成测试专用')
  await expect(frame.locator('.print-page')).toHaveCount(1)
  const systemMark = dialog.getByRole('checkbox', { name: '打印系统水印' })
  await expect(systemMark).not.toBeChecked()
  await systemMark.focus()
  await systemMark.press('Space')
  await expect(systemMark).toBeChecked()
  await expect(confirm).toBeEnabled()
  await expect(frame.locator('.print-watermark')).toHaveCount(2)
  await systemMark.focus()
  await systemMark.press('Space')
  await expect(systemMark).not.toBeChecked()
  await expect(confirm).toBeEnabled()
  await expect(frame.locator('.print-watermark')).toHaveCount(1)
  await expect(frame.locator('.print-watermark')).toContainText('合成测试专用')
  const border = dialog.getByRole('checkbox', { name: '显示影像边框' })
  const width = dialog.getByRole('spinbutton', { name: '边框宽度' })
  await expect(width).toHaveValue('0.2')
  await expect(frame.locator('.print-image-box').first()).toHaveCSS('border-top-style', 'solid')
  await border.focus()
  await border.press('Space')
  await expect(border).not.toBeChecked()
  await expect(confirm).toBeEnabled()
  await expect(frame.locator('.print-image-box').first()).toHaveCSS('border-top-width', '0px')
  await border.focus()
  await border.press('Space')
  await expect(border).toBeChecked()
  await width.fill('3')
  await width.press('Enter')
  await expect(confirm).toBeEnabled()
  const pixels = await frame.locator('.print-image-box').first().evaluate(el => Number.parseFloat(getComputedStyle(el).borderTopWidth))
  expect(pixels).toBeGreaterThanOrEqual(11)
  expect(pixels).toBeLessThan(12)
  const preview = await frame.locator('.print-page').innerHTML()
  await page.screenshot({ path: info.outputPath('print-studio.png') })
  await confirm.click()
  await expect.poll(() => page.locator('body').getAttribute('data-test-print-html')).toContain('合成测试专用')
  const printed = await page.locator('body').getAttribute('data-test-print-html')
  expect(printed).toContain('size: 297mm 210mm')
  expect(printed).toContain(`<title>${filename}</title>`)
  await expect(page.locator('body')).toHaveAttribute('data-test-print-title', filename)
  await expect.poll(() => page.title()).toBe(appTitle)
  expect(printed).toContain('border:3mm solid')
  expect(printed).toContain(preview)
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(page.locator('.archive-selection-actions')).toContainText('已选 3 张')
})

test('超过打印上限时不创建工作台', async ({ page }) => {
  await page.goto('/archive?bah=00800999')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 600 张')
  await page.locator('.type-tab-entry').first().locator('.el-checkbox').click()
  await page.getByRole('button', { name: '打印选中页面（600）' }).click()
  await expect(page.getByText('超出上限请分批打印', { exact: false })).toBeVisible()
  await expect(page.locator('.print-paper-frame')).toHaveCount(0)
})

test('多个命名打印预设独立保存、恢复、更新和删除', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  const open = () => page.getByRole('button', { name: '打印选中页面（1）' }).click()
  await open()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const saveAs = async (name: string) => {
    await dialog.getByRole('button', { name: '另存为', exact: true }).click()
    await dialog.getByRole('textbox', { name: '预设名称' }).fill(name)
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await expect(dialog.getByRole('status').filter({ hasText: '已保存新预设' })).toBeVisible()
  }
  const apply = async (name: string) => {
    await dialog.locator('.print-preset-panel .el-select__wrapper').click()
    await page.getByRole('option', { name, exact: true }).click()
    await expect(dialog.getByRole('status').filter({ hasText: '已应用预设' })).toBeVisible()
  }
  const width = dialog.getByRole('spinbutton', { name: '边框宽度' })
  await saveAs('标准复印')
  await dialog.locator('.el-radio-button').filter({ hasText: /^横向$/ }).click()
  await width.fill('1.2')
  await width.press('Enter')
  await saveAs('横向归档')
  await apply('标准复印')
  await expect(width).toHaveValue('0.2')
  await apply('横向归档')
  await expect(width).toHaveValue('1.2')
  await width.fill('0.5')
  await width.press('Enter')
  await dialog.getByRole('button', { name: '更新', exact: true }).click()
  await expect(dialog.getByRole('status').filter({ hasText: '已更新当前预设' })).toBeVisible()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await open()
  await expect(width).toHaveValue('0.2')
  await apply('横向归档')
  await expect(width).toHaveValue('0.5')
  await dialog.getByRole('button', { name: '删除', exact: true }).click()
  await dialog.getByRole('button', { name: '确认删除' }).click()
  await expect(dialog.getByRole('status').filter({ hasText: '已删除预设' })).toBeVisible()
  await expect(width).toHaveValue('0.5')
  await apply('标准复印')
  await expect(width).toHaveValue('0.2')
  const stored = await page.evaluate(() => JSON.parse(localStorage.getItem('MRR-ADMIN:archive-print-layouts') || '[]'))
  expect(stored.map((preset: { name: string }) => preset.name)).toEqual(['标准复印'])
})

test('打印设置折叠分隔线保持平直，输入及选择控件焦点环保留空间', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const collapse = dialog.locator('.print-advanced-settings')
  await expect(collapse).toHaveCSS('border-radius', '0px')
  await expect(collapse).toHaveCSS('overflow', 'visible')
  const header = dialog.getByRole('button', { name: '页眉与页脚', exact: true })
  await header.click()
  await dialog.getByRole('button', { name: '打印水印', exact: true }).click()
  const inputs = [
    dialog.getByRole('textbox', { name: '附加水印文字' }),
    dialog.getByRole('textbox', { name: '自定义页脚' }),
    dialog.getByRole('combobox', { name: '打印预设', exact: true }),
    dialog.getByRole('spinbutton', { name: '边框宽度' }),
  ]
  for (const input of inputs) {
    await input.evaluate(el => el.scrollIntoView({ block: 'center' }))
    await input.focus()
    await expect(input).toBeFocused()
    await expect.poll(() => input.evaluate((el) => {
      const control = el.closest('.el-input-number') || el.closest('.el-input__wrapper, .el-select__wrapper')!
      const rect = control.getBoundingClientRect()
      const clipping: string[] = []
      for (let parent = control.parentElement; parent; parent = parent.parentElement) {
        const style = getComputedStyle(parent)
        const bounds = parent.getBoundingClientRect()
        if (['hidden', 'auto', 'scroll', 'clip'].includes(style.overflowX)
          && (rect.left - 3 < bounds.left - 0.5 || rect.right + 3 > bounds.left + parent.clientWidth + 0.5)) {
          clipping.push(String(parent.className))
        }
      }
      return clipping
    })).toEqual([])
    await expect.poll(() => input.evaluate((el) => {
      const number = el.closest('.el-input-number')
      if (number) {
        const style = getComputedStyle(number)
        return style.outlineStyle === 'solid' && Number.parseFloat(style.outlineWidth) + Number.parseFloat(style.outlineOffset) >= 3
      }
      return getComputedStyle(el.closest('.el-input__wrapper, .el-select__wrapper')!).boxShadow.includes('3px')
    })).toBe(true)
  }
  await header.click()
  await expect(dialog.getByRole('textbox', { name: '自定义页脚' })).toBeHidden()
})

test('增强影像可对照原图，直接 PDF 经过实际选页规划并下载', async ({ page }, info) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.locator('.thumb-media').nth(2).click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（2）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  const save = dialog.getByRole('button', { name: '保存 PDF', exact: true })
  const frame = page.frameLocator('.print-paper-frame')
  await expect(confirm).toBeEnabled()
  const original = await frame.locator('img').first().getAttribute('src')
  await dialog.getByRole('button', { name: '影像输出效果', exact: true }).click()
  await dialog.getByRole('button', { name: '文字清晰', exact: true }).click()
  await expect(frame.locator('img').first()).toHaveAttribute('src', /^blob:/)
  await expect(confirm).toBeEnabled()
  const compare = dialog.getByRole('checkbox', { name: '对照原图（仅预览）' })
  await compare.focus()
  await compare.press('Space')
  await expect(frame.locator('img').first()).toHaveAttribute('src', original!)
  await expect(confirm).toBeDisabled()
  await expect(save).toBeDisabled()
  await compare.focus()
  await compare.press('Space')
  await expect(confirm).toBeEnabled()
  await expect(frame.locator('img').first()).toHaveAttribute('src', /^blob:/)
  const enhancedSource = await frame.locator('img').first().getAttribute('src')
  await dialog.locator('.el-radio-button').filter({ hasText: /^2 张$/ }).click()
  await expect(confirm).toBeEnabled()
  await expect(frame.locator('img').first()).toHaveAttribute('src', enhancedSource!)
  await expect(frame.locator('.print-page')).toHaveCount(1)
  await expect(save).toBeEnabled()
  const response = page.waitForResponse(r => r.url().includes('/plan/pdf/selection') && r.request().method() === 'POST')
  const downloaded = page.waitForEvent('download')
  await save.click()
  expect((await response).ok()).toBe(true)
  const download = await downloaded
  expect(download.suggestedFilename()).toBe('00800001-00800001-测试患者甲.pdf')
  await download.saveAs(info.outputPath('enhanced-layout.pdf'))
  expect(await download.failure()).toBeNull()
  await expect(save).toBeEnabled()
  await dialog.getByRole('button', { name: '页眉与页脚', exact: true }).click()
  const pageNumber = dialog.getByRole('checkbox', { name: '显示打印页码' })
  await pageNumber.focus()
  await pageNumber.press('Space')
  await expect(confirm).toBeEnabled()
  await expect(save).toBeEnabled()
  await dialog.getByRole('button', { name: '打印水印', exact: true }).click()
  await dialog.getByRole('textbox', { name: '附加水印文字' }).fill('合成测试水印')
  await expect(save).toBeEnabled()
  const decorated = page.waitForEvent('download')
  await save.click()
  await (await decorated).saveAs(info.outputPath('decorated-lossless.pdf'))
  await expect(save).toBeEnabled()
  const previewSources = await frame.locator('img').evaluateAll(images => images.map(image => image.getAttribute('src')))
  await page.evaluate(() => {
    const append = document.body.appendChild.bind(document.body)
    document.body.appendChild = ((node: Node) => {
      const result = append(node)
      if (node instanceof HTMLIFrameElement && node.style.width === '0px' && node.contentWindow) {
        node.contentWindow.print = () => {
          document.body.dataset.testEnhancedPrint = JSON.stringify(Array.from(node.contentDocument?.images || []).map(image => image.getAttribute('src')))
        }
      }
      return result
    }) as typeof document.body.appendChild
  })
  await confirm.click()
  await expect(page.locator('body')).toHaveAttribute('data-test-enhanced-print', JSON.stringify(previewSources))
  await expect(confirm).toBeEnabled()
  await page.screenshot({ path: info.outputPath('enhancement.png') })
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(page.locator('.thumb-media img').first()).toHaveAttribute('src', original!)
})

test('直接 PDF 在服务端规划拒绝时禁止下载', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const save = dialog.getByRole('button', { name: '保存 PDF', exact: true })
  await expect(save).toBeEnabled()
  let downloads = 0
  page.on('download', () => { downloads++ })
  // Only inject the failure response; the source images and session are real Mock.
  await page.route('**/api/v1/archive-exports/plan/pdf/selection', async (route) => {
    await route.fulfill({ status: 403, contentType: 'application/json', body: JSON.stringify({ code: 403, message: '测试拒绝导出' }) })
  })
  await save.click()
  await expect(save).toBeEnabled()
  expect(downloads).toBe(0)
})

test('直接 PDF 拒绝缺失客户端数量上限的规划响应', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const save = dialog.getByRole('button', { name: '保存 PDF', exact: true })
  await expect(save).toBeEnabled()
  let downloads = 0
  page.on('download', () => { downloads++ })
  await page.route('**/api/v1/archive-exports/plan/pdf/selection', route => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, data: { format: 'PDF', executionMode: 'CLIENT_PDF', selectedCount: 1, estimatedBytes: 1024, wholeArchive: false, totalCount: 14 } }),
  }))
  await save.click()
  await expect(page.getByText('本次选页不符合客户端 PDF 导出条件，请分批导出或使用原有导出功能')).toBeVisible({ timeout: 5000 })
  await expect(save).toBeEnabled()
  expect(downloads).toBe(0)
})

test('局部文字增强与Otsu模式通过同一Worker生成输出副本并可恢复原图', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  const image = page.frameLocator('.print-paper-frame').locator('img').first()
  await expect(confirm).toBeEnabled()
  const original = await image.getAttribute('src')
  await dialog.getByRole('button', { name: '影像输出效果', exact: true }).click()
  const contrast = dialog.getByRole('spinbutton', { name: '局部文字对比度' })
  await contrast.fill('65')
  await contrast.press('Tab')
  await expect(image).toHaveAttribute('src', /^blob:/)
  await expect(confirm).toBeEnabled()
  const enhanced = await image.getAttribute('src')
  await dialog.locator('.el-select__wrapper').filter({ has: page.getByRole('combobox', { name: '影像色彩模式', exact: true }) }).click()
  await page.getByRole('option', { name: 'Otsu 自动二值化' }).click()
  await expect(image).not.toHaveAttribute('src', enhanced!)
  await expect(confirm).toBeEnabled()
  const binary = await image.evaluate((el: HTMLImageElement) => {
    const canvas = document.createElement('canvas')
    canvas.width = el.naturalWidth
    canvas.height = el.naturalHeight
    const ctx = canvas.getContext('2d')!
    ctx.drawImage(el, 0, 0)
    const pixels = ctx.getImageData(0, 0, canvas.width, canvas.height).data
    let black = 0
    let white = 0
    let other = 0
    for (let i = 0; i < pixels.length; i += 4) {
      if (pixels[i] === 0 && pixels[i + 1] === 0 && pixels[i + 2] === 0) { black++ }
      else if (pixels[i] === 255 && pixels[i + 1] === 255 && pixels[i + 2] === 255) { white++ }
      else { other++ }
    }
    return { black, white, other }
  })
  expect(binary.black).toBeGreaterThan(0)
  expect(binary.white).toBeGreaterThan(0)
  expect(binary.other).toBe(0)
  await dialog.getByRole('button', { name: '原始影像', exact: true }).click()
  await expect(image).toHaveAttribute('src', original!)
  await expect(confirm).toBeEnabled()
  await expect(contrast).toHaveValue('0')
  await expect(page.locator('.thumb-media img').first()).toHaveAttribute('src', original!)
})

test('纸面背景归一化在实际Worker中输出并恢复原始影像', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  const image = page.frameLocator('.print-paper-frame').locator('img').first()
  await expect(confirm).toBeEnabled()
  const original = await image.getAttribute('src')
  await dialog.getByRole('button', { name: '影像输出效果', exact: true }).click()
  const normalize = dialog.getByRole('spinbutton', { name: '纸面背景归一化' })
  await normalize.fill('80')
  await normalize.press('Tab')
  await expect(image).toHaveAttribute('src', /^blob:/)
  await expect(confirm).toBeEnabled()
  await dialog.getByRole('button', { name: '原始影像', exact: true }).click()
  await expect(image).toHaveAttribute('src', original!)
  await expect(confirm).toBeEnabled()
  await expect(normalize).toHaveValue('0')
  await expect(page.locator('.thumb-media img').first()).toHaveAttribute('src', original!)
})

test('单页原图分析不自动更改参数，手动应用并限制多页推荐', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  await page.locator('.thumb-media').first().click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（1）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const image = page.frameLocator('.print-paper-frame').locator('img').first()
  const confirm = dialog.getByRole('button', { name: '确认打印' })
  await expect(confirm).toBeEnabled()
  const original = await image.getAttribute('src')
  await dialog.getByRole('button', { name: '影像输出效果', exact: true }).click()
  const brightness = dialog.getByRole('spinbutton', { name: '亮度', exact: true })
  await brightness.fill('10')
  await brightness.press('Tab')
  await expect(image).toHaveAttribute('src', /^blob:/)
  await expect(confirm).toBeEnabled()
  const prior = await image.getAttribute('src')
  await dialog.getByRole('button', { name: '分析原图并推荐参数' }).click()
  await expect(dialog.getByRole('status', { name: '原图分析建议' })).toBeVisible()
  await expect(brightness).toHaveValue('10')
  await expect(image).toHaveAttribute('src', prior!)
  await dialog.getByRole('button', { name: '应用建议（替换增强参数）' }).click()
  await expect(brightness).toHaveValue('0')
  await expect(confirm).toBeEnabled()
  await dialog.getByRole('button', { name: '原始影像', exact: true }).click()
  await expect(image).toHaveAttribute('src', original!)
  await expect(confirm).toBeEnabled()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await page.locator('.thumb-media').nth(1).click({ modifiers: ['Meta'] })
  await page.getByRole('button', { name: '打印选中页面（2）' }).click()
  await dialog.getByRole('button', { name: '影像输出效果', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '分析原图并推荐参数' })).toBeDisabled()
  await expect(dialog.getByRole('status', { name: '原图分析建议' })).toHaveCount(0)
})
