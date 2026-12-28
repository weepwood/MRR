import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, prepareReader } from './helpers/reader-sample'

async function selectTwoCategories(page: Page) {
  await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  const cards = page.locator('.thumb-item')
  for (const index of [5, 0]) {
    await cards.nth(index).locator('.thumb-media').click({ modifiers: ['Control'] })
  }
  await page.locator('button.type-tab:enabled').nth(1).click()
  await expect(cards).toHaveCount(3)
}

test('筛选外选页可以定位和单独移除，清单保持原档顺序', async ({ page }) => {
  await selectTwoCategories(page)
  const actions = page.locator('.archive-bottom-actions')
  await expect(page.locator('.type-tabs input').first()).toHaveJSProperty('indeterminate', true)
  await expect(actions).not.toContainText('另含其他分类')
  const open = page.getByRole('button', { name: '查看已选 2 张影像' })
  await open.click()
  const list = page.getByRole('dialog', { name: '已选影像' })
  const jumps = list.getByRole('button', { name: /定位原档第/ })
  await expect(jumps).toHaveCount(2)
  await expect(jumps.first()).toHaveAccessibleName('定位原档第 1 张')
  await expect(jumps.last()).toHaveAccessibleName('定位原档第 6 张')
  await expect(jumps.last()).toHaveAccessibleDescription(/其他分类/)
  await jumps.first().click()
  await expect(list).toBeHidden()
  await expect(page.locator('.thumb-item')).toHaveCount(3)
  await open.click()
  await jumps.last().click()
  await expect(page.locator('.archive-image-position')).toHaveText('6 / 6 张')
  await expect(page.locator('.thumb-item.active .thumb-check')).toHaveAttribute('aria-checked', 'true')
  await open.click()
  // 两张影像的原始页码相同，只有刚刚定位的那张可以标为当前。
  await expect(list.locator('button[aria-current="true"]')).toHaveAccessibleName('定位原档第 6 张')
  await jumps.first().hover()
  const separation = await list.getByRole('listitem').evaluateAll(([first, current]) =>
    current.getBoundingClientRect().top - first.getBoundingClientRect().bottom)
  expect(separation, '悬停行和当前行之间应有留白').toBeGreaterThan(0)
  const remove = list.getByRole('button', { name: '取消勾选原档第 1 张' })
  await expect(remove).toHaveText('')
  await expect(remove.locator('svg')).toBeVisible()
  await remove.hover()
  await expect(page.getByRole('tooltip', { name: '取消勾选', exact: true })).toBeVisible()
  await remove.click()
  await expect(jumps).toHaveCount(1)
  await expect(list.getByRole('button', { name: '取消勾选原档第 6 张' })).toBeFocused()
  await expect(jumps.first()).toHaveAttribute('aria-current', 'true')
  await page.keyboard.press('Escape')
  await expect(list).toBeHidden()
  await expect(actions).toContainText('已选 1 张')
  await page.locator('.preview-panel').press('Control+z')
  await expect(open).toBeEnabled()
})

test('四位数选页量切换分类后保留总数和打印限制，紧凑操作栏不裁切', async ({ page }) => {
  await prepareReader(page, { count: 1000 })
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.type-tabs .el-checkbox').first().click()
  // 切到三张的小分类，避免窄屏布局挂载整份目录。
  await page.locator('button.type-tab:enabled').nth(1).click()
  await expect(page.locator('.thumb-item')).toHaveCount(3)
  const actions = page.locator('.archive-bottom-actions')
  await expect(actions.locator('.archive-selection-notice')).toHaveText('每次最多打印 50 张')
  const group = actions.locator('.archive-selection-actions')
  for (const count of [1000, 999]) {
    if (count === 999) { await page.locator('.thumb-check').first().click() }
    await expect(group.locator('.archive-selection-count')).toHaveText(`已选 ${count} 张`)
    for (const width of [1366, 320]) {
      await page.setViewportSize({ width, height: 768 })
      await expect.poll(() => group.evaluate((el) => {
        const controls = [...el.querySelectorAll('button')]
        return controls.length === 4 && [el, ...controls, ...el.querySelectorAll('button > span')]
          .every(node => node.scrollWidth <= node.clientWidth + 1)
      })).toBe(true)
    }
  }
})

test('重复原始页值使用选图序号消歧，排序与移除仅修改打印副本', async ({ page }) => {
  await selectTwoCategories(page)
  await page.getByRole('button', { name: '打印选中页面（2）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  const labels = dialog.locator('.print-thumbnail b')
  await expect(labels).toHaveText(['选图 1 · P1', '选图 2 · P1'])
  await dialog.locator('.print-drag').first().press('Alt+ArrowDown')
  await expect(labels).toHaveText(['选图 2 · P1', '选图 1 · P1'])
  await expect(dialog.locator('.print-thumbnail img').first()).toHaveAttribute('src', /9401-5\.svg/)
  await dialog.getByRole('button', { name: '移除原始影像 选图 1 · P1' }).click()
  await expect(labels).toHaveText(['选图 2 · P1'])
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.locator('.archive-selection-count')).toContainText('已选 2 张')
})

test('51 张提前提示但仍可查看分批说明，减到 50 张可打开预览', async ({ page }) => {
  await prepareReader(page, { count: 51 })
  await page.goto(`/archive?bah=${firstBah}`)
  const all = page.locator('.type-tabs .el-checkbox').first()
  const input = all.locator('input')
  await expect(input).toBeEnabled()
  await expect(input).not.toBeChecked()
  await expect(input).toHaveJSProperty('indeterminate', false)
  await all.click()
  await expect(input).toBeChecked()
  await expect(input).toHaveJSProperty('indeterminate', false)
  await expect(page.locator('.archive-bottom-actions')).toContainText('每次最多打印 50 张')
  await page.getByRole('button', { name: '打印选中页面（51）' }).click()
  await expect(page.getByText(/超出上限请分批打印/)).toBeVisible()
  await expect(page.locator('.print-studio')).toHaveCount(0)
  await page.locator('.thumb-check').first().click()
  await expect(input).not.toBeChecked()
  await expect(input).toHaveJSProperty('indeterminate', true)
  await expect(page.locator('.archive-bottom-actions')).not.toContainText('每次最多打印')
  await page.getByRole('button', { name: '打印选中页面（50）' }).click()
  await expect(page.locator('.print-thumbnail-row')).toHaveCount(50)
  await expect(page.getByRole('button', { name: '确认打印' })).toBeEnabled()
  await expect(page.getByRole('button', { name: '保存排版 PDF' })).toBeDisabled()
})

test('21 张可打印但需分批保存排版 PDF，移除一张后可直接导出', async ({ page }) => {
  await prepareReader(page, { count: 21 })
  await page.goto(`/archive?bah=${firstBah}`)
  await page.locator('.type-tabs .el-checkbox').first().click()
  await page.getByRole('button', { name: '打印选中页面（21）' }).click()
  const dialog = page.getByRole('dialog', { name: '打印预览' })
  await expect(dialog.getByRole('button', { name: '确认打印' })).toBeEnabled()
  await expect(dialog).toContainText('排版 PDF 每次最多 20 张')
  const save = dialog.getByRole('button', { name: '保存排版 PDF', exact: true })
  await expect(save).toBeDisabled()
  await dialog.getByRole('button', { name: '移除原始影像 选图 2 · P1', exact: true }).click()
  await expect(save).toBeEnabled()
  await expect(dialog.locator('.print-thumbnail-row')).toHaveCount(20)
  await expect(dialog.locator('.print-thumbnail b').last()).toHaveText('选图 21 · P1')
})

test('全景清单分页，末页移除后不改变其余选页或原图定位', async ({ page }) => {
  await prepareReader(page, { count: 21 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' })))
  await page.goto(`/archive?bah=${firstBah}`)
  await page.getByRole('button', { name: '全选当前类型' }).click()
  await page.getByRole('button', { name: '查看已选 21 张影像' }).click()
  const list = page.getByRole('dialog', { name: '已选影像' })
  const jumps = list.getByRole('button', { name: /定位原档第/ })
  await expect(jumps).toHaveCount(20)
  await list.locator('.el-pagination .btn-next').click()
  await expect(jumps).toHaveCount(1)
  await list.getByRole('button', { name: '取消勾选原档第 21 张' }).click()
  await expect(jumps).toHaveCount(20)
  await jumps.last().click()
  await expect(page.locator('.archive-wall-card').nth(19)).toHaveAttribute('aria-current', 'true')
  await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 20 张')
})
