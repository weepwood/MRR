import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { firstBah, holdRequest, nextBah, prepareReader } from './helpers/reader-sample'
import { revealReaderToolbar } from './helpers/reading-settings'

const next = (page: Page) => page.getByRole('button', { name: '查下一份', exact: true })
const modal = (page: Page) => page.getByRole('dialog', { name: '查下一份' })
const input = '[name=archive-bah]'
const idCard = '[name=archive-id-card]'
const wall = (page: Page) => page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' })))

test('侧栏换档定位并全选病案号，未提交不打断当前阅读', async ({ page }) => {
  const queries = await prepareReader(page)
  await page.goto(`/archive?bah=${firstBah}&page=3`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await page.locator('.thumb-check').nth(0).click()
  await next(page).click()
  const bah = page.locator(input)
  await expect(bah).toBeFocused()
  expect(await bah.evaluate((el: HTMLInputElement) => el.value.slice(el.selectionStart!, el.selectionEnd!))).toBe(firstBah)
  await expect(page.locator('.archive-image-position')).toHaveText('3 / 6 张')
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  await page.keyboard.insertText(nextBah)
  await expect(bah).toHaveValue(nextBah)
  await expect(page.locator('.archive-selection-count')).toHaveText('已选 1 张')
  expect(queries).toHaveLength(1)
  await bah.press('Enter')
  await expect(page.locator('.patient-field--record-number .field-value')).toHaveText(nextBah)
  await expect(page.locator('.archive-selection-count')).toHaveText('已选 0 张')
  expect(queries.map(q => Number(q.get('bah')))).toEqual([9401, 9402])
})

test('全景核对期间只定位，完成后不补选，重新操作才可选页', async ({ page }) => {
  const gate = holdRequest()
  await prepareReader(page, { slowPatient: gate.ready })
  await wall(page)
  try {
    await page.goto(`/archive?bah=${firstBah}`)
    const card = page.locator('.archive-wall-card').nth(1)
    const image = card.locator('.archive-wall-image-stage')
    await expect(page.locator('.archive-lookup-notice')).toContainText('正在核对病案')
    await expect(card).toHaveAccessibleName(/空格查看大图/)
    await expect(card).not.toHaveAccessibleName(/Ctrl|Command|Shift/)
    await expect(card.locator('.archive-wall-check')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '全选当前类型' })).toBeDisabled()
    await image.click({ modifiers: ['Control'] })
    await expect(card).toHaveAttribute('aria-current', 'true')
    await page.keyboard.press('Enter')
    await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 0 张')
    gate.release()
    await expect(card).toHaveAttribute('aria-pressed', 'false')
    await expect(card).toHaveAccessibleName(/Ctrl 或 Command 点选，Shift 范围选中/)
    await expect(page).toHaveURL(/page=2/)
    await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 0 张')
    await image.click({ modifiers: ['Control'] })
    await expect(card).toHaveAttribute('aria-pressed', 'true')
    await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 1 张')
  }
  finally {
    gate.release()
  }
})

test('全景换档只在提交有效条件时切换，Esc 恢复原图和选择，嵌入入口保持', async ({ page }) => {
  const queries = await prepareReader(page)
  await wall(page)
  await page.goto(`/archive/embed?bah=${firstBah}`)
  await expect(page.locator('.archive-download-all')).toBeEnabled()
  const current = page.locator('.archive-wall-card').nth(2)
  await current.locator('.archive-wall-image-stage').click({ modifiers: ['Control'] })
  await expect(current).toHaveAttribute('aria-current', 'true')
  const before = page.url()
  await next(page).click()
  const dialog = modal(page)
  const bah = dialog.locator(input)
  await expect(bah).toBeFocused()
  await bah.fill('10000000')
  await bah.press('Enter')
  await expect(dialog.getByRole('alert')).toContainText('必须输入上架号')
  await dialog.locator(idCard).fill('12')
  await dialog.locator(idCard).press('Enter')
  await expect(dialog.getByRole('alert')).toContainText('身份证')
  expect(queries).toHaveLength(1)
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  await expect(page.locator('.archive-wall')).toBeFocused()
  await expect(current).toHaveAttribute('aria-current', 'true')
  await expect(current).toHaveAttribute('aria-pressed', 'true')
  expect(page.url()).toBe(before)
  await next(page).click()
  await expect(bah).toBeFocused()
  await expect(bah).toHaveValue('')
  await expect(dialog.locator(idCard)).toHaveValue('')
  await bah.fill(firstBah)
  await bah.press('Enter')
  await expect(dialog).toHaveCount(0)
  expect(queries).toHaveLength(1)
  await expect(current).toHaveAttribute('aria-pressed', 'true')
  await next(page).click()
  await bah.fill(nextBah)
  await bah.press('Enter')
  await expect(page.locator('.archive-wall-summary')).toContainText(nextBah)
  await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 0 张')
  await expect(page.locator('.archive-wall-card').first()).toHaveAttribute('aria-current', 'true')
  expect(new URL(page.url()).pathname).toBe('/archive/embed')
  expect(queries.map(q => Number(q.get('bah')))).toEqual([9401, 9402])
})

test('全景最近查询只复用当前会话的成功记录，点击时不携带身份证草稿', async ({ page }) => {
  const queries = await prepareReader(page)
  // 全景换档加载期间会重新挂载标准检索头，服务端重读应能看到已保存的记录。
  // 两条记录都在保留期内，避免失败项因过期或历史尚未加载而误通过。
  const searchedAt = new Date(Date.now() - 60_000).toISOString()
  const records: Record<string, unknown>[] = [
    { id: 1, bah: '00009400', sjh: '', success: false, imageCount: 0, searchedAt },
    { id: 2, bah: '00009399', sjh: '', success: true, imageCount: 2, searchedAt },
  ]
  let reads = 0
  await page.route('**/api/v1/archive-search-history**', (route) => {
    if (route.request().method() === 'GET') {
      reads++
      return route.fulfill({ json: { code: 200, data: records } })
    }
    const item = { id: records.length + 1, ...route.request().postDataJSON() }
    records.unshift(item)
    return route.fulfill({ json: { code: 200, data: item } })
  })
  await wall(page)
  await page.goto(`/archive?bah=${firstBah}`)
  await next(page).click()
  await modal(page).locator(input).fill(nextBah)
  await modal(page).getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.locator('.archive-wall-summary')).toContainText(nextBah)
  const before = reads
  await next(page).click()
  await expect(modal(page).getByRole('button', { name: /打开病案号 00009399/ })).toBeVisible()
  await expect(modal(page).getByRole('button', { name: /打开病案号 00009400/ })).toHaveCount(0)
  expect(reads).toBe(before)
  await modal(page).locator(idCard).fill('000000200001010001')
  await modal(page).getByRole('button', { name: new RegExp(`打开病案号 ${firstBah}`) }).click()
  await expect(page.locator('.archive-wall-summary')).toContainText(firstBah)
  expect(queries.map(q => Number(q.get('bah')))).toEqual([9401, 9402, 9401])
  expect(page.url()).not.toContain('00000020000101')
})

test('全景按身份证切换后仍可核对本次关联住院，关闭弹窗不保存明文', async ({ page }) => {
  await wall(page)
  await page.goto('/archive?bah=00800003')
  await next(page).click()
  const dialog = modal(page)
  await dialog.locator(idCard).fill('000000200001010001')
  await dialog.locator(idCard).press('Enter')
  await expect(dialog).toHaveCount(0)
  await expect.poll(() => new URL(page.url()).searchParams.has('id')).toBe(true)
  expect(page.url()).not.toContain('00000020000101')
  await next(page).click()
  await expect(dialog.locator(idCard)).toHaveValue('')
  await expect(dialog.locator('.case-item[aria-current=true]')).toHaveCount(1)
  await expect(dialog.locator('.case-item').nth(1)).toBeEnabled()
  const previous = new URL(page.url()).searchParams.get('bah')
  await dialog.locator('.case-item').nth(1).click()
  await expect(dialog).toHaveCount(0)
  await expect.poll(() => new URL(page.url()).searchParams.get('bah')).not.toBe(previous)
  await next(page).click()
  await expect(dialog.locator('.case-item').nth(1)).toHaveAttribute('aria-current', 'true')
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  await page.locator('.archive-wall-image-stage').first().click({ modifiers: ['Control'] })
  await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 1 张')
  let reloads = 0
  page.on('request', (request) => { if (request.url().includes('/img/search?')) { reloads++ } })
  await next(page).click()
  await dialog.locator('.case-item[aria-current=true]').click()
  await expect(dialog).toHaveCount(0)
  await expect(page.locator('.archive-wall-selected-count')).toHaveText('已选 1 张')
  expect(reloads).toBe(0)
  await expect(page.locator('.archive-wall')).toBeFocused()
})

for (const useWall of [true, false]) {
  test(`外调有影像时保持原有范围，不开放换档、历史和打印 ${useWall ? '全景' : '单页'}`, async ({ page }) => {
    // 外调不沿用内部人员的布局，即使这台工作站已保存了相反的偏好。
    await page.addInitScript((useWall) => {
      const key = 'MRR-ADMIN:archive-local-preferences'
      localStorage.setItem(key, JSON.stringify({ archiveLayoutMode: useWall ? 'standard' : 'wall' }))
      if (useWall) {
        localStorage.setItem(`${key}:external`, JSON.stringify({ archiveLayoutMode: 'wall' }))
      }
    }, useWall)
    const queries = await prepareReader(page)
    await page.route('**/api/v1/external/archive/context**', route => route.fulfill({ json: {
      code: 200,
      data: { clientId: 'example', externalUserId: 'sample', allowDownload: false, expiresIn: 60, cases: [{ bah: firstBah }] },
    } }))
    await page.route('**/api/v1/external/archive/images**', route => route.fulfill({ json: {
      code: 200,
      data: [{ bah: firstBah, sjh: '', id: 9100, filename: 'sample-0.svg', btype: 3, pages: 1, img_url: `/reader-sample/${firstBah}-0.svg` }],
    } }))
    await page.goto(`/archive?external=ticket&bah=${firstBah}`)
    await expect(page.locator(useWall ? '.archive-wall-card' : '.preview-image.is-loaded')).toBeVisible()
    if (useWall) {
      await expect(page.locator('.archive-wall-card')).not.toHaveAccessibleName(/Ctrl|Command|Shift/)
    }
    else {
      await revealReaderToolbar(page)
      await page.locator('.mrr-inline-toolbar').getByRole('button', { name: '更多工具', exact: true }).click()
    }
    await expect(next(page)).toHaveCount(0)
    await expect(page.getByRole('button', { name: /最近查询|打印本页|打印选中页面/ })).toHaveCount(0)
    await expect(page.locator(input)).toHaveCount(0)
    expect(queries).toHaveLength(0)
  })
}
