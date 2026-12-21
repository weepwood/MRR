import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('合成统计明细姓名、科室、患者ID查询与CSV一致', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.goto('/statistics-detail')
  const cards = page.locator('.archive-folder-card')
  await expect(cards.first().locator('.folder-name')).toHaveText('演示患者甲')
  const filter = page.getByRole('textbox', { name: '综合筛选' })
  for (const [keyword, expected] of [['320001', '演示患者甲'], ['演示患者乙', '演示患者乙'], ['心内科', '心内科']]) {
    await filter.fill(keyword)
    const response = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/api/v1/statistics') && new URL(r.url()).searchParams.get('keyword') === keyword)
    await filter.press('Enter')
    const result = await (await response).json()
    expect(result.data.total).toBeGreaterThan(0)
    await expect(cards.first()).toContainText(expected)
    await expect(cards.first().locator('.folder-name')).not.toHaveText('姓名未提供')
  }
  const data = await page.evaluate(async () => {
    const base = '/proxy/api/v1/statistics'
    const rows = await (await fetch(`${base}?keyword=320001&page=1&size=20`)).json()
    const csv = await (await fetch(`${base}/export/csv?keyword=320001`)).text()
    return { rows: rows.data.list, csv }
  })
  expect(data.rows).toHaveLength(2)
  expect(data.rows[0]).toMatchObject({ patientName: '演示患者甲', patientId: '320001', inpatientDepartment: '心内科' })
  expect(data.csv).toContain('病人姓名,病人ID,住院科室,出院日期')
  expect(data.csv).toContain('演示患者甲,320001,心内科,')
})

test('病案号汇总分页兼容旧列表并拒绝残缺参数', async ({ request }) => {
  const url = '/proxy/api/v1/statistics/bah-summary'
  const all = (await (await request.get(url)).json()).data
  expect(all.length).toBeGreaterThan(1)
  const second = (await (await request.get(`${url}?page=2&size=1`)).json()).data
  expect(second).toEqual(all.slice(1, 2))
  const invalid = await (await request.get(`${url}?page=2`)).json()
  expect(invalid.code).toBe(400)
  expect(invalid.data).toBeUndefined()
})
