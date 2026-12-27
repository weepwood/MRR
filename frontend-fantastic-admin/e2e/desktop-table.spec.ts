import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.beforeEach(async ({ page }) => {
  await isolateLocalVisualSettings(page)
})

async function expectTableFits(page: Page) {
  const panel = page.locator('.mrr-data-table-panel__content:visible')
  const body = panel.locator('.el-table__body-wrapper .el-scrollbar__wrap')
  const footer = page.locator('.mrr-data-table-panel__pagination:visible')
  await expect(footer).toBeInViewport({ ratio: 0.99 })
  await expect.poll(() => body.evaluate((el) => {
    const box = el.getBoundingClientRect()
    return box.height > 210 && box.bottom < innerHeight && el.scrollHeight > el.clientHeight
      && document.documentElement.scrollHeight <= innerHeight + 1 && document.documentElement.scrollWidth <= innerWidth + 1
  })).toBe(true)
  await expect(body).toHaveAttribute('tabindex', '0')
  return body
}

test('病案数据可用键盘滚到末行，表头和分页留在原位，翻页回到首行', async ({ page }) => {
  await page.setViewportSize({ width: 1920, height: 1080 })
  await page.goto('/statistics-archives')
  const rows = page.locator('.el-table__body tr.el-table__row')
  await expect(rows.first()).toBeVisible()
  const body = await expectTableFits(page)
  const header = page.locator('.el-table__header-wrapper')
  const top = await header.evaluate(el => el.getBoundingClientRect().top)
  await body.press('End')
  await expect(rows.last()).toBeInViewport({ ratio: 0.98 })
  expect(await header.evaluate(el => el.getBoundingClientRect().top)).toBeCloseTo(top, 0)
  expect(await page.evaluate(() => scrollY)).toBe(0)
  await page.locator('.el-pagination__sizes .el-select').click()
  await page.getByRole('option', { name: /^20\s*条/ }).click()
  await expect(rows).toHaveCount(20)
  await expect(rows.first()).toBeInViewport()
  await body.press('End')
  await expect(rows.last()).toBeInViewport()
  await page.locator('.el-pagination .btn-next').click()
  await expect(rows.first().locator('td').first()).toHaveText('21')
  await expect(rows.first()).toBeInViewport()
  await expect.poll(() => body.evaluate(el => el.scrollTop)).toBe(0)

  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(() => body.evaluate(el => el.scrollHeight - el.clientHeight)).toBeLessThanOrEqual(1)
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollHeight > innerHeight)).toBe(true)
  await page.setViewportSize({ width: 1440, height: 900 })
  await expectTableFits(page)
})

test('扫描页展开筛选会让出表格高度，草稿、已选行与短窗口滚动保留', async ({ page }) => {
  await page.setViewportSize({ width: 1920, height: 1080 })
  await page.goto('/records')
  const body = await expectTableFits(page)
  const height = await body.evaluate(el => el.clientHeight)
  const selected = page.locator('.records-batch-actions__count')
  await body.locator('tbody tr').first().locator('.el-checkbox').click()
  await expect(selected).toHaveText('已选 1 条')
  const advanced = page.getByRole('button', { name: /高级筛选/ })
  await advanced.click()
  const input = page.locator('#records-brxh')
  await input.fill('synthetic-draft')
  await expect.poll(() => body.evaluate(el => el.clientHeight)).toBeLessThan(height - 24)
  await expectTableFits(page)
  await page.setViewportSize({ width: 1920, height: 630 })
  await expect.poll(() => body.evaluate(el => el.scrollHeight - el.clientHeight)).toBeLessThanOrEqual(1)
  await expect(page.locator('.mrr-data-table-panel__pagination')).not.toBeInViewport()
  await page.setViewportSize({ width: 1920, height: 1080 })
  await expectTableFits(page)
  await expect(input).toHaveValue('synthetic-draft')
  await expect(selected).toHaveText('已选 1 条')
  const dirtyHeight = await body.evaluate(el => el.clientHeight)
  await advanced.click()
  await expect(input).toBeHidden()
  const pending = page.getByText(/筛选条件已修改/)
  await expect(pending).toBeVisible()
  await expect.poll(() => body.evaluate(el => el.clientHeight)).toBeGreaterThan(dirtyHeight + 24)
  await expectTableFits(page)
  await advanced.click()
  await input.clear()
  await advanced.click()
  await expect(pending).toBeHidden()
  await expect.poll(() => body.evaluate(el => el.clientHeight)).toBe(height)
})

for (const route of ['patients', 'users']) {
  test(`${route} 列表在常用桌面宽度保留分页，放大视口时不拉高短表`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/${route}`)
    const body = await expectTableFits(page)
    if (route === 'patients') {
      await body.press('ArrowRight')
      await expect.poll(() => body.evaluate(el => el.scrollLeft)).toBeGreaterThan(0)
    }
    await page.setViewportSize({ width: 1366, height: 768 })
    await expectTableFits(page)
    await expect.poll(() => body.evaluate(el => el.clientHeight)).toBeGreaterThanOrEqual(229)
    await page.setViewportSize({ width: 1920, height: 1080 })
    await expectTableFits(page)
    await expect.poll(() => body.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    await page.setViewportSize({ width: 2560, height: 1600 })
    await expect.poll(() => body.evaluate(el => el.scrollHeight - el.clientHeight)).toBeLessThanOrEqual(1)
    await expect(body).not.toHaveAttribute('tabindex', '0')
    await expect(page.locator('.mrr-data-table-panel__pagination')).toBeInViewport({ ratio: 1 })
    await expect.poll(() => body.evaluate(el => innerHeight - el.getBoundingClientRect().bottom)).toBeGreaterThan(180)
  })
}

for (const route of ['logs', 'runtime-errors', 'archive-boxes']) {
  test(`${route} 宽屏滚到末行，切换视图回到开头，静默刷新不打断阅读`, async ({ page }) => {
    if (route !== 'archive-boxes') { await page.clock.install() }
    await page.setViewportSize({ width: 1920, height: 1080 })
    await page.goto(`/${route}`)
    const body = await expectTableFits(page)
    await body.press('End')
    await expect.poll(() => body.evaluate(el => el.scrollHeight - el.scrollTop - el.clientHeight)).toBeLessThanOrEqual(1)
    await expect(page.locator('.mrr-data-table-panel__pagination')).toBeInViewport({ ratio: 1 })
    if (route !== 'archive-boxes') {
      const endpoint = route === 'logs' ? '/api/v1/logs/search' : '/api/v1/system-errors'
      const refreshed = page.waitForResponse(response => new URL(response.url()).pathname.endsWith(endpoint))
      const offset = await body.evaluate(el => el.scrollTop)
      await page.clock.fastForward(30_100)
      const response = await refreshed
      expect(response.ok()).toBe(true)
      await response.finished()
      await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
      expect(await body.evaluate(el => el.scrollTop)).toBe(offset)
      await expect(body).toBeFocused()
    }
    else {
      await page.getByText('箱号视图', { exact: true }).click()
      await expect(page.getByRole('columnheader', { name: '箱号', exact: true })).toBeVisible()
      await expect(body.locator('tbody tr').first()).toBeInViewport()
      await page.getByRole('radiogroup', { name: '装箱查看方式' }).getByText('装箱明细', { exact: true }).click()
      await expectTableFits(page)
      await expect.poll(() => body.evaluate(el => el.scrollTop)).toBe(0)
    }
  })
}

test('数据表浏览在 2K 宽屏滚到末行后游标翻页回到首行', async ({ page }) => {
  await page.setViewportSize({ width: 2560, height: 1440 })
  await page.goto('/database-browse')
  await page.getByRole('combobox').click()
  await page.getByRole('option').filter({ hasText: '影像记录（合成）' }).click()
  const body = await expectTableFits(page)
  const sequence = body.locator('td.mrr-table-sequence .cell')
  await body.press('End')
  await expect(sequence.last()).toBeInViewport()
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(sequence.first()).toHaveText('51')
  await expect(sequence.first()).toBeInViewport()
  await expect.poll(() => body.evaluate(el => el.scrollTop)).toBe(0)
})

test('不刷新页面切换标签栏时，表格同步让出高度并保留当前行', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
    app: { enableMotion: false },
    tabbar: { enable: false },
    toolbar: { enable: true },
  })))
  await page.setViewportSize({ width: 1920, height: 1080 })
  await page.goto('/statistics-archives')
  const body = await expectTableFits(page)
  const height = await body.evaluate(el => el.clientHeight)
  await body.evaluate((el) => { el.scrollTop = 320 })
  await page.getByRole('button', { name: '打开应用外观设置' }).click()
  const drawer = page.getByRole('dialog', { name: '应用外观设置' })
  await drawer.getByRole('tab', { name: '工作区组件' }).click()
  const toggle = drawer.getByRole('switch', { name: '启用标签栏', exact: true })
  await expect(toggle).not.toBeChecked()
  await toggle.press('Space')
  await expect(toggle).toBeChecked()
  await page.keyboard.press('Escape')
  await expect(drawer).toBeHidden()
  await expect.poll(() => body.evaluate(el => el.clientHeight)).toBeLessThan(height - 20)
  await expectTableFits(page)
  await expect.poll(() => body.evaluate(el => el.scrollTop)).toBe(320)
})
