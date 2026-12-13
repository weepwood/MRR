import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 数据展示及禁用分页状态`, async ({ page }, info) => {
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
      // Loading and result share geometry in both panel appearances.
      for (const width of [1440, 700, 390]) {
        await page.setViewportSize({ width, height: 900 })
        const layout = page.getByTestId('state-layout')
        await expect(layout).toHaveCSS('row-gap', width <= 760 ? '16px' : '20px')
        const header = layout.locator('.mrr-page-header')
        await expect.poll(() => header.evaluate((el) => {
          const a = el.querySelector('.mrr-page-header__icon')!.getBoundingClientRect()
          const b = el.querySelector('h1')!.getBoundingClientRect()
          return Math.abs(a.top + a.height / 2 - b.top - b.height / 2)
        })).toBeLessThanOrEqual(1)
        for (const appearance of ['default', 'quiet']) {
          const panel = page.getByTestId(`state-${appearance}`)
          const skeleton = panel.locator('.skeleton-table')
          await expect(skeleton).toBeVisible()
          const metrics = await panel.evaluate((el) => {
            const head = el.querySelector('.skeleton-head')!
            const row = el.querySelector('.skeleton-row')!
            const table = el.querySelector('.el-table')!
            const th = table.querySelector('th')!
            const td = table.querySelector('td')!
            return {
              headerDelta: Math.abs(head.getBoundingClientRect().height - th.getBoundingClientRect().height),
              rowDelta: Math.abs(row.getBoundingClientRect().height - td.getBoundingClientRect().height),
              radiusEqual: getComputedStyle(el.querySelector('.skeleton-table')!).borderRadius === getComputedStyle(table).borderRadius,
              overflow: el.scrollWidth - el.clientWidth,
            }
          })
          expect(metrics.headerDelta, `${palette}/${scheme}/${appearance}/${width} header`).toBeLessThanOrEqual(1)
          expect(metrics.rowDelta).toBeLessThanOrEqual(1)
          expect(metrics.radiusEqual).toBe(true)
          expect(metrics.overflow).toBeLessThanOrEqual(1)
        }
      }
      const empty = page.locator('.app-empty')
      const errorState = page.locator('.app-error')
      await expect(empty).toHaveCSS('padding-top', '32px')
      await expect(errorState).toHaveCSS('padding-top', '32px')
      await expect(page.locator('.el-empty')).toHaveCSS('padding-top', '32px')
      await expect(empty.locator('.app-empty-text')).toHaveCSS('margin-bottom', '12px')
      await expect(errorState.locator('.app-error-text')).toHaveCSS('margin-bottom', '12px')
      await page.getByTestId('state-layout').screenshot({ path: info.outputPath('table-states.png') })
    })
  }
}
