import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 抽屉和浮层表面归属`, async ({ page }) => {
      await page.route('**/__overlay-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/overlay-surface-review.ts"></script></html>' }))
      await page.setViewportSize({ width: 390, height: 844 })
      await page.goto(`/__overlay-surface-review?palette=${palette}&scheme=${scheme}`)
      await expect(page.locator('html')).toHaveAttribute('data-mrr-palette', palette)
      const problems: string[] = []
      const drawerSurfaces: string[] = []
      const drawerShadows: string[] = []
      for (const [label, title] of [['打开原生抽屉', '原生抽屉示例'], ['打开封装抽屉', '封装抽屉示例']]) {
        const trigger = page.getByRole('button', { name: label, exact: true })
        await trigger.click()
        const drawer = page.getByRole('dialog', { name: title, exact: true })
        await expect(drawer).toBeVisible()
        const close = drawer.locator('.el-drawer__close-btn')
        await close.focus()
        await page.keyboard.press('Shift')
        const geometry = await drawer.evaluate((el) => {
          const shell = el.matches('.el-drawer') ? el : el.querySelector('.el-drawer')!
          const b = shell.getBoundingClientRect()
          const button = shell.querySelector('.el-drawer__close-btn')!
          const c = button.getBoundingClientRect()
          const s = getComputedStyle(button)
          const header = shell.querySelector('.el-drawer__header')!
          return { left: b.left, right: b.right, closeWidth: c.width, closeHeight: c.height, outline: s.outlineStyle, outlineWidth: s.outlineWidth, margin: getComputedStyle(header).marginBottom }
        })
        if (geometry.left < -1 || geometry.right > 391) { problems.push(`${title} overflow: ${JSON.stringify(geometry)}`) }
        if (geometry.closeWidth < 28 || geometry.closeHeight < 28 || geometry.outline === 'none' || geometry.outlineWidth === '0px') { problems.push(`${title} close: ${JSON.stringify(geometry)}`) }
        const layout = await drawer.evaluate((el) => {
          const shell = el.matches('.el-drawer') ? el : el.querySelector('.el-drawer')!
          const header = shell.querySelector('.el-drawer__header')!
          const body = shell.querySelector('.el-drawer__body')!
          const footer = shell.querySelector('.el-drawer__footer')!
          const title = shell.querySelector('.el-drawer__title, .mrr-overlay-title')!
          const button = shell.querySelector('.el-drawer__close-btn')!
          const a = title.getBoundingClientRect()
          const b = button.getBoundingClientRect()
          return {
            insets: [header, body, footer].map(e => getComputedStyle(e).paddingLeft),
            titleSize: getComputedStyle(title).fontSize,
            titleOverlap: a.right - b.left,
            footerVisible: footer.getBoundingClientRect().bottom <= innerHeight + 1,
            background: getComputedStyle(shell).backgroundColor,
            shadow: getComputedStyle(shell).boxShadow,
          }
        })
        expect(layout.insets).toEqual(['16px', '16px', '16px'])
        expect(layout.titleSize).toBe('16px')
        expect(layout.titleOverlap).toBeLessThanOrEqual(1)
        expect(layout.footerVisible).toBe(true)
        drawerSurfaces.push(layout.background)
        drawerShadows.push(layout.shadow)
        if (geometry.margin !== '0px') { problems.push(`${title} header gap: ${geometry.margin}`) }
        if (title === '原生抽屉示例') {
          const body = drawer.locator('.el-drawer__body')
          const footer = drawer.getByRole('button', { name: '完成', exact: true })
          await expect(footer).toBeInViewport()
          expect(await body.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
          await body.evaluate((el) => { el.scrollTop = el.scrollHeight })
          expect(await body.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
          await expect(footer).toBeInViewport()
        }

        await page.keyboard.press('Escape')
        await expect(drawer).toBeHidden()
        await expect(page.locator('.el-overlay:visible')).toHaveCount(0)
        await expect(trigger).toBeFocused()
      }
      expect(new Set(drawerSurfaces).size).toBe(1)
      expect(new Set(drawerShadows).size).toBe(1)
      await page.getByRole('button', { name: '打开菜单' }).click()
      const menu = page.getByRole('menu')
      await expect(menu).toBeVisible()
      const menuBg = await menu.evaluate(el => getComputedStyle(el).backgroundColor)
      if (menuBg !== 'rgba(0, 0, 0, 0)') { problems.push(`menu inner background: ${menuBg}`) }
      await page.keyboard.press('Escape')
      await expect(menu).toBeHidden()
      const popTrigger = page.getByRole('button', { name: '打开气泡' })
      await popTrigger.click()
      const pop = page.locator('.el-popover.el-popper:visible').filter({ hasText: '合成气泡内容' })
      await expect(pop).toBeVisible()
      const surfaces = await pop.evaluate(el => ({ body: getComputedStyle(el).backgroundColor, arrow: getComputedStyle(el.querySelector('.el-popper__arrow')!, '::before').backgroundColor }))
      if (surfaces.body !== surfaces.arrow) { problems.push(`popover arrow: ${JSON.stringify(surfaces)}`) }
      await popTrigger.click()
      await expect(pop).toBeHidden()
      const tipTrigger = page.getByRole('button', { name: '提示触发器' })
      await page.mouse.move(0, 0)
      await tipTrigger.focus()
      const tip = page.locator('.mrr-tooltip:visible').filter({ hasText: '合成提示内容' })
      await expect(tip).toBeVisible()
      await page.keyboard.press('Escape')
      await expect(tip).toBeHidden()
      await expect(tipTrigger).toBeFocused()
      await tipTrigger.blur()
      await tipTrigger.focus()
      await expect(tip).toBeVisible()
      // A second hover schedules another delayed open while focus already owns
      // the visible tooltip. Escape must cancel that pending delayed operation.
      await tipTrigger.hover()
      await page.keyboard.press('Escape')
      await expect(tip).toBeHidden()
      // Observe the entire delayed-open interval, not just the initial hide.
      const reopened = await page.evaluate(() => new Promise<boolean>((resolve) => {
        let visibleAgain = false
        const interval = window.setInterval(() => {
          visibleAgain ||= [...document.querySelectorAll('.mrr-tooltip')].some(el => getComputedStyle(el).display !== 'none' && el.getAttribute('aria-hidden') === 'false')
        }, 16)
        window.setTimeout(() => { clearInterval(interval); resolve(visibleAgain) }, 450)
      }))
      expect(reopened, 'Escape must cancel a queued hover reopen').toBe(false)
      await page.mouse.move(0, 0)
      await tipTrigger.blur()
      expect(problems, problems.join('\n')).toEqual([])
    })
  }
}

test.describe('触屏抽屉', () => {
  test.use({ hasTouch: true, isMobile: true, viewport: { width: 390, height: 844 } })
  test('关闭按钮的触屏热区及标题排斥区', async ({ page }) => {
    await page.route('**/__overlay-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/overlay-surface-review.ts"></script></html>' }))
    await page.goto('/__overlay-surface-review?palette=mrr&scheme=light')
    expect(await page.evaluate(() => matchMedia('(pointer: coarse)').matches)).toBe(true)
    for (const [label, title] of [['打开原生抽屉', '原生抽屉示例'], ['打开封装抽屉', '封装抽屉示例']]) {
      await page.getByRole('button', { name: label, exact: true }).tap()
      const drawer = page.getByRole('dialog', { name: title, exact: true })
      await expect(drawer).toBeVisible()
      const close = drawer.locator('.el-drawer__close-btn')
      await expect(close).toHaveCSS('width', '44px')
      await expect(close).toHaveCSS('height', '44px')
      // Read both rectangles in a single animation frame to avoid measuring
      // opposite sides of the drawer's entering transform.
      await expect.poll(() => drawer.evaluate((el) => {
        const title = el.querySelector('.el-drawer__title, .mrr-overlay-title')!.getBoundingClientRect()
        const button = el.querySelector('.el-drawer__close-btn')!.getBoundingClientRect()
        return title.right - button.left
      })).toBeLessThanOrEqual(1)
      await close.tap()
      await expect(drawer).toBeHidden()
      await expect(page.locator('.el-overlay:visible')).toHaveCount(0)
    }
  })
})

for (const preference of ['normal', 'reduced', 'off'] as const) {
  test(`浮层中断重开与焦点恢复：${preference}`, async ({ page }) => {
    await page.route('**/__overlay-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/overlay-surface-review.ts"></script></html>' }))
    await page.emulateMedia({ reducedMotion: preference === 'reduced' ? 'reduce' : 'no-preference' })
    await page.setViewportSize({ width: 1200, height: 900 })
    for (const [target, label, title] of [['native', '打开原生抽屉', '原生抽屉示例'], ['wrapped', '打开封装抽屉', '封装抽屉示例'], ['dialog', '打开封装弹窗', '封装弹窗示例'], ['nativeDialog', '打开原生弹窗', '原生弹窗示例']]) {
      await page.goto(`/__overlay-surface-review?palette=mrr&scheme=light&motion=${preference === 'off' ? 'off' : 'on'}`)
      const trigger = page.getByRole('button', { name: label, exact: true })
      await trigger.focus()
      await trigger.press('Enter')
      const panel = page.getByRole('dialog', { name: title, exact: true })
      await expect(panel).toBeVisible()
      await expect.poll(() => panel.evaluate(el => el.contains(document.activeElement))).toBe(true)
      await page.evaluate(async (target) => {
        const toggle = (open: boolean) => window.dispatchEvent(new CustomEvent('mrr-review-toggle', { detail: { target, open } }))
        toggle(false)
        await new Promise(resolve => window.setTimeout(resolve, 35))
        toggle(true)
      }, target)
      // Wait past the original leave duration to catch a stale close callback.
      await page.waitForTimeout(450)
      await expect(panel).toBeVisible()
      await expect(page.locator('.el-overlay:visible')).toHaveCount(1)
      await expect(page.locator('body')).toHaveClass(/el-popup-parent--hidden/)
      await page.keyboard.press('Escape')
      await expect(panel).toBeHidden()
      await expect(page.locator('.el-overlay:visible')).toHaveCount(0)
      await expect(trigger).toBeFocused()
      await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
    }
  })
}

// Regression for the version-scoped EP lock ownership patch.
test('原生抽屉快速重开后释放滚动锁', async ({ page }) => {
  await page.route('**/__overlay-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/overlay-surface-review.ts"></script></html>' }))
  await page.goto('/__overlay-surface-review?palette=mrr&scheme=light&motion=on')
  const trigger = page.getByRole('button', { name: '打开原生抽屉', exact: true })
  await trigger.click()
  const panel = page.getByRole('dialog', { name: '原生抽屉示例', exact: true })
  await expect(panel).toBeVisible()
  await expect(page.locator('body')).toHaveClass(/el-popup-parent--hidden/)
  await page.evaluate(async () => {
    const toggle = (open: boolean) => window.dispatchEvent(new CustomEvent('mrr-review-toggle', { detail: { target: 'native', open } }))
    toggle(false)
    await new Promise(resolve => window.setTimeout(resolve, 35))
    toggle(true)
  })
  await page.waitForTimeout(450)
  await expect(panel).toBeVisible()
  await expect(page.locator('body')).toHaveClass(/el-popup-parent--hidden/)
  await page.keyboard.press('Escape')
  await expect(panel).toBeHidden()
  await expect(trigger).toBeFocused()
  await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/, { timeout: 1000 })
})

test('同时打开两个浮层，先退出任意一个都不提前释放滚动锁', async ({ page }) => {
  await page.route('**/__overlay-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/overlay-surface-review.ts"></script></html>' }))
  for (const first of ['native', 'dialog']) {
    await page.goto('/__overlay-surface-review?palette=mrr&scheme=light&motion=on')
    await expect(page.getByRole('button', { name: '打开原生抽屉', exact: true })).toBeVisible()
    const toggle = (target: string, open: boolean) => page.evaluate(({ target, open }) => window.dispatchEvent(new CustomEvent('mrr-review-toggle', { detail: { target, open } })), { target, open })
    await toggle('native', true)
    await expect(page.getByRole('dialog', { name: '原生抽屉示例', exact: true })).toBeVisible()
    await toggle('dialog', true)
    await expect(page.getByRole('dialog', { name: '封装弹窗示例', exact: true })).toBeVisible()
    await expect(page.locator('.el-overlay:visible')).toHaveCount(2)
    await toggle(first, false)
    await expect(page.locator('.el-overlay:visible')).toHaveCount(1)
    await page.waitForTimeout(250)
    await expect(page.locator('body')).toHaveClass(/el-popup-parent--hidden/)
    await toggle(first === 'native' ? 'dialog' : 'native', false)
    await expect(page.locator('.el-overlay:visible')).toHaveCount(0)
    await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
  }
})

for (const palette of ['mrr', 'gr8r'] as const) {
  for (const scheme of ['light', 'dark'] as const) {
    test(`${palette}/${scheme} 表格提示焦点、禁用原因及初次延迟取消`, async ({ page }) => {
      await page.route('**/__overlay-surface-review?*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta name="viewport" content="width=device-width,initial-scale=1"><div id="app"></div><script type="module" src="/e2e/fixtures/overlay-surface-review.ts"></script></html>' }))
      await page.setViewportSize({ width: 390, height: 844 })
      await page.goto(`/__overlay-surface-review?palette=${palette}&scheme=${scheme}`)
      const enabled = page.getByRole('button', { name: '合成查看', exact: true })
      const disabled = page.getByRole('button', { name: '合成删除', exact: true })
      const reason = page.getByRole('group', { name: '合成删除：合成记录不可删除' })
      const tip = page.locator('.mrr-tooltip:visible').filter({ hasText: '合成查看' })
      const blockedTip = page.locator('.mrr-tooltip:visible').filter({ hasText: '合成记录不可删除' })
      const result = page.getByTestId('table-action-result')
      await enabled.focus()
      await expect(tip).toBeVisible()
      await page.keyboard.press('Escape')
      await expect(tip).toBeHidden()
      await expect(enabled).toBeFocused()
      await enabled.blur()
      await enabled.hover()
      await page.keyboard.press('Escape')
      // Wait through the full show delay: not just the instant Escape is pressed.
      const opened = await page.evaluate(() => new Promise<boolean>((resolve) => {
        let visible = false
        const interval = window.setInterval(() => {
          visible ||= [...document.querySelectorAll('.mrr-tooltip')].some(el => el.textContent?.includes('合成查看') && el.getAttribute('aria-hidden') === 'false' && getComputedStyle(el).display !== 'none')
        }, 16)
        window.setTimeout(() => { clearInterval(interval); resolve(visible) }, 450)
      }))
      expect(opened).toBe(false)
      await page.mouse.move(0, 0)
      await enabled.focus()
      await expect(tip).toBeVisible()
      await enabled.press('Enter')
      await expect(result).toHaveText('view')
      await page.keyboard.press('Tab')
      await expect(reason).toBeFocused()
      await expect(disabled).toBeDisabled()
      await expect(blockedTip).toBeVisible()
      await page.keyboard.press('Enter')
      await page.keyboard.press('Space')
      await expect(result).toHaveText('view')
      await page.keyboard.press('Escape')
      await expect(blockedTip).toBeHidden()
      await expect(reason).toBeFocused()
      await reason.blur()
      await reason.hover()
      await expect(blockedTip).toBeVisible()
    })
  }
}
