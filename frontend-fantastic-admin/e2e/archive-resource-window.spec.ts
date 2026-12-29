import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

test('600页连续阅读：回收离屏图片并保留页壳、远距定位与返回', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'standard', archivePreviewMode: 'scroll' })))
  await page.goto('/archive?bah=00800999')
  const stage = page.locator('.preview-stage')
  const pages = stage.locator('.continuous-page')
  const images = stage.locator('.fit-scroll-image')
  await expect(pages).toHaveCount(600)
  await expect.poll(() => pages.first().locator('img').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  const first = await pages.first().boundingBox()
  const initial = await images.count()
  const position = page.locator('.archive-image-position')
  async function jump(index: number) {
    await position.getByRole('button').click()
    await position.getByRole('textbox').fill(String(index))
    await position.getByRole('textbox').press('Enter')
    await expect(position).toHaveText(`${index} / 600 张`)
    await expect.poll(() => pages.nth(index - 1).locator('img').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  }
  await jump(32)
  await jump(33)
  await jump(600)
  await expect(pages.first().locator('img')).toHaveCount(0)
  expect((await pages.first().boundingBox())!.height).toBeCloseTo(first!.height, 0)
  const end = await images.count()
  await jump(1)
  await expect(pages.last().locator('img')).toHaveCount(0)
  const returned = await images.count()
  expect(Math.max(initial, end, returned)).toBeLessThan(20)
  await info.attach('mounted-image-counts', { body: JSON.stringify({ total: 600, initial, end, returned }), contentType: 'application/json' })
})

test('600页全景：大跨度导航、离屏回收和批量选择状态独立', async ({ page }, info) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall', archiveWallArrangement: 'uniform', archiveWallCardWidth: 160 })))
  await page.goto('/archive?bah=00800999')
  const wall = page.locator('.archive-wall')
  const cards = wall.locator('.archive-wall-card')
  const images = wall.locator('.archive-wall-image-stage img')
  await expect.poll(() => cards.first().locator('img').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  await cards.first().hover()
  await cards.first().getByRole('button', { name: '选择第 1 张影像', exact: true }).click()
  const initial = await images.count()
  await cards.first().focus()
  await page.keyboard.press('End')
  const last = wall.getByRole('button', { name: /^第 600 张影像，/ })
  await expect(last).toHaveAttribute('aria-current', 'true')
  await expect.poll(() => last.locator('img').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  await expect(cards.first().locator('img')).toHaveCount(0)
  const end = await images.count()
  await last.hover()
  await last.getByRole('button', { name: '选择第 600 张影像', exact: true }).click()
  await last.focus()
  await page.keyboard.press('Home')
  await expect(cards.first()).toHaveAttribute('aria-current', 'true')
  await expect.poll(() => cards.first().locator('img').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  await expect(last.locator('img')).toHaveCount(0)
  await expect(cards.first().getByRole('button', { name: '取消选择第 1 张影像', exact: true })).toBeVisible()
  await expect(last.getByRole('button', { name: '取消选择第 600 张影像', exact: true })).toHaveAttribute('aria-pressed', 'true')
  const returned = await images.count()
  expect(Math.max(initial, end, returned)).toBeLessThan(100)
  // 首行向下只需要扫描本行和相邻行。独立按实测网格推算期望目标，不以计时判定性能。
  const moved = await cards.first().evaluate((el) => {
    const grid = el.parentElement!
    const columns = getComputedStyle(grid).gridTemplateColumns.split(' ').length
    const original = Element.prototype.getBoundingClientRect
    let reads = 0
    try {
      Element.prototype.getBoundingClientRect = function () {
        if (this.classList.contains('archive-wall-card')) { reads++ }
        return original.call(this)
      }
      el.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }))
    }
    finally { Element.prototype.getBoundingClientRect = original }
    return { columns, reads }
  })
  await expect(cards.nth(moved.columns)).toBeFocused()
  expect(moved.reads).toBeLessThanOrEqual(2 * moved.columns + 2)
  await page.keyboard.press('ArrowUp')
  await expect(cards.first()).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(cards.first().locator('.archive-wall-check')).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(page.locator('.archive-wall-toolbar :focus')).toHaveCount(1)
  await page.keyboard.press('Shift+Tab')
  await expect(cards.first().locator('.archive-wall-check')).toBeFocused()
  // 全选同时更新离屏卡片的语义，不能为数百个不可见的勾选框启动颜色过渡。
  await page.getByRole('button', { name: '全选当前类型' }).click()
  const distantCheck = cards.nth(320).locator('.archive-wall-check')
  await expect(distantCheck).toHaveAttribute('aria-pressed', 'true')
  await expect(distantCheck).toHaveCSS('transition-duration', '0s')
  await info.attach('mounted-image-counts', { body: JSON.stringify({ total: 600, initial, end, returned, shells: await cards.count() }), contentType: 'application/json' })
})

for (const layout of ['standard', 'wall']) {
  test(`同号跨就诊切换保持资源窗口 · ${layout}`, async ({ page }, info) => {
    test.setTimeout(90000)
    await isolateLocalVisualSettings(page)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.addInitScript(mode => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
      archiveLayoutMode: mode,
      archivePreviewMode: 'scroll',
      archiveWallArrangement: 'uniform',
      archiveWallCardWidth: 160,
    })), layout)
    const requests: string[] = []
    await page.route('**/synthetic-page/**', async (route) => {
      requests.push(route.request().url())
      await route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="30" height="40"/>' })
    })
    const sizes = [99, 100, 101, 500, 2000]
    await page.route('**/api/v1/img/search?**', async (route) => {
      const sjh = new URL(route.request().url()).searchParams.get('sjh')!
      const length = sizes[Number(sjh) % sizes.length]
      const data = Array.from({ length }, (_, index) => ({
        id: index + 1,
        bah: '10000201',
        sjh,
        pages: 1,
        btype: 1,
        uploadFlag: 1,
        filename: `synthetic-${index}.png`,
        img_url: `/synthetic-page/${sjh}/${index}`,
      }))
      await route.fulfill({ json: { code: 200, data } })
    })
    const selectors = layout === 'wall' ? ['.archive-wall-card'] : ['.thumb-item', '.continuous-page']
    const samples = []
    const client = await page.context().newCDPSession(page)
    for (let i = 0; i <= 20; i++) {
      const sjh = String(20000200 + i)
      const url = `/archive?bah=10000201&sjh=${sjh}`
      if (!i) { await page.goto(url) }
      else {
        await page.evaluate((path) => {
          history.pushState(history.state, '', path)
          window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }))
        }, url)
      }
      const total = sizes[i % sizes.length]
      const mounted = []
      for (const selector of selectors) {
        const shells = page.locator(selector)
        // 千张全景只挂载视口，较小档案仍走首批 60 张。连续阅读保留全部页壳。
        const batch = selector === '.thumb-item' ? 20 : selector === '.archive-wall-card' ? 60 : total
        if (selector === '.archive-wall-card' && total >= 1000) {
          await expect(shells.first()).toHaveAttribute('data-wall-index', '0')
          await expect.poll(() => shells.count()).toBeLessThan(batch)
        }
        else { await expect(shells).toHaveCount(batch) }
        const first = shells.first().locator('img')
        await expect(first).toHaveAttribute('src', new RegExp(`/synthetic-page/${sjh}/0`))
        await expect.poll(() => first.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBeGreaterThan(0)
        const count = await shells.locator('img').count()
        if (total < 100) { expect(count).toBe(batch) }
        else { expect(count).toBeLessThan(batch) }
        mounted.push(count)
      }
      const fetched = requests.filter(path => path.includes(`/${sjh}/`)).length
      expect(fetched).toBeGreaterThan(0)
      if (total >= 100) { expect(fetched).toBeLessThan(total) }
      if (layout === 'wall' && i === sizes.length - 1) {
        // 首次进入虚拟网格时，旧观察器可能通过响应式集合的元素键保留整批首屏图片。
        const firstScreen = await page.evaluateHandle(() =>
          Array.from(document.querySelectorAll<HTMLImageElement>('.archive-wall-card img[src]'), img => new WeakRef(img)))
        try {
          expect(await firstScreen.evaluate(images => images.length)).toBeGreaterThan(0)
          await page.locator('.archive-wall-card').first().press('End')
          const last = page.locator(`[data-wall-index="${total - 1}"] img.is-loaded`)
          await expect(last).toHaveAttribute('src', `/synthetic-page/${sjh}/${total - 1}`)
          await expect.poll(async () => {
            await client.send('HeapProfiler.collectGarbage')
            return firstScreen.evaluate(images => images.filter(image => image.deref()).length)
          }).toBe(0)
        }
        finally { await firstScreen.dispose() }
      }
      if (i % sizes.length === 0) { await client.send('HeapProfiler.collectGarbage') }
      samples.push({ total, mounted, fetched, heap: (await client.send('Runtime.getHeapUsage')).usedSize })
    }
    // 固定静置采样间隔以区分切换期间峰值和保留量，不参与 UI 就绪判断。
    await page.waitForTimeout(5000)
    await client.send('HeapProfiler.collectGarbage')
    await info.attach('idle-heap', { body: String((await client.send('Runtime.getHeapUsage')).usedSize), contentType: 'text/plain' })
    await info.attach('resource-window', { body: JSON.stringify(samples), contentType: 'application/json' })
  })
}

test('低配全景限制积压，末页优先，换档后旧图不能出队或标记新图失败', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'hardwareConcurrency', { value: 2 })
    Object.defineProperty(navigator, 'deviceMemory', { value: 2 })
    localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall', archiveWallArrangement: 'uniform', archiveWallCardWidth: 160 }))
  })
  const first = '20000001'
  const second = '20000002'
  await page.route('**/api/v1/img/search?**', (route) => {
    const sjh = new URL(route.request().url()).searchParams.get('sjh')
    const data = Array.from({ length: 1200 }, (_, i) => ({
      id: i + 1,
      pages: i + 1,
      bah: '10000201',
      sjh,
      btype: 1,
      uploadFlag: 1,
      filename: `test-${i}.svg`,
      img_url: `/synthetic-wall/${sjh}/${i}`,
    }))
    return route.fulfill({ json: { code: 200, data } })
  })
  let resume!: () => void
  const gate = new Promise<void>((resolve) => { resume = resolve })
  const started: string[] = []
  await page.route('**/synthetic-wall/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path.includes(first)) {
      started.push(path)
      await gate
      await route.fulfill({ status: 503 })
      return
    }
    await route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="300" height="400"/>' })
  })
  const cards = page.locator('.archive-wall-card')
  try {
    await page.goto(`/archive?bah=10000201&sjh=${first}`)
    await expect.poll(() => started.length).toBeGreaterThan(1)
    const assigned = page.locator('.archive-wall-card img[src]')
    expect(await assigned.count()).toBeLessThanOrEqual(24)
    const queued = cards.nth(25)
    await expect(queued.locator('img')).toHaveCount(1)
    expect(await queued.locator('img').getAttribute('src')).toBeNull()
    await queued.focus()
    await expect(queued.locator('img')).toHaveAttribute('src', `/synthetic-wall/${first}/25`)
    await page.keyboard.press('End')
    await expect.poll(() => started).toContain(`/synthetic-wall/${first}/1199`)
    expect(await cards.count()).toBeLessThan(120)
    await expect(page.getByRole('button', { name: /^第 1200 张影像，/ })).toBeFocused()
    await page.evaluate((sjh) => {
      history.pushState(history.state, '', `/archive?bah=10000201&sjh=${sjh}`)
      window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }))
    }, second)
    await expect(cards.first().locator('img')).toHaveAttribute('src', `/synthetic-wall/${second}/0`)
    const prior = started.length
    resume()
    await expect(cards.nth(25).locator('img')).toHaveClass(/is-loaded/)
    await expect(cards.first().locator('img')).toHaveClass(/is-loaded/)
    await expect(page.locator('.archive-wall-placeholder')).toHaveCount(0)
    expect(started).toHaveLength(prior)
    expect(await assigned.evaluateAll((images, sjh) => images.every(el => el.getAttribute('src')?.includes(sjh)), second)).toBe(true)
  }
  finally { resume() }
})

test('两千张混排全景保持原档下标、键盘焦点和选页，滚动与缩放不遗漏行', async ({ page }) => {
  await isolateLocalVisualSettings(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
    archiveLayoutMode: 'wall',
    archiveWallArrangement: 'adaptive',
    archiveWallCardWidth: 160,
  })))
  const total = 2003
  const data = Array.from({ length: total }, (_, i) => ({
    id: i + 1,
    pages: 1,
    bah: '10000201',
    sjh: '20000001',
    btype: 1,
    uploadFlag: 1,
    filename: `mixed-${i}.svg`,
    img_url: `/mixed-wall/${i}`,
  }))
  await page.route('**/api/v1/img/search?**', route => route.fulfill({ json: { code: 200, data } }))
  await page.route('**/mixed-wall/**', (route) => {
    const index = Number(route.request().url().split('/').pop())
    const [width, height] = [[300, 400], [600, 300], [100, 550], [1200, 200]][index % 4]
    return route.fulfill({ contentType: 'image/svg+xml', body: `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}"/>` })
  })
  const wall = page.locator('.archive-wall')
  const cards = wall.locator('.archive-wall-card')
  const card = (n: number) => wall.getByRole('button', { name: new RegExp(`^第 ${n} 张影像，`) })
  const current = async (n: number, focused = true) => {
    const target = card(n)
    if (focused) { await expect(target).toBeFocused() }
    await expect(target).toHaveAttribute('aria-current', 'true')
    await expect(target.locator('img.is-loaded')).toHaveAttribute('src', `/mixed-wall/${n - 1}`)
    await expect.poll(() => target.evaluate((el) => {
      const check = el.querySelector('.archive-wall-check')!.getBoundingClientRect()
      return check.top >= el.closest('.archive-wall')!.getBoundingClientRect().top
        && check.bottom < document.querySelector('.archive-wall-toolbar')!.getBoundingClientRect().top
    })).toBe(true)
  }

  await page.goto('/archive?bah=10000201&sjh=20000001&page=1003')
  await expect(card(1003)).toHaveClass(/shape-tall/)
  await current(1003, false)
  for (const width of [760, 390]) {
    await page.setViewportSize({ width, height: 768 })
    await current(1003, false)
  }
  await page.setViewportSize({ width: 1440, height: 900 })
  await wall.press('Home')
  await current(1)
  await expect(card(4)).toHaveClass(/shape-ultrawide/)
  await expect(card(2)).toHaveClass(/shape-wide/)
  await expect(card(3)).toHaveClass(/shape-tall/)
  await card(1).hover()
  await card(1).locator('.archive-wall-check').click()
  await card(1).focus()
  await page.keyboard.press('End')
  await current(total)
  expect(await cards.count()).toBeLessThan(120)
  await expect(card(1)).toHaveCount(0)
  await page.keyboard.press('ArrowLeft')
  await current(total - 1)
  await page.keyboard.press('End')
  await current(total)

  await wall.evaluate(el => el.scrollTop = el.scrollHeight / 2)
  await expect(card(total).locator('img')).toHaveCount(0)
  await expect(card(total)).toBeFocused()
  await expect.poll(() => wall.evaluate((el) => {
    const bounds = el.getBoundingClientRect()
    const visible = Array.from(el.querySelectorAll('.archive-wall-card')).filter((item) => {
      const rect = item.getBoundingClientRect()
      return rect.bottom > bounds.top + 1 && rect.top < bounds.bottom - 1
    })
    return visible.length > 1 && visible.every((item) => {
      const index = Number(item.getAttribute('data-wall-index'))
      return item.querySelector('img.is-loaded')?.getAttribute('src') === `/mixed-wall/${index}`
        && item.getAttribute('aria-label')?.startsWith(`第 ${index + 1} 张影像，`)
    })
  })).toBe(true)
  await page.keyboard.press('Enter')
  await current(total)
  await expect(card(total)).toHaveAttribute('aria-pressed', 'false')
  await page.setViewportSize({ width: 1101, height: 768 })
  await current(total)
  await page.keyboard.press('Home')
  await current(1)
  await expect(card(1)).toHaveAttribute('aria-pressed', 'true')
})
