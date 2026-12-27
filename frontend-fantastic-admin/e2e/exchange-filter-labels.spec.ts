import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { settleGeometry } from './helpers/settled-geometry'

const fields = {
  bah: ['病案号', '00114455'],
  sjh: ['上架号', '00224455'],
  type: ['病案类型', '住院病案'],
  patientId: ['患者 ID', '00334455'],
  boxNo: ['箱号', '00444455'],
  brxh: ['病人序号', '00554455'],
  folder: ['目录', 'demo01'],
  filename: ['文件名', '001.jpg'],
  afterId: ['起始 ID（不含）', '12345678'],
  btype: ['图片类型', '0'],
}
const datasets: { key: string, params: (keyof typeof fields)[], search?: string }[] = [
  { key: 'patients', params: [], search: '病案号 / 姓名 / 身份证号 / 科室' },
  { key: 'statistics', params: ['bah', 'sjh', 'type'], search: '患者、科室、设备或负责人' },
  { key: 'archives', params: ['bah', 'sjh', 'patientId', 'type'], search: '患者姓名 / 科室 / 设备 / 操作人' },
  { key: 'archive-boxes', params: ['bah', 'sjh', 'boxNo'], search: '综合关键字' },
  { key: 'scan', params: ['afterId', 'bah', 'sjh', 'brxh', 'folder', 'filename', 'btype'] },
]

for (const { key, params, search } of datasets) {
  test(`条件导出 ${key} 填值后可辨认、定位并正确提交，重置后不残留`, async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.addInitScript(() => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
        layout: { enableMobileAdaptation: true },
        app: { enableMotion: false },
      }))
    })
    await page.setViewportSize({ width: 375, height: 900 })
    await page.goto(`/data-exchange?dataset=${key}`)
    const panel = page.locator('.mrr-filter-bar:visible')
    await expect(page.locator(`#tab-${key}`)).toHaveAttribute('aria-selected', 'true')
    const expected: Record<string, string> = {}
    if (search) {
      await panel.getByRole('textbox', { name: search, exact: true }).fill('sample')
      expected.keyword = 'sample'
    }
    for (const param of params) {
      const [name, sample] = fields[param]
      const numeric = param === 'afterId' || param === 'btype'
      const input = panel.getByRole(numeric ? 'spinbutton' : 'textbox', { name, exact: true })
      await input.fill(sample)
      await input.blur()
      await expect(input).toHaveValue(sample)
      expected[param] = sample
      const label = panel.locator('label').and(panel.getByText(name, { exact: true }))
      await expect(label).toBeVisible({ timeout: 3000 })
      await expect(label).toHaveAttribute('for', /.+/)
      await expect(input).toHaveAttribute('id', (await label.getAttribute('for'))!)
      await label.click()
      await expect(input).toBeFocused()
    }
    if (search) {
      await expect(panel.locator('.mrr-filter-field--keyword .el-input__prefix [class~="i-lucide:search"]')).toBeVisible({ timeout: 3000 })
    }
    for (const width of [320, 340, 375, 390, 430, 540, 620, 1100, 1440]) {
      await page.setViewportSize({ width, height: 900 })
      await expect(page.locator('body')).toHaveAttribute('data-mode', width < 1024 ? 'mobile' : 'pc')
      await settleGeometry(panel)
      const displayed = await panel.evaluate(el => [...el.querySelectorAll<HTMLInputElement>('input')]
        .filter(field => field.value && field.clientWidth > 0 && field.scrollWidth <= field.clientWidth + 1)
        .map(field => field.value)
        .sort())
      expect(displayed, `${width}px 的合成筛选值要完整显示`).toEqual(Object.values(expected).sort())
    }
    async function submit() {
      const [request, download] = await Promise.all([
        page.waitForRequest(req => new URL(req.url()).pathname.endsWith(`/api/v1/data-exchange/${key}/export/csv`)),
        page.waitForEvent('download'),
        panel.getByRole('button', { name: '导出 CSV', exact: true }).click(),
      ])
      expect(await download.failure()).toBeNull()
      return Object.fromEntries(new URL(request.url()).searchParams)
    }
    expect(await submit()).toEqual(expected)
    await panel.getByRole('button', { name: '重置', exact: true }).click()
    await expect.poll(() => panel.evaluate(el => [...el.querySelectorAll<HTMLInputElement>('input')].every(input => !input.value))).toBe(true)
    expect(await submit()).toEqual({})
  })
}
