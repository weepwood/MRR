import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 按钮与选择控件状态`, async ({ page }) => {
      await page.route('**/__selection-state-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/selection-state-review.ts"></script></html>' }))
      await page.goto(`/__selection-state-review?palette=${palette}&scheme=${scheme}`)
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      const colors = await page.evaluate(() => {
        const probe = document.createElement('span')
        document.body.append(probe)
        const read = (token: string) => { probe.style.color = `var(${token})`; return getComputedStyle(probe).color }
        const result = { muted: read('--mrr-muted-foreground'), primary: read('--mrr-primary'), ring: read('--mrr-ring') }
        probe.remove()
        return result
      })
      const problems: string[] = []
      const variants = page.getByTestId('outline-variants')
      const normal = await variants.getByRole('button', { name: '默认描边' }).evaluate(el => getComputedStyle(el).backgroundColor)
      for (const name of ['primary', 'success', 'warning', 'danger', 'info']) {
        const button = variants.getByRole('button', { name, exact: true })
        const background = await button.evaluate(el => getComputedStyle(el).backgroundColor)
        if (background !== normal) { problems.push(`${name} outline surface: ${background} != ${normal}`) }
      }
      for (const name of ['文字操作', '链接操作']) {
        await expect(variants.getByRole('button', { name, exact: true })).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
      }
      await expect(variants.getByRole('button', { name: '主要操作', exact: true })).toHaveCSS('background-color', colors.primary)
      for (const name of ['禁用描边', '禁用链接', '禁用文字']) {
        const button = page.getByRole('button', { name, exact: true })
        await expect(button).toBeDisabled()
        const style = await button.evaluate(el => ({ opacity: getComputedStyle(el).opacity, color: getComputedStyle(el).color }))
        if (style.opacity !== '1' || style.color !== colors.muted) { problems.push(`${name}: ${JSON.stringify(style)}`) }
      }
      const single = page.getByRole('button', { name: '单按钮', exact: true })
      const radii = await single.evaluate((el) => { const s = getComputedStyle(el); return [s.borderTopLeftRadius, s.borderTopRightRadius, s.borderBottomLeftRadius, s.borderBottomRightRadius] })
      if (new Set(radii).size !== 1 || Number.parseFloat(radii[0]) <= 0) { problems.push(`single radius: ${radii.join(',')}`) }
      const joined = await page.getByTestId('joined').getByRole('button').evaluateAll(els => els.map((el) => { const b = el.getBoundingClientRect(); const s = getComputedStyle(el); return { left: b.left, right: b.right, tl: s.borderTopLeftRadius, tr: s.borderTopRightRadius } }))
      expect(joined[0].tr).toBe('0px')
      expect(joined[1].tl).toBe('0px')
      expect(joined[1].tr).toBe('0px')
      expect(joined[2].tl).toBe('0px')
      for (let i = 0; i < 2; i++) { expect(Math.abs(joined[i].right - joined[i + 1].left)).toBeLessThanOrEqual(1) }
      const checkbox = page.getByRole('checkbox', { name: '可选复选' })
      await checkbox.focus()
      await checkbox.press('Space')
      await expect(checkbox).toBeChecked()
      const box = page.getByRole('checkbox', { name: '禁用已选复选' })
      const radio = page.getByRole('radio', { name: '禁用已选单选' })
      for (const item of [box, radio]) { await expect(item).toBeDisabled(); await expect(item).toBeChecked() }
      const toggle = page.getByRole('switch', { name: '可用开关' })
      await toggle.focus()
      await toggle.press('Space')
      await expect(toggle).toHaveAttribute('aria-checked', 'true')
      await expect(toggle.locator('xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " el-switch ")][1]')).toHaveClass(/is-checked/)
      const on = page.getByRole('switch', { name: '禁用开启' })
      const off = page.getByRole('switch', { name: '禁用关闭' })
      await expect(on).toBeDisabled()
      await expect(off).toBeDisabled()
      await expect(on).toHaveAttribute('aria-checked', 'true')
      await expect(off).toHaveAttribute('aria-checked', 'false')
      const switchStyles = await on.evaluate((el) => { const root = el.closest('.el-switch')!; const core = root.querySelector('.el-switch__core')!; return { opacity: getComputedStyle(root).opacity, background: getComputedStyle(core).backgroundColor } })
      if (switchStyles.opacity !== '1' || switchStyles.background === colors.primary) { problems.push(`disabled switch: ${JSON.stringify(switchStyles)}`) }
      for (const field of [on, off]) {
        const root = field.locator('xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " el-switch ")][1]')
        const inline = root.locator('.el-switch__inner-wrapper')
        const color = await inline.evaluate(el => getComputedStyle(el).color)
        if (color !== colors.muted) { problems.push(`disabled inline prompt: ${color}`) }
      }
      const thumbOffset = (field: typeof on) => field.evaluate((el) => {
        const core = el.closest('.el-switch')!.querySelector('.el-switch__core')!
        return core.querySelector('.el-switch__action')!.getBoundingClientRect().left - core.getBoundingClientRect().left
      })
      expect(await thumbOffset(on)).toBeGreaterThan(await thumbOffset(off))
      for (const [name, height, diameter, checked] of [
        ['可用开关', 22, 16, true],
        ['紧凑开关', 18, 12, false],
        ['大号开关', 26, 20, true],
        ['禁用开启', 22, 16, true],
        ['禁用关闭', 22, 16, false],
      ] as const) {
        const geometry = await page.getByRole('switch', { name, exact: true }).evaluate((el) => {
          const core = el.closest('.el-switch')!.querySelector('.el-switch__core')!
          const a = core.getBoundingClientRect()
          const b = core.querySelector('.el-switch__action')!.getBoundingClientRect()
          return { height: a.height, diameter: b.width, thumbHeight: b.height, top: b.top - a.top, bottom: a.bottom - b.bottom, left: b.left - a.left, right: a.right - b.right }
        })
        expect(geometry.height).toBe(height)
        expect(geometry.diameter).toBe(diameter)
        expect(geometry.thumbHeight).toBe(diameter)
        expect(geometry.top).toBeCloseTo(3, 0)
        expect(geometry.bottom).toBeCloseTo(3, 0)
        expect(checked ? geometry.right : geometry.left).toBeCloseTo(3, 0)
      }
      await expect(checkbox.locator('..').locator('.el-checkbox__inner')).toHaveCSS('width', '16px')
      const mixed = page.getByRole('checkbox', { name: '半选复选' })
      await expect(mixed).toHaveJSProperty('indeterminate', true)
      const mixedBar = await mixed.evaluate((el) => {
        const inner = el.parentElement!.querySelector('.el-checkbox__inner')!
        const css = getComputedStyle(inner, '::before')
        return { top: css.top, height: css.height }
      })
      expect(mixedBar).toEqual({ top: '7px', height: '2px' })
      const slider = page.getByRole('slider', { name: '普通滑块' })
      await slider.focus()
      await slider.press('ArrowRight')
      await expect(slider).toHaveAttribute('aria-valuenow', '41')
      const thumb = slider.locator('.el-slider__button')
      await expect(thumb).toHaveCSS('width', '18px')
      await expect(thumb).toHaveCSS('height', '18px')
      await expect(page.locator('.el-slider__runway').first()).toHaveCSS('height', '6px')
      await thumb.hover()
      await expect(thumb).toHaveCSS('transform', 'none')
      const track = await page.locator('.el-slider__runway').first().boundingBox()
      const handle = await thumb.boundingBox()
      await page.mouse.move(handle!.x + handle!.width / 2, handle!.y + handle!.height / 2)
      await page.mouse.down()
      await page.mouse.move(track!.x + track!.width * 0.8, track!.y + track!.height / 2, { steps: 6 })
      await page.mouse.up()
      await expect.poll(async () => Number(await slider.getAttribute('aria-valuenow'))).toBeGreaterThanOrEqual(79)
      await expect.poll(async () => Number(await slider.getAttribute('aria-valuenow'))).toBeLessThanOrEqual(81)
      await slider.focus()
      const focus = await thumb.evaluate(el => ({ outline: getComputedStyle(el).outlineStyle, shadow: getComputedStyle(el).boxShadow }))
      if (focus.outline === 'none' && focus.shadow === 'none') { problems.push('slider: no visible thumb focus') }
      expect(problems, problems.join('\n')).toEqual([])
    })
  }
}
