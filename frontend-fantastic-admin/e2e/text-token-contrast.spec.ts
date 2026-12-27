import type { Locator } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { simulateColorMixFallback } from './helpers/color-mix-fallback'
import { settleGeometry } from './helpers/settled-geometry'
import { prepareVisualPage } from './helpers/ui-page-review'

function contrast(fg: number[], bg: number[]) {
  if (bg[3] !== 255) { throw new Error('未解析到不透明底色') }
  const luminance = (rgb: number[]) => {
    const [r, g, b] = rgb.slice(0, 3).map(v => v / 255).map(v => v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
  }
  const a = fg[3] / 255
  const text = luminance(fg.slice(0, 3).map((v, i) => v * a + bg[i] * (1 - a)))
  const surface = luminance(bg)
  return (Math.max(text, surface) + 0.05) / (Math.min(text, surface) + 0.05)
}

// 只测有纯色底的实际文字。用两个像素分别合成文字与底色，保留祖先的半透明层。
async function expectReadable(locator: Locator, placeholder = false) {
  const item = locator.first()
  await expect(item).toBeVisible()
  await settleGeometry(item.page().locator('body'))
  const [fg, bg] = await item.evaluate((el, placeholder) => {
    const canvas = document.createElement('canvas')
    canvas.width = 2
    canvas.height = 1
    const ctx = canvas.getContext('2d')!
    const text = getComputedStyle(el, placeholder ? '::placeholder' : null)
    ctx.fillStyle = text.color
    ctx.globalAlpha = placeholder ? Number(text.opacity) : 1
    ctx.fillRect(0, 0, 1, 1)
    ctx.globalAlpha = 1
    for (let layer: Element | null = el; layer; layer = layer.parentElement) {
      const style = getComputedStyle(layer)
      if (style.backgroundImage !== 'none' && ctx.getImageData(1, 0, 1, 1).data[3] < 255) {
        throw new Error('图片或渐变底需另做视觉核对')
      }
      ctx.globalCompositeOperation = 'destination-over'
      ctx.fillStyle = style.backgroundColor
      ctx.fillRect(0, 0, 2, 1)
      if (style.opacity !== '1') {
        ctx.globalCompositeOperation = 'destination-in'
        ctx.fillStyle = `rgba(0,0,0,${style.opacity})`
        ctx.fillRect(0, 0, 2, 1)
      }
    }
    return [0, 1].map(x => [...ctx.getImageData(x, 0, 1, 1).data])
  }, placeholder)
  expect.soft(contrast(fg, bg), locator.toString()).toBeGreaterThanOrEqual(4.5)
}

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 次要及提示文字的表面对比度`, async ({ page }) => {
      await prepareVisualPage(page, scheme, palette)
      await page.goto('/')
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
      const samples = await page.evaluate(() => {
        const canvas = document.createElement('canvas')
        canvas.width = canvas.height = 1
        const ctx = canvas.getContext('2d')!
        const probe = document.createElement('span')
        document.body.append(probe)
        try {
          const read = (token: string) => {
            if (!getComputedStyle(probe).getPropertyValue(token).trim()) { throw new Error(`缺少令牌 ${token}`) }
            probe.style.color = `var(${token})`
            ctx.clearRect(0, 0, 1, 1)
            ctx.fillStyle = getComputedStyle(probe).color
            ctx.fillRect(0, 0, 1, 1)
            return [...ctx.getImageData(0, 0, 1, 1).data]
          }
          const pairs = ['--text-secondary', '--text-tertiary', '--text-hint'].flatMap(text =>
            ['--mrr-card', '--mrr-background', '--mrr-popover', '--mrr-secondary', '--mrr-muted'].map(surface => ({ text, surface })),
          )
          for (const tone of ['primary', 'success', 'warning', 'danger', 'info', 'neutral']) {
            for (const surface of ['--mrr-card', '--mrr-muted', `--mrr-tone-${tone}-soft`]) {
              pairs.push({ text: `--mrr-tone-${tone}-ink`, surface })
            }
          }
          pairs.push({ text: '--mrr-tone-danger-ink', surface: '--mrr-destructive-muted' })
          if (document.documentElement.classList.contains('dark')) {
            for (const surface of ['--mrr-card', '--mrr-popover', '--mrr-muted']) {
              pairs.push({ text: '--mrr-destructive', surface })
            }
          }
          return pairs.map(({ text, surface }) => ({ text, surface, fg: read(text), bg: read(surface) }))
        }
        finally { probe.remove() }
      })
      const results = samples.map(({ text, surface, fg, bg }) => ({ text, surface, ratio: contrast(fg, bg) }))
      await test.info().attach('contrast-samples', { body: JSON.stringify(results, null, 2), contentType: 'application/json' })
      expect(results.filter(x => x.ratio < 4.5)).toEqual([])
    })

    test(`${palette}/${scheme} 工作区实际链接、日期提示与状态文字可读`, async ({ page }) => {
      await prepareVisualPage(page, scheme, palette)
      await page.goto('/logs')
      await expectReadable(page.locator('.breadcrumb-item a.text'))
      await expectReadable(page.locator('.el-date-editor .el-range-input:placeholder-shown'), true)
      await page.goto('/permissions')
      await expectReadable(page.locator('.matrix-dot.direct span'))
      await expectReadable(page.locator('.el-tag--primary .el-tag__content'))
      const link = page.locator('.el-button--primary.is-link:not(.is-disabled)').first()
      await expectReadable(link.locator('span'))
      await link.hover()
      await expectReadable(link.locator('span'))
      await page.goto('/ui-components')
      const danger = page.getByTestId('role-destructive')
      await expectReadable(danger.locator('span'))
      await danger.hover()
      await expectReadable(danger.locator('span'))
      expect(await simulateColorMixFallback(page, ['--mrr-destructive-muted:'])).toBeGreaterThan(0)
      await expectReadable(danger.locator('span'))
      await expectReadable(page.getByTestId('role-link').locator('span'))
    })

    test(`${palette}/${scheme} 开发者示例与开关的启闭状态文字可读`, async ({ page }) => {
      const errors = await prepareVisualPage(page, scheme, palette)
      // 开发者设置只核对默认外观，不改变业务配置。
      await page.goto('/settings?section=developer')
      const legacy = page.getByRole('switch', { name: '兼容旧版影像档案袋调用' })
      await expect(legacy).toBeEnabled()
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      await expect.poll(() => page.locator('html').evaluate(el => el.classList.contains('dark'))).toBe(scheme === 'dark')
      await expect(legacy).not.toBeChecked()
      const caption = (field: Locator) => page.locator('.el-switch').filter({ has: field }).locator('.el-switch__inner-wrapper span')
      await expect(caption(legacy)).toHaveText('关闭')
      await expectReadable(caption(legacy))
      await expectReadable(page.locator('.source-examples code'))

      await page.goto('/oss-migration')
      const refresh = page.getByRole('switch', { name: '自动刷新迁移状态' })
      await expect(refresh).toBeChecked()
      await expect(caption(refresh)).toHaveText('自动')
      await expectReadable(caption(refresh))
      await refresh.press('Space')
      await expect(refresh).not.toBeChecked()
      await expect(caption(refresh)).toHaveText('手动')
      await expectReadable(caption(refresh))
      expect(errors).toEqual([])
    })

    test(`${palette}/${scheme} 档案查询历史、患者信息和影像选中项文字可读`, async ({ page }) => {
      const errors = await prepareVisualPage(page, scheme, palette)
      await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: {
        code: 200,
        data: [{ id: 1, bah: '94001', sjh: '1234', imageCount: 0, queryCount: 0, success: false, searchedAt: new Date(Date.now() - 1000).toISOString(), favorite: false }],
      } }))
      await page.goto('/archive')
      await page.getByRole('button', { name: '全部记录', exact: true }).click()
      const filters = page.getByRole('group', { name: '筛选搜索记录' })
      const button = filters.getByRole('button', { name: /失败查询/ })
      await button.click()
      await expect(button).toHaveAttribute('aria-pressed', 'true')
      await expect(button.locator('.history-filter-count')).toHaveText('1')
      await expectReadable(button.getByText('失败查询', { exact: true }))
      await expectReadable(button.locator('.history-filter-count'))
      await expectReadable(page.locator('.history-status'))

      await page.goto('/archive?bah=00800001')
      const control = page.locator('.field-label--switchable').first()
      await control.hover()
      await expectReadable(control)

      await page.goto('/archive-workbench')
      const search = page.getByRole('textbox', { name: '病案查询值' })
      await search.fill('26070000')
      await search.press('Enter')
      await page.locator('.scan-row').first().click()
      const caption = page.locator('.scan-row[aria-pressed="true"] small')
      await expectReadable(caption)
      expect(await simulateColorMixFallback(page, ['--mrr-navigation-active-foreground:'])).toBeGreaterThan(0)
      await expectReadable(caption)
      expect(errors).toEqual([])
    })

    test.describe(`${palette}/${scheme} 独立登录页`, () => {
      test.use({ storageState: 'e2e/.auth/anonymous.json' })
      test('环境说明和版本不因父级透明度丢失对比度', async ({ page }) => {
        await prepareVisualPage(page, scheme, palette)
        await page.goto('/login')
        await expectReadable(page.locator('.brand-footer .product-version'))
        await expectReadable(page.locator('.brand-footer .environment-detail:not(.environment-separator)'))
      })
    })
  }
}
