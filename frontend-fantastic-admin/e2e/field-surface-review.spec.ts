import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const dark of [false, true]) {
    test(`${palette}/${dark ? 'dark' : 'light'} 共享字段状态与浮层表面`, async ({ page }) => {
      await page.route('**/__field-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/field-surface-review.ts"></script></html>' }))
      await page.goto(`/__field-surface-review?palette=${palette}&scheme=${dark ? 'dark' : 'light'}`)
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      for (const size of ['small', 'default', 'large']) {
        const row = page.locator(`[data-geometry-row="${size}"]`)
        const metrics = await row.evaluate((el) => {
          const fields = [...el.children].map((field) => {
            const surface = field.querySelector('.el-select__wrapper,.el-input__wrapper')!
            const text = field.querySelector('.el-select__selected-item,.el-input__inner')!
            const box = surface.getBoundingClientRect()
            const content = text.getBoundingClientRect()
            return { height: box.height, center: content.top + content.height / 2 - box.top - box.height / 2, font: getComputedStyle(text).fontSize, radius: getComputedStyle(surface).borderRadius }
          })
          const icons = [...el.querySelectorAll('.el-input__prefix .el-icon,.el-select__caret')].map((icon) => {
            const box = icon.getBoundingClientRect()
            const surface = icon.closest('.el-select__wrapper,.el-input__wrapper')!.getBoundingClientRect()
            return { width: box.width, height: box.height, center: box.top + box.height / 2 - surface.top - surface.height / 2 }
          })
          return { fields, icons }
        })
        expect(metrics.fields).toHaveLength(4)
        for (const field of metrics.fields) {
          expect(field.height).toBe(metrics.fields[0].height)
          expect(field.radius).toBe(metrics.fields[0].radius)
          expect(field.font).toBe(metrics.fields[0].font)
          expect(Math.abs(field.center)).toBeLessThanOrEqual(1)
        }
        expect(metrics.icons).toHaveLength(2)
        for (const icon of metrics.icons) {
          expect(icon.width).toBe(16)
          expect(icon.height).toBe(16)
          expect(Math.abs(icon.center)).toBeLessThanOrEqual(1)
        }
        await expect(row.locator('.el-input__prefix .el-icon')).toHaveCSS('margin-right', '6px')
      }
      const ordinary = page.getByLabel('普通输入', { exact: true })
      await ordinary.focus()
      const wrapper = ordinary.locator('..')
      const focused = await wrapper.evaluate(el => getComputedStyle(el).boxShadow)
      const ring = await page.evaluate(() => {
        const probe = document.createElement('span')
        probe.style.color = 'var(--mrr-ring)'
        document.body.append(probe)
        const color = getComputedStyle(probe).color
        probe.remove()
        return color
      })
      expect(focused).toContain(ring)
      expect(focused).toMatch(/0px 0px 0px 2px(?:,|$)/)
      expect(focused).not.toMatch(/0px 0px 0px 3px(?:,|$)/)
      for (const name of ['原生只读', '只读标记', '只读文本域']) {
        const field = page.getByLabel(name, { exact: true })
        await field.focus()
        await expect.poll(() => field.evaluate(el => getComputedStyle(el.closest('.el-input__wrapper') ?? el).boxShadow), { message: name }).toContain(ring)
        await expect.poll(() => field.evaluate(el => getComputedStyle(el.closest('.el-input__wrapper') ?? el).boxShadow)).toMatch(/0px 0px 0px 2px(?:,|$)/)
      }
      for (const name of ['禁用输入', '禁用文本域', '禁用选择', '禁用数字']) {
        const field = page.getByRole(name === '禁用选择' ? 'combobox' : name === '禁用数字' ? 'spinbutton' : 'textbox', { name, exact: true })
        await expect(field).toBeDisabled()
        await expect.poll(() => field.evaluate((el) => {
          const surface = el.closest('.el-input-number, .el-input__wrapper, .el-select__wrapper') ?? el
          return getComputedStyle(surface).opacity
        }), { message: name }).toBe('1')
      }
      const destructive = await page.evaluate(() => {
        const probe = document.createElement('span')
        probe.style.color = 'var(--mrr-destructive)'
        document.body.append(probe)
        const color = getComputedStyle(probe).color
        probe.remove()
        return color
      })
      for (const name of ['错误文本域', '独立错误文本域', '错误选择']) {
        const field = page.getByRole(name === '错误选择' ? 'combobox' : 'textbox', { name, exact: true })
        const shadow = () => field.evaluate(el => getComputedStyle(el.closest('.el-select__wrapper') ?? el).boxShadow)
        await expect.poll(shadow).toContain(destructive)
        await expect.poll(shadow).not.toMatch(/0px 0px 0px 2px(?:,|$)/)
        await field.focus()
        await expect.poll(shadow).toMatch(/0px 0px 0px 2px(?:,|$)/)
        await field.blur()
        await expect.poll(shadow).not.toMatch(/0px 0px 0px 2px(?:,|$)/)
      }
      const invalidNumber = page.getByRole('spinbutton', { name: '错误数字' })
      const numberSurface = invalidNumber.locator('xpath=ancestor::*[contains(concat(" ",normalize-space(@class)," ")," el-input-number ")][1]')
      await expect.poll(() => numberSurface.evaluate(el => getComputedStyle(el).boxShadow)).toContain(destructive)
      await invalidNumber.focus()
      await expect(numberSurface).toHaveCSS('outline-color', destructive)
      await expect(numberSurface.locator('.el-input__wrapper')).toHaveCSS('box-shadow', 'none')
      await invalidNumber.blur()
      const joined = page.getByLabel('组合输入', { exact: true }).locator('xpath=ancestor::*[contains(@class,"el-input-group")][1]')
      const parts = joined.locator('.el-input-group__prepend, .el-input__wrapper, .el-input-group__append')
      await expect(parts).toHaveCount(3)
      const geometry = await parts.evaluateAll(els => els.map((el) => {
        const s = getComputedStyle(el)
        const b = el.getBoundingClientRect()
        return { left: b.left, right: b.right, tl: s.borderTopLeftRadius, tr: s.borderTopRightRadius, shadow: s.boxShadow }
      }))
      expect(geometry[0].tr).toBe('0px')
      expect(geometry[1].tl).toBe('0px')
      expect(geometry[1].tr).toBe('0px')
      expect(geometry[2].tl).toBe('0px')
      for (let i = 0; i < 2; i++) { expect(Math.abs(geometry[i].right - geometry[i + 1].left)).toBeLessThanOrEqual(1) }
      expect(geometry.every(p => p.shadow !== 'none')).toBe(true)
      const select = page.getByRole('combobox', { name: '普通选择', exact: true })
      await select.locator('xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " el-select__wrapper ")][1]').click({ timeout: 5000 })
      await expect(select).toHaveAttribute('aria-expanded', 'true')
      await expect(page.getByRole('option', { name: '选项 B' })).toBeVisible()
      const disabledOption = page.getByRole('option', { name: '不可用选项' })
      await expect(disabledOption).toBeDisabled()
      const disabledStyle = await disabledOption.evaluate(el => ({ color: getComputedStyle(el).color, background: getComputedStyle(el).backgroundColor }))
      await disabledOption.hover()
      await expect(disabledOption).toHaveCSS('background-color', disabledStyle.background, { timeout: 1000 })
      await expect(disabledOption).toHaveCSS('color', disabledStyle.color, { timeout: 1000 })
      await page.keyboard.press('Escape')
      await expect(select).toHaveAttribute('aria-expanded', 'false')
      const date = page.getByRole('combobox', { name: '开始日期', exact: true })
      await date.click({ timeout: 5000 })
      await expect(page.locator('.el-picker-panel:visible')).toBeVisible()
      await page.keyboard.press('Escape')
      await expect(page.locator('.el-picker-panel:visible')).toHaveCount(0)
      await page.getByRole('button', { name: '打开确认框' }).click()
      const dialog = page.getByRole('dialog', { name: '合成确认框' })
      await expect(dialog).toBeVisible()
      await page.setViewportSize({ width: 390, height: 844 })
      const shell = dialog.locator('.mrr-dialog-shell--business')
      await expect.poll(async () => {
        const b = await shell.boundingBox()
        return !!b && b.x >= 0 && b.x + b.width <= 391
      }).toBe(true)
      await page.keyboard.press('Escape')
      await expect(dialog).toBeHidden()
      await expect(page.locator('.mrr-dialog-mask:visible')).toHaveCount(0)
    })
  }
}
