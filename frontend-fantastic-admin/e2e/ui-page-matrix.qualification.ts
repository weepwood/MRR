import { writeFile } from 'node:fs/promises'
import path from 'node:path'
import process from 'node:process'
import { expect, test } from '@playwright/test'
import { checkFilters, filterPages, openScenario } from './helpers/ui-matrix-scenarios'
import { selectCases, uiPages } from './helpers/ui-page-catalog'
import { checkLayout, checkPageIdentity, prepareVisualPage } from './helpers/ui-page-review'

const filters = process.env.MRR_UI_MATRIX_SCOPE === 'filters'
const pages = selectCases(filters ? filterPages : uiPages, process.env.MRR_UI_MATRIX_ROUTES)
const palettes = selectCases([{ key: 'mrr' }, { key: 'gr8r' }], process.env.MRR_UI_MATRIX_PALETTES ?? 'mrr')
const widths = filters ? [1920, 1440, 375, 320] : [1440, 1100, 760, 390, 375, 320]
const roles = new Set(['button', 'link', 'textbox', 'searchbox', 'combobox', 'tab', 'checkbox', 'switch', 'radio', 'spinbutton', 'listbox', 'dialog', 'slider'])

for (const item of pages) {
  test.describe(item.key, () => {
    if (item.anonymous) { test.use({ storageState: { cookies: [], origins: [] } }) }
    for (const { key: palette } of palettes) {
      for (const theme of ['light', 'dark']) {
        test(`${palette} ${theme} · ${item.heading}`, async ({ page }) => {
          const style = theme === 'dark' ? 'plain' : 'card'
          const errors = await prepareVisualPage(page, theme, palette, style)
          const rows: object[] = []
          const route = item.key
          const name = `${palette}-${theme}-${route}`
          const client = await page.context().newCDPSession(page)
          try {
            await page.setViewportSize({ width: widths[0], height: 900 })
            await openScenario(page, item, filters)
            await checkPageIdentity(page, item)
            for (const width of widths) {
              const layout = await checkLayout(page, width, theme, palette, style)
              await checkPageIdentity(page, item)
              const filename = path.join(process.env.MRR_UI_MATRIX_EVIDENCE!, `${palette === 'mrr' ? '' : 'gr8r-'}${theme}-${width}-${route}`)
              const measurements = filters ? await checkFilters(page, filename) : undefined
              if (!filters) {
                await page.screenshot({ path: `${filename}.png`, animations: 'disabled' })
              }
              // 从实际无障碍树检查名称。记录角色，不记录控件内容、接口值或当前 URL。
              const { nodes } = await client.send('Accessibility.getFullAXTree')
              const unnamed = nodes.filter(node => !node.ignored && roles.has(node.role?.value) && !node.name?.value?.trim())
                .map(node => node.role?.value)
              rows.push({ route, title: item.heading, theme, palette, width, ...layout, measurements, unnamed })
              expect.soft(unnamed, `${name} ${width}px`).toEqual([])
            }
            expect(errors).toEqual([])
          }
          catch (error) {
            rows.push({ route, theme, palette, error: '场景未完成', completedWidths: rows.length })
            throw error
          }
          finally {
            await client.detach()
            await writeFile(path.join(process.env.MRR_UI_MATRIX_ROWS!, `${name}.json`), JSON.stringify(rows))
          }
        })
      }
    }
  })
}
