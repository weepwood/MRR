import { expect, test } from '@playwright/test'
import { workspacePages } from './helpers/ui-page-catalog'
import { checkLayout, checkPageIdentity, prepareVisualPage } from './helpers/ui-page-review'

for (const theme of ['light', 'dark'] as const) {
  for (const item of workspacePages) {
    test(`${theme} ${item.path} · ${item.heading}`, async ({ page }) => {
      const errors = await prepareVisualPage(page, theme)
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto(item.path)
      await checkPageIdentity(page, item)
      for (const width of [1440, 390]) {
        await checkLayout(page, width, theme)
        await checkPageIdentity(page, item)
        await page.screenshot({ path: test.info().outputPath(`${width}.png`) })
      }
      expect(errors).toEqual([])
    })
  }
}
