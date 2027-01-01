import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

test.use({ storageState: 'e2e/.auth/anonymous.json', viewport: { width: 1440, height: 900 }, reducedMotion: 'no-preference' })

async function openLogin(page: Page, cores: number | undefined, memory: number | undefined, saveData = false) {
  await page.addInitScript(({ cores, memory, saveData }) => {
    Object.defineProperties(navigator, {
      hardwareConcurrency: { value: cores },
      deviceMemory: { value: memory },
    })
    if ('connection' in navigator && navigator.connection) {
      Object.defineProperty(navigator.connection, 'saveData', { value: saveData })
    }
  }, { cores, memory, saveData })
  await page.goto('/login')
  await expect(page.locator('.brand-panel')).toBeVisible()
}

function runningLights(page: Page) {
  return page.locator('.brand-art').evaluate(el => ['glow-top', 'glow-right', 'glow-left']
    .filter(part => getComputedStyle(el.querySelector(`.${part}`)!, '::before').animationName.includes('glow-drift')))
}

test('登录和注册柔光响应前后台、系统偏好、应用开关和窗口宽度', async ({ page }) => {
  await openLogin(page, 8, 8)
  const card = page.locator('.feature-list article').first()
  await expect(card).toHaveCSS('backdrop-filter', /blur\(8px\)/)
  const badge = page.locator('.environment-badge')
  await expect(badge).toHaveCSS('backdrop-filter', /blur\(8px\)/)
  const full = ['glow-top', 'glow-right', 'glow-left']
  await expect.poll(() => runningLights(page)).toEqual(full)
  await page.locator('.auth-mode-switch button').last().click()
  await expect(page.locator('.register-form')).toBeVisible()
  await expect.poll(() => runningLights(page)).toEqual(full)
  for (const state of ['hidden', 'visible']) {
    await page.evaluate((state) => {
      Object.defineProperty(document, 'visibilityState', { value: state, configurable: true })
      document.dispatchEvent(new Event('visibilitychange'))
    }, state)
    await expect.poll(() => runningLights(page)).toEqual(state === 'hidden' ? [] : full)
  }
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect.poll(() => runningLights(page)).toEqual([])
  await expect(card).toHaveCSS('backdrop-filter', 'none')
  await expect(badge).toHaveCSS('backdrop-filter', 'none')
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await expect.poll(() => runningLights(page)).toEqual(full)
  await page.setViewportSize({ width: 900, height: 900 })
  await expect.poll(() => runningLights(page)).toEqual([])
  await page.setViewportSize({ width: 901, height: 900 })
  await expect.poll(() => runningLights(page)).toEqual(full)
  await page.evaluate(() => { document.documentElement.dataset.motion = 'off' })
  await expect.poll(() => runningLights(page)).toEqual([])
})

for (const [name, cores, memory, saveData, expected] of [
  ['低核心数', 4, 8, false, []],
  ['低内存', 8, 4, false, []],
  ['省流量', 8, 8, true, []],
  ['硬件信息缺失', undefined, undefined, false, []],
  ['仅有核心数', 8, undefined, false, ['glow-top']],
] as const) {
  test(`登录柔光按设备能力降级 · ${name}`, async ({ page }) => {
    await openLogin(page, cores, memory, saveData)
    await expect.poll(() => runningLights(page)).toEqual(expected)
    await expect(page.locator('.feature-list article').first()).toHaveCSS('backdrop-filter', 'none')
  })
}

test('鼠标只移动装饰，移出后归位，减少动效时停止跟随', async ({ page }) => {
  await openLogin(page, 8, 8)
  const art = page.locator('.brand-art')
  const heading = page.locator('.brand-heading')
  await page.locator('.login-shell').evaluate(async (el) => {
    await Promise.all(el.getAnimations().map(animation => animation.finished))
    await document.fonts.ready
  })
  const before = await heading.boundingBox()
  const shift = () => art.evaluate(el => el.style.getPropertyValue('--shift-x'))
  await page.locator('.brand-panel').hover({ position: { x: 30, y: 70 } })
  await expect.poll(shift).toMatch(/^-/)
  await expect.poll(() => art.locator('.glow-top').evaluate(el => new DOMMatrix(getComputedStyle(el).transform).m41)).toBeLessThan(-1)
  expect(await heading.boundingBox()).toEqual(before)
  await page.mouse.move(0, 0)
  await expect.poll(shift).toBe('')
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await heading.hover()
  await expect.poll(shift).toBe('')
})

test('柔光从当前主题取色，版本卡和功能卡共用磨砂效果', async ({ page }) => {
  await openLogin(page, 8, 8)
  const colors = () => page.locator('.brand-art span').evaluateAll(nodes => nodes.map(node => getComputedStyle(node).color))
  const original = await colors()
  await page.locator('.brand-panel').evaluate(el => el.style.setProperty('--mrr-app-shell-bg', '#b35916'))
  const warm = await colors()
  expect(warm).toHaveLength(3)
  warm.forEach((color, index) => expect(color).not.toBe(original[index]))
  const surfaces = await page.locator('.brand-glass').evaluateAll(nodes => nodes.map((el) => {
    const style = getComputedStyle(el)
    return [style.backgroundColor, style.backdropFilter]
  }))
  expect(surfaces).toHaveLength(4)
  expect(surfaces[3]).toEqual(surfaces[0])
})
