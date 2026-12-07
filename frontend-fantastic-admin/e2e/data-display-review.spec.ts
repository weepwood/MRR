import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 数据展示及禁用分页状态`, async ({ page }) => {
      await page.route('**/__data-display-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/data-display-review.ts"></script></html>' }))
      await page.setViewportSize({ width: 390, height: 844 })
      await page.goto(`/__data-display-review?palette=${palette}&scheme=${scheme}`)
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      const problems: string[] = []
      await page.getByRole('button', { name: '选中第二行' }).click()
      const row = page.locator('.el-table__body tr.current-row')
      await expect(row).toHaveCount(1)
      const backgrounds = await row.locator('td').evaluateAll(els => els.map(el => getComputedStyle(el).backgroundColor))
      expect(new Set(backgrounds).size).toBe(1)
      const normal = page.getByTestId('normal')
      const next = normal.locator('.btn-next')
      await next.focus()
      await page.keyboard.press('Shift')
      const focus = await next.evaluate(el => ({ width: getComputedStyle(el).outlineWidth, style: getComputedStyle(el).outlineStyle }))
      if (focus.style === 'none' || Number.parseFloat(focus.width) < 2) { problems.push(`pagination focus: ${JSON.stringify(focus)}`) }
      await next.press('Enter')
      await expect(normal.locator('.el-pager .is-active')).toHaveText('3')
      for (const id of ['disabled', 'background']) {
        const pager = page.getByTestId(id)
        const item = pager.locator('.el-pager li').filter({ hasText: /^3$/ })
        await expect(item).toHaveClass(/is-disabled/)
        await page.mouse.move(0, 0)
        const color = await item.evaluate(el => ({ bg: getComputedStyle(el).backgroundColor, fg: getComputedStyle(el).color }))
        await item.hover()
        const hover = await item.evaluate(el => ({ bg: getComputedStyle(el).backgroundColor, fg: getComputedStyle(el).color }))
        if (JSON.stringify(color) !== JSON.stringify(hover)) { problems.push(`${id} disabled pager hover: ${JSON.stringify({ color, hover })}`) }
      }
      const size = page.getByTestId('disabled').locator('.el-pagination__sizes .el-select__wrapper')
      await page.mouse.move(0, 0)
      const sizeBg = await size.evaluate(el => getComputedStyle(el).backgroundColor)
      await size.hover()
      if (await size.evaluate(el => getComputedStyle(el).backgroundColor) !== sizeBg) { problems.push('disabled size hover') }
      const tags = await page.getByTestId('tags').locator('.el-tag').evaluateAll(els => els.map(el => el.getBoundingClientRect().height))
      if (!(tags[0] < tags[1] && tags[1] < tags[2])) { problems.push(`tag sizes: ${tags.join(',')}`) }
      const error = await page.getByTestId('error-progress').locator('.el-progress-bar__inner').evaluate(el => getComputedStyle(el).backgroundColor)
      const compact = await page.getByTestId('compact-progress').locator('.el-progress-bar__inner').evaluate(el => getComputedStyle(el).backgroundColor)
      if (error !== compact) { problems.push(`compact progress status: ${error} != ${compact}`) }
      const emptyColors = await page.locator('.el-empty__description p, .app-empty-text').evaluateAll(els => els.map(el => getComputedStyle(el).color))
      expect(new Set(emptyColors).size).toBe(1)
      expect(problems, problems.join('\n')).toEqual([])
    })
  }
}
