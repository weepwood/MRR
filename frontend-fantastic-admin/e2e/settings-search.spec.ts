import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test.describe('系统设置搜索', () => {
  test('搜索分类和设置文案，选择结果后定位到设置组', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 720 })
    await page.goto('/settings?section=system', { waitUntil: 'domcontentloaded' })

    const search = page.getByRole('textbox', { name: '搜索设置' })
    await search.fill('  oss  ')
    const firstResult = page.getByRole('option', { name: /默认图片来源.*档案浏览/ })
    await expect(firstResult).toBeVisible()
    const changed = await page.evaluate(() => {
      let count = 0
      for (const style of document.querySelectorAll('style')) {
        const css = style.textContent || ''
        if (!css.includes('.settings-search-empty') || !css.includes('.settings-search-popper')) { continue }
        const next = css.replace(/@supports\s*\(color:\s*color-mix\(in srgb, #000 50%, #fff\)\)/g, '@supports (display: mrr-unsupported)')
        if (next !== css) { style.textContent = next; count++ }
      }
      return count
    })
    expect(changed).toBeGreaterThan(0)
    const popper = page.locator('.settings-search-popper:visible')
    await expect.poll(() => popper.evaluate((el) => {
      const probe = document.createElement('span')
      probe.style.borderTopColor = 'var(--mrr-border)'
      el.appendChild(probe)
      const expected = getComputedStyle(probe).borderTopColor
      probe.remove()
      return getComputedStyle(el).borderTopColor === expected
    })).toBe(true)
    await page.evaluate(() => document.documentElement.style.setProperty('--color-primary', '#16803c'))
    await expect(firstResult).toHaveCSS('border-top-color', 'rgb(22, 128, 60)')
    await expect(page.getByRole('heading', { name: '系统信息' })).toBeVisible()
    await search.press('Enter')
    await expect(page).toHaveURL(/section=archive/)
    const source = page.getByText('默认图片来源', { exact: true })
    await expect(source).toBeInViewport()
    await expect(source).toBeFocused()
    await expect(source).toHaveCSS('outline-color', 'rgb(22, 128, 60)')
    await expect(search).toHaveValue('')

    await search.fill('档案 缩略图')
    await page.getByRole('option', { name: /默认浏览方式.*档案浏览/ }).click()
    await expect(page.getByText('默认浏览方式', { exact: true })).toBeFocused()

    await search.fill('访问安全')
    await page.getByRole('option', { name: '访问安全', exact: true }).click()
    await expect(page.getByRole('heading', { name: '访问安全' })).toBeFocused()
  })

  test('搜索框短暂失焦后立即继续输入，仍显示新结果', async ({ page }) => {
    await page.goto('/settings', { waitUntil: 'domcontentloaded' })
    const search = page.getByRole('textbox', { name: '搜索设置' })
    await search.fill('系统名称')
    await expect(page.getByRole('option', { name: /系统标识.*系统信息/ })).toBeVisible()

    await search.evaluate(async (input: HTMLInputElement) => {
      const pending: Array<() => void> = []
      const setTimeout = window.setTimeout
      // 模拟输入已经恢复、上一次失焦回调仍在排队的情况。
      window.setTimeout = (callback, delay, ...args) => {
        if (!delay && typeof callback === 'function') {
          pending.push(() => callback(...args))
          return 0
        }
        return setTimeout(callback, delay, ...args)
      }
      try {
        input.blur()
      }
      finally {
        window.setTimeout = setTimeout
      }
      input.focus()
      input.value = '访问安全'
      input.dispatchEvent(new Event('input', { bubbles: true }))
      await Promise.resolve()
      for (const callback of pending) {
        callback()
      }
    })

    await expect(search).toBeFocused()
    await page.getByRole('option', { name: '访问安全', exact: true }).click({ timeout: 3000 })
    await expect(page.getByRole('heading', { name: '访问安全' })).toBeFocused()
  })

  test('窄屏下提示无匹配结果，并打开界面外观的目标标签页', async ({ page }) => {
    await isolateLocalVisualSettings(page)
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.setViewportSize({ width: 375, height: 720 })
    await page.addInitScript(() => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ layout: { enableMobileAdaptation: true } }))
    })
    await page.goto('/settings', { waitUntil: 'domcontentloaded' })

    const search = page.getByRole('textbox', { name: '搜索设置' })
    const emptyState = page.locator('.settings-search').getByRole('status')
    const categories = page.getByRole('combobox', { name: '设置分类' })
    await expect(categories).toBeInViewport()
    const categoriesTop = (await categories.boundingBox())!.y

    await search.fill('不存在的设置')
    await expect(emptyState).toHaveText('未找到匹配的设置')
    expect(Math.abs((await categories.boundingBox())!.y - categoriesTop)).toBeLessThanOrEqual(1)
    await search.press('Enter')
    await expect(page).toHaveURL(/\/settings$/)
    await search.press('Escape')
    await expect(emptyState).toBeEmpty()

    await search.fill('色弱模式')
    await expect(page.getByRole('option', { name: /主页、版权与其他.*界面外观/ })).toBeVisible()
    await search.press('Escape')
    await expect(page.getByRole('option')).toHaveCount(0)
    await search.fill('色弱')
    await expect(emptyState).toBeEmpty()
    await expect(page.getByRole('option', { name: /主页、版权与其他.*界面外观/ })).toBeVisible()
    await search.press('Enter')
    await expect(page).toHaveURL(/section=appearance/)
    await expect(page.getByText('色弱模式', { exact: true })).toBeVisible()
    const resultTab = page.getByRole('tab', { name: '主页、版权与其他', exact: true })
    await expect(resultTab).toHaveAttribute('aria-selected', 'true')
    await expect(resultTab).toBeFocused()
    await expect(resultTab).toBeInViewport()

    await page.locator('.settings-category-select').click()
    await page.getByRole('option', { name: '系统信息', exact: true }).click()
    await expect(page.getByRole('heading', { name: '系统信息', exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '恢复默认', exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '保存设置', exact: true })).toBeVisible()
  })

  test.describe('匿名访问', () => {
    test.use({ storageState: { cookies: [], origins: [] } })

    test('沿用系统设置的登录守卫', async ({ page }) => {
      await page.goto('/settings?section=archive', { waitUntil: 'domcontentloaded' })
      await expect(page).toHaveURL(/\/login(?:\?|$)/)
      await expect(page.getByRole('textbox', { name: '搜索设置' })).toHaveCount(0)
    })
  })
})
