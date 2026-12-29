import { Buffer } from 'node:buffer'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'
import { chooseReadingSetting, keepReaderToolbarVisible } from './helpers/reading-settings'
import { trackResizeErrors } from './helpers/resize-errors'

test.beforeEach(async ({ page }) => { await isolateLocalVisualSettings(page) })

const reply = (data: unknown) => ({ code: 200, message: 'success', data })

/** 1×1 透明 PNG，仅用于让预览区渲染出可点击的 `<img>`。 */
const TINY_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==',
  'base64',
)

/** 影像档案袋共用的最小 mock：一条带影像地址的扫描记录。 */
async function mockArchivePage(page: import('@playwright/test').Page, scanCount = 1, sjh = '') {
  const scans = Array.from({ length: scanCount }, (_, index) => ({
    id: 93001 + index,
    brxh: `BR-9300${index + 1}`,
    bah: '00009301',
    sjh,
    filename: `synthetic-${index + 1}.png`,
    btype: 3,
    pages: index + 1,
    uploadFlag: 1,
    img_url: `/mock/scan-${index + 1}.png`,
  }))
  await page.route('**/mock/scan-*.png', route => route.fulfill({ status: 200, contentType: 'image/png', body: TINY_PNG }))
  await page.route('**/api/v1/img/search?**', route => route.fulfill({ json: reply(scans) }))
  await page.route('**/api/v1/img/updateImageType/**', route => route.fulfill({ json: reply(null) }))
  await page.route(/\/api\/v1\/search\/patient\/[^/?]+/, route => route.fulfill({
    json: reply({ bah: '00009301', name: '合成患者', department: '合成科室' }),
  }))
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: reply([]) }))
}

/**
 * 影像分类下拉是 teleport 到 body 的 popper，天然拿不到组件里的层叠上下文；
 * 预览工具栏是 `position: fixed; z-index: 3001`，下拉向上展开时后半截会被工具栏盖住、
 * 点不动。这条用例守住「下拉必须浮在工具栏之上且每一项都能命中」。
 */
test('影像分类下拉浮在预览工具栏之上，每一项都可点击', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page)

  await page.goto('/archive?bah=00009301')
  const select = page.locator('.preview-type-select')
  await expect(select).toBeVisible()
  await select.click()
  await expect(page.locator('.el-select__popper.preview-type-popper')).toBeVisible()

  const layers = await page.evaluate(() => {
    const popper = document.querySelector('.el-select__popper.preview-type-popper')
    const toolbar = document.querySelector('.mrr-floating-viewer-toolbar') || document.querySelector('.preview-toolbar')
    if (!popper || !toolbar) {
      return null
    }
    const options = Array.from(popper.querySelectorAll('.el-select-dropdown__item'))
    const wrap = popper.querySelector('.el-select-dropdown__wrap')?.getBoundingClientRect()
    // 只看滚动视口内真正露出来的项：列表可滚动，被裁掉的项命中为空不代表被遮挡
    const visible = options.filter((option) => {
      const rect = option.getBoundingClientRect()
      const center = rect.top + rect.height / 2
      const insideWrap = wrap ? center > wrap.top + 1 && center < wrap.bottom - 1 : true
      return insideWrap && center > 0 && center < window.innerHeight
    })
    // 命中点取左缘 20px，避开 popper 自身箭头所在的底部中点
    const blocked = visible
      .filter((option) => {
        const rect = option.getBoundingClientRect()
        const hit = document.elementFromPoint(rect.left + 20, rect.top + rect.height / 2)
        return !hit || !option.contains(hit)
      })
      .map(option => (option.textContent || '').trim())
    return {
      popperZ: Number(getComputedStyle(popper).zIndex),
      toolbarZ: Number(getComputedStyle(toolbar).zIndex),
      optionCount: options.length,
      checkedCount: visible.length,
      blocked,
    }
  })

  expect(layers).not.toBeNull()
  expect(layers!.optionCount).toBeGreaterThan(1)
  expect(layers!.checkedCount).toBeGreaterThan(1)
  expect(layers!.popperZ).toBeGreaterThan(layers!.toolbarZ)
  expect(layers!.blocked).toEqual([])
})

/**
 * 改分类会先弹「确认分类变更」。这个确认弹窗的 z-index 来自 Element Plus 的自增基数（2000 出头），
 * 而全屏影像查看器是 3000、预览工具栏是 3001——两者都会把弹窗整个盖住，确认按钮点不到。
 * 这条用例守住「确认弹窗必须浮在全屏影像与预览工具栏之上，且遮罩把工具栏一起盖住」。
 */
test('确认分类变更弹窗浮在全屏影像与预览工具栏之上', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page)

  await page.goto('/archive?bah=00009301')
  await expect(page.locator('.single-stage .fit-image')).toBeVisible()
  await page.locator('.single-stage .fit-image').click()
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()

  await page.locator('.preview-type-select').click()
  await page.locator('.el-select__popper.preview-type-popper .el-select-dropdown__item', { hasText: '检验单' }).click()

  const confirmButton = page.locator('.el-dialog .el-button', { hasText: '确认切换' })
  await expect(confirmButton).toBeVisible()

  const layers = await page.evaluate(() => {
    const dialog = document.querySelector('.el-dialog')
    const overlay = dialog?.closest('.el-overlay')
    const viewer = document.querySelector('.el-image-viewer__wrapper')
    const toolbar = document.querySelector('.mrr-floating-viewer-toolbar') || document.querySelector('.preview-toolbar')
    const toolbarRect = toolbar?.getBoundingClientRect()
    const toolbarHit = toolbarRect
      ? document.elementFromPoint(toolbarRect.left + toolbarRect.width / 2, toolbarRect.top + 20)
      : null
    const button = Array.from(document.querySelectorAll('.el-dialog .el-button'))
      .find(item => (item.textContent || '').includes('确认切换'))
    const buttonRect = button?.getBoundingClientRect()
    const buttonHit = buttonRect
      ? document.elementFromPoint(buttonRect.left + buttonRect.width / 2, buttonRect.top + buttonRect.height / 2)
      : null
    return {
      hasDialog: Boolean(dialog),
      overlayZ: Number(overlay ? getComputedStyle(overlay).zIndex : 0),
      viewerZ: Number(viewer ? getComputedStyle(viewer).zIndex : 0),
      toolbarZ: Number(viewer ? getComputedStyle(viewer).zIndex : 0),
      toolbarCovered: toolbarHit ? !toolbar?.contains(toolbarHit) : false,
      buttonHittable: Boolean(button && buttonHit && button.contains(buttonHit)),
    }
  })

  expect(layers.hasDialog).toBe(true)
  expect(layers.overlayZ).toBeGreaterThan(layers.viewerZ)
  expect(layers.overlayZ).toBeGreaterThan(layers.toolbarZ)
  expect(layers.toolbarCovered).toBe(true)
  expect(layers.buttonHittable).toBe(true)

  // 真实点击一次：被遮挡时 Playwright 会因命中元素不符直接失败
  await confirmButton.click()
  await expect(page.locator('.el-dialog')).toHaveCount(0)
  await expect(page.locator('.preview-type-select')).toContainText('检验单')

  // 成功提示同样要压在全屏影像之上，否则改完分类看不到任何反馈
  const toast = page.locator('.el-message', { hasText: '影像类型已更新' })
  await expect(toast).toBeVisible()
  const readToastLayer = () => page.evaluate(() => {
    const element = document.querySelector('.el-message')
    const viewer = document.querySelector('.el-image-viewer__wrapper')
    if (!element || !viewer) {
      return null
    }
    const rect = element.getBoundingClientRect()
    const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2)
    return {
      toastZ: Number(getComputedStyle(element).zIndex),
      viewerZ: Number(getComputedStyle(viewer).zIndex),
      hittable: Boolean(hit && element.contains(hit)),
    }
  })
  // 提示条自上而下入场，动画中途中心点可能还落在视口外。改用轮询等它落位：
  // 固定等待在并发跑（多个 worker 抢 dev server）时会拖到 3 秒后的离场动画，反而假失败。
  await expect.poll(async () => (await readToastLayer())?.hittable ?? false, { timeout: 2500 }).toBe(true)
  const toastLayer = await readToastLayer()
  expect(toastLayer).not.toBeNull()
  expect(toastLayer!.toastZ).toBeGreaterThan(toastLayer!.viewerZ)
})

/** 从 computed 颜色里取 0~1 的亮度，用来判断「亮底深字」还是「深底亮字」。 */
function luminanceOf(color: string) {
  const [r, g, b] = (color.match(/[\d.]+/g) ?? ['0', '0', '0']).slice(0, 3).map(Number)
  return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255
}

/**
 * Element 默认把缩放条、翻页箭头、关闭按钮做成「深灰底 + 白图标」，只在纯黑遮罩上成立；
 * 浅色主题下就像贴了块深色补丁，与页面里其他浮层完全不同语言。
 * 这条用例守住「控件底色与图标都跟随主题」：浅色是亮底深字，暗色是深底亮字。
 */
test('全屏查看的操作控件跟随主题配色，浅色主题下不再是深色块', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page)

  const readControls = () => page.evaluate(() => {
    const read = (selector: string, pseudo?: string) => {
      const element = document.querySelector(selector)
      if (!element) {
        return null
      }
      const style = getComputedStyle(element, pseudo)
      return { background: style.backgroundColor, color: style.color }
    }
    return {
      actions: read('.el-image-viewer__actions', '::before'),
      inner: read('.el-image-viewer__actions__inner'),
      close: read('.el-image-viewer__close'),
      progress: read('.viewer-progress'),
    }
  })

  async function openViewerAs(colorScheme: 'light' | 'dark') {
    // addInitScript 在每次导航前按注册顺序执行，后注册的会覆盖前一次写入的主题
    await page.addInitScript((scheme) => {
      localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { colorScheme: scheme } }))
    }, colorScheme)
    await page.goto('/archive?bah=00009301')
    await page.locator('.single-stage .fit-image').click()
    await expect(page.locator('.el-image-viewer__actions')).toBeVisible()
    return page.evaluate(() => document.documentElement.classList.contains('dark'))
  }

  // 页码必须在胶囊内部，且不能再出现 Element 那个独立漂浮的页码节点
  const readProgressLayout = () => page.evaluate(() => {
    const bar = document.querySelector('.el-image-viewer__actions')
    const progress = document.querySelector('.viewer-progress')
    if (!bar || !progress) {
      return null
    }
    const barRect = bar.getBoundingClientRect()
    const progressRect = progress.getBoundingClientRect()
    return {
      insideBar: Boolean(progress.closest('.el-image-viewer__actions')),
      withinBar: progressRect.top >= barRect.top - 1
        && progressRect.bottom <= barRect.bottom + 1
        && progressRect.left >= barRect.left - 1
        && progressRect.right <= barRect.right + 1,
      legacyFloatingNodes: document.querySelectorAll('.el-image-viewer__progress').length,
    }
  })

  expect(await openViewerAs('light')).toBe(false)
  const light = await readControls()
  // 亮底（白色玻璃）+ 深色图标
  expect(luminanceOf(light.actions!.background)).toBeGreaterThan(0.8)
  expect(luminanceOf(light.inner!.color)).toBeLessThan(0.3)
  expect(luminanceOf(light.close!.background)).toBeGreaterThan(0.8)
  expect(luminanceOf(light.progress!.color)).toBeLessThan(0.6)

  const lightLayout = await readProgressLayout()
  expect(lightLayout).not.toBeNull()
  expect(lightLayout!.insideBar).toBe(true)
  expect(lightLayout!.withinBar).toBe(true)
  expect(lightLayout!.legacyFloatingNodes).toBe(0)

  expect(await openViewerAs('dark')).toBe(true)
  const dark = await readControls()
  // 深底 + 亮色图标
  expect(luminanceOf(dark.actions!.background)).toBeLessThan(0.35)
  expect(luminanceOf(dark.inner!.color)).toBeGreaterThan(0.7)
  expect(luminanceOf(dark.close!.background)).toBeLessThan(0.35)
  expect(luminanceOf(dark.progress!.color)).toBeGreaterThan(0.4)

  const darkLayout = await readProgressLayout()
  expect(darkLayout).not.toBeNull()
  expect(darkLayout!.insideBar).toBe(true)
  expect(darkLayout!.withinBar).toBe(true)
  expect(darkLayout!.legacyFloatingNodes).toBe(0)
})

/**
 * 一张足够大的合成影像，用来判断“点图片”和“点空白”的命中差异。
 */
const LARGE_SVG = '<svg xmlns="http://www.w3.org/2000/svg" width="620" height="860"><rect width="100%" height="100%" fill="#e8c9c9"/><text x="310" y="430" font-size="72" font-family="sans-serif" text-anchor="middle" fill="#333">P1</text></svg>'

/**
 * 全屏看图的两条体验约束：全屏层把背后页面虚化，图片本身不能被虚化；
 * 点图片不关闭、点图片之外的空白关闭（canvas 层原本铺满视口，会把空白点击全吃掉）。
 */
test('全屏查看：背景虚化、点图片不关闭、点空白关闭', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page)
  // 后注册的 route 优先，用它换掉 1×1 占位图，保证图片区域有真实尺寸
  await page.route('**/mock/scan-1.png', route => route.fulfill({
    status: 200,
    contentType: 'image/svg+xml',
    body: LARGE_SVG,
  }))

  await page.goto('/archive?bah=00009301')
  await page.locator('.single-stage .fit-image').click()
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()
  await expect(page.locator('.preview-toolbar')).toBeVisible()

  const maskStyle = await page.evaluate(() => {
    const wrapper = document.querySelector('.el-image-viewer__wrapper')
    const mask = document.querySelector('.el-image-viewer__mask')
    if (!wrapper || !mask) {
      return null
    }
    const wrapperStyle = getComputedStyle(wrapper)
    const maskStyle = getComputedStyle(mask)
    return {
      wrapperBackdrop: wrapperStyle.backdropFilter || wrapperStyle.getPropertyValue('backdrop-filter'),
      fadeToken: wrapperStyle.getPropertyValue('--el-transition-duration').trim(),
      maskBackdrop: maskStyle.backdropFilter || maskStyle.getPropertyValue('backdrop-filter'),
      maskOpacity: maskStyle.opacity,
      maskBackground: maskStyle.backgroundColor,
    }
  })
  expect(maskStyle).not.toBeNull()
  // 虚化必须挂在 wrapper 自己身上：mask 在 wrapper 里面，而 wrapper 淡入时 opacity<1
  // 会成为 backdrop root，挂里面的 blur 整段淡入都采不到背景，
  // 表现就是「图片已经全屏了，背景还清晰，动画结束才突然糊掉」。
  expect(maskStyle!.wrapperBackdrop).toContain('blur')
  expect(maskStyle!.maskBackdrop).not.toContain('blur')
  // 淡入要短到和图片一起出现，不能拖到 blur 生效之后
  expect(maskStyle!.fadeToken).toBe('120ms')
  // 遮罩不能再走半透明（opacity<1 会把虚化结果一起稀释掉）
  expect(maskStyle!.maskOpacity).toBe('1')
  expect(maskStyle!.maskBackground).toContain('0.58')

  // 图片仍压在遮罩之上：中心点命中的必须是 img，否则图片会被一起虚化/压暗
  const imageHit = await page.evaluate(() => {
    const image = document.querySelector('.el-image-viewer__img')
    if (!image) {
      return null
    }
    const rect = image.getBoundingClientRect()
    const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2)
    return { tagName: hit?.tagName ?? '', className: String(hit?.className ?? '') }
  })
  expect(imageHit).not.toBeNull()
  expect(imageHit!.tagName).toBe('IMG')

  // 点图片本身不关闭
  const imageBox = await page.locator('.el-image-viewer__img').boundingBox()
  expect(imageBox).not.toBeNull()
  await page.mouse.click(imageBox!.x + imageBox!.width / 2, imageBox!.y + imageBox!.height / 2)
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()

  // 点图片之外的空白关闭（右侧预览面板的工具条是常驻的，只退全屏层）
  await page.mouse.click(80, 200)
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
})

/**
 * 单页预览的影像必须按原始比例显示。曾经的实现给 fit-height 写死 `height: 100%`，
 * 横版图被 max-width 夹窄后高度不回缩，1600×900 被压成 802×834（纵向拉长约 85%）。
 * 这条用例覆盖「横版 / 竖版 × 适应高度 / 适应宽度」四种组合。
 */
function aspectSvg(width: number, height: number) {
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}"><rect width="100%" height="100%" fill="#dfe7f3"/><rect x="4" y="4" width="${width - 8}" height="${height - 8}" fill="none" stroke="#3b6ea5" stroke-width="6"/></svg>`
}

async function measurePreviewImage(page: import('@playwright/test').Page) {
  return page.evaluate(() => {
    const image = document.querySelector('.single-stage .fit-image') as HTMLImageElement | null
    const stage = document.querySelector('.single-stage')
    if (!image || !stage) {
      return null
    }
    const rect = image.getBoundingClientRect()
    const stageRect = stage.getBoundingClientRect()
    const style = getComputedStyle(image)
    const stageStyle = getComputedStyle(stage)
    return {
      naturalRatio: image.naturalWidth / image.naturalHeight,
      boxRatio: rect.width / rect.height,
      objectFit: style.objectFit,
      boxWidth: rect.width,
      boxHeight: rect.height,
      innerWidth: stageRect.width - Number.parseFloat(stageStyle.paddingLeft) - Number.parseFloat(stageStyle.paddingRight),
      innerHeight: stageRect.height - Number.parseFloat(stageStyle.paddingTop) - Number.parseFloat(stageStyle.paddingBottom),
    }
  })
}

test('单页预览的影像按原始比例显示，横版不被压扁、竖版不被拉长', async ({ page }) => {
  await mockArchivePage(page)
  let natural = { width: 1600, height: 900 }
  await page.route('**/mock/scan-1.png', route => route.fulfill({
    status: 200,
    contentType: 'image/svg+xml',
    body: aspectSvg(natural.width, natural.height),
  }))

  await page.goto('/archive?bah=00009301')

  for (const fitMode of ['height', 'width']) {
    for (const size of [{ width: 1600, height: 900 }, { width: 900, height: 1600 }]) {
      natural = size
      await page.evaluate((mode) => {
        localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveFitMode: mode }))
      }, fitMode)
      await page.reload()
      await expect(page.locator('.single-stage .fit-image')).toBeVisible()
      // 等图片解码完，naturalWidth 才有真实值
      await expect
        .poll(async () => (await measurePreviewImage(page))?.naturalRatio ?? 0)
        .toBeCloseTo(size.width / size.height, 2)

      const measured = await measurePreviewImage(page)
      expect(measured).not.toBeNull()
      // 要么尺寸盒比例就是原图比例，要么由 object-fit: contain 兜住画面比例，二者至少满足一个
      const boxMatchesNatural = Math.abs(measured!.boxRatio - measured!.naturalRatio) / measured!.naturalRatio < 0.02
      expect(measured!.objectFit === 'contain' || boxMatchesNatural).toBe(true)
      // 图片完整落在容器内，不因等比而被裁掉
      expect(measured!.boxWidth).toBeLessThanOrEqual(measured!.innerWidth + 1)
      expect(measured!.boxHeight).toBeLessThanOrEqual(measured!.innerHeight + 1)
    }
  }
})

/**
 * 全景平铺模式没有右侧预览面板，点开大图后原先只剩 Element 自带的进度条，
 * 改不了分类、翻不了页、也选不中。这条用例守住「平铺全屏里同样挂着分类 + 翻页 + 选中工具条，
 * 且工具条压在全屏影像之上可点」。
 */
test('平铺模式下的全屏查看同样带分类切换、翻页与选中工具条', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page, 2)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' }))
  })

  await page.goto('/archive?bah=00009301')
  await expect(page.locator('.archive-wall')).toBeVisible()

  await page.locator('.archive-wall-image-stage').first().click()
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await page.keyboard.press('Space')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()

  // 工具条整体压在全屏影像之上，分类下拉、翻页、选中都可命中
  const toolbar = page.locator('.preview-toolbar')
  await expect(toolbar).toBeVisible()
  await expect(toolbar.locator('.preview-type-select')).toBeVisible()
  const toolbarLayer = await page.evaluate(() => {
    const bar = document.querySelector('.preview-toolbar')
    const viewer = document.querySelector('.el-image-viewer__wrapper')
    if (!bar || !viewer) {
      return null
    }
    const rect = bar.getBoundingClientRect()
    const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2)
    return {
      toolbarZ: Number(getComputedStyle(bar).zIndex),
      viewerZ: Number(getComputedStyle(viewer).zIndex),
      hittable: Boolean(hit && bar.contains(hit)),
      unified: viewer.contains(bar) && Boolean(bar.closest('.mrr-floating-viewer-toolbar')),
    }
  })
  expect(toolbarLayer).not.toBeNull()
  expect(toolbarLayer!.unified).toBe(true)
  expect(toolbarLayer!.hittable).toBe(true)

  // 平铺模式与右侧预览面板共用同一份底部工具条：页码在胶囊内部，跟着当前影像走
  const viewerProgress = page.locator('.el-image-viewer__actions .viewer-progress')
  await expect(viewerProgress).toHaveText('1 / 2')

  // 翻页：键盘方向键交给全屏查看器，一次只走一张（页面级 keydown 不能重复处理）
  const firstCard = page.locator('.archive-wall-card').nth(0)
  const secondCard = page.locator('.archive-wall-card').nth(1)
  await expect(firstCard).toHaveClass(/active/)
  await page.keyboard.press('ArrowRight')
  await expect(secondCard).toHaveClass(/active/)
  await page.keyboard.press('ArrowLeft')
  await expect(firstCard).toHaveClass(/active/)

  // 工具条上的翻页按钮同样驱动全屏查看器与卡片选中态
  await toolbar.getByRole('button', { name: '下一张影像' }).click()
  await expect(secondCard).toHaveClass(/active/)
  await expect(viewerProgress).toHaveText('2 / 2')
  await expect(toolbar.getByRole('button', { name: '下一张影像' })).toBeDisabled()

  // 选中：工具条上的「P2 选中」直接操作当前查看的这张
  const selectButton = toolbar.locator('.viewer-selection-action')
  await expect(selectButton).toHaveAttribute('aria-label', 'P2 选中')
  await selectButton.click()
  await expect(secondCard).toHaveClass(/checked/)
  await expect(selectButton).toHaveAttribute('aria-pressed', 'true')

  // 分类下拉：teleport 到 body 后仍要浮在工具条之上，选中项能点
  await toolbar.locator('.preview-type-select').click()
  const popper = page.locator('.el-select__popper.preview-type-popper')
  await expect(popper).toBeVisible()
  const popperZ = await page.evaluate(() => Number(getComputedStyle(document.querySelector('.el-select__popper.preview-type-popper')!).zIndex))
  expect(popperZ).toBeGreaterThan(toolbarLayer!.viewerZ)
  await popper.locator('.el-select-dropdown__item', { hasText: '检验单' }).click()

  const confirmButton = page.locator('.el-dialog .el-button', { hasText: '确认切换' })
  await expect(confirmButton).toBeVisible()
  await confirmButton.click()
  await expect(toolbar.locator('.preview-type-select')).toContainText('检验单')
})

test('平铺模式隐藏页码和分类后仍可勾选影像', async ({ page }) => {
  await mockArchivePage(page)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
      archiveLayoutMode: 'wall',
      archiveWallShowMeta: false,
    }))
  })
  await page.goto('/archive?bah=00009301')

  const card = page.locator('.archive-wall-card').first()
  await expect(card.locator('.archive-wall-meta strong, .archive-wall-meta > span')).toHaveCount(0)
  await card.hover()
  await card.getByRole('button', { name: '选择第 1 张影像', exact: true }).click({ timeout: 3000 })
  await expect(card.getByRole('button', { name: '取消选择第 1 张影像', exact: true })).toHaveAttribute('aria-pressed', 'true')
})

test('全屏分类确认期间切换影像时取消本次修改', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page, 2)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' }))
  })
  const updates: { path: string, btype: number }[] = []
  await page.route('**/api/v1/img/updateImageType/**', async (route) => {
    updates.push({
      path: new URL(route.request().url()).pathname,
      btype: route.request().postDataJSON().btype,
    })
    await route.fulfill({ json: reply(null) })
  })
  await page.goto('/archive?bah=00009301')

  await page.locator('.archive-wall-image-stage').first().click()
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await page.keyboard.press('Space')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()
  await page.locator('.preview-type-select').click()
  await page.locator('.el-select__popper.preview-type-popper .el-select-dropdown__item', { hasText: '检验单' }).click()

  const confirmButton = page.getByRole('button', { name: '确认切换' })
  await expect(confirmButton).toBeVisible()
  await page.keyboard.press('ArrowRight')
  await expect(page.locator('.viewer-progress')).toHaveText('2 / 2')
  await confirmButton.click()

  await expect(page.locator('.el-message')).toBeVisible()
  expect(updates).toEqual([])
  await expect(page.locator('.el-message')).toContainText('当前影像已切换，请重新确认分类')
  await expect(page.locator('.preview-type-select')).toContainText('手术记录')
})

test('平铺模式紧凑卡片保持比例、选中与全屏操作', async ({ page }, testInfo) => {
  await keepReaderToolbarVisible(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await mockArchivePage(page, 4)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
      archiveLayoutMode: 'wall',
      archiveWallCardWidth: 160,
      archiveWallDensity: 'compact',
    }))
  })
  await page.goto('/archive?bah=00009301')
  const card = page.locator('.archive-wall-card').first()
  const stage = card.locator('.archive-wall-image-stage')
  await expect(stage).toBeVisible()
  const geometry = await stage.boundingBox()
  expect(geometry!.height / geometry!.width).toBeCloseTo(4 / 3, 1)
  expect(geometry!.height).toBeLessThan(320)
  await page.locator('.archive-wall').screenshot({ path: testInfo.outputPath('compact-wall.png'), animations: 'disabled' })
  await stage.click()
  await expect(card).toHaveAttribute('aria-pressed', 'false')
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await page.keyboard.press('Space')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()
  await page.keyboard.press('ArrowRight')
  await expect(page.locator('.viewer-progress')).toHaveText('2 / 4')
  await page.keyboard.press('Escape')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeHidden()
  await expect(page.locator('.archive-wall-card').nth(1)).toHaveClass(/active/)
})

test('全景平铺完整容纳不同纵横比影像，工具栏整体悬浮且不遮挡最后一张', async ({ page }, info) => {
  const resizeErrors = await trackResizeErrors(page)
  const shelf = '00009301'.padStart(36, '0')
  await mockArchivePage(page, 18, shelf)
  await page.route('**/mock/scan-*.png', (route) => {
    const index = Number(route.request().url().match(/scan-(\d+)\.png/)?.[1])
    const [width, height] = [[595, 842], [40, 160], [160, 40]][(index - 1) % 3]
    return route.fulfill({
      contentType: 'image/svg+xml',
      body: `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}"><rect width="100%" height="100%" fill="white"/><rect x="2" y="2" width="${width - 4}" height="${height - 4}" fill="none" stroke="green" stroke-width="2"/></svg>`,
    })
  })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
    archiveLayoutMode: 'wall',
    archiveWallCardWidth: 240,
    archiveWallDensity: 'comfortable',
  })))
  await page.goto('/archive?bah=00009301')
  const wall = page.locator('.archive-wall')
  const toolbar = page.locator('.archive-wall-toolbar')
  const cards = wall.locator('.archive-wall-card')
  await expect(cards).toHaveCount(18)
  await expect(toolbar).toContainText(shelf)
  for (const width of [1440, 1101, 1100, 760, 390]) {
    await page.setViewportSize({ width, height: 900 })
    await wall.evaluate((el) => { el.scrollTop = 0 })
    for (const index of [0, 1, 2]) {
      const img = cards.nth(index).locator('img')
      await img.scrollIntoViewIfNeeded()
      await expect.poll(() => img.evaluate(el => (el as HTMLImageElement).naturalWidth)).toBeGreaterThan(0)
      const geometry = await img.evaluate((el) => {
        const image = el as HTMLImageElement
        const a = image.getBoundingClientRect()
        const b = image.parentElement!.getBoundingClientRect()
        return {
          inside: a.left >= b.left - 1 && a.top >= b.top - 1 && a.right <= b.right + 1 && a.bottom <= b.bottom + 1,
          width: a.width,
          height: a.height,
          stageWidth: b.width,
          stageHeight: b.height,
          fit: getComputedStyle(image).objectFit,
        }
      })
      expect(geometry.inside).toBe(true)
      expect(geometry.width).toBeCloseTo(geometry.stageWidth, 0)
      expect(geometry.height).toBeCloseTo(geometry.stageHeight, 0)
      if (index === 0) { expect(geometry.stageHeight / geometry.stageWidth).toBeCloseTo(4 / 3, 2) }
      else if (index === 1) { expect(geometry.stageHeight).toBeLessThanOrEqual(720) }
      else { expect(geometry.stageWidth / geometry.stageHeight).toBeCloseTo(4, 1) }
      expect(geometry.fit).toBe('contain')
    }
    await expect.poll(() => toolbar.evaluate((el) => {
      const controls = [...el.querySelectorAll('.el-button, .el-select__wrapper, .archive-wall-selected-count')]
      const heights = controls.map(node => node.getBoundingClientRect().height)
      const outer = el.getBoundingClientRect()
      const wallRect = el.previousElementSibling!.getBoundingClientRect()
      const sameRow = (selector: string) => {
        const tops = [...el.querySelectorAll(selector)].map(node => node.getBoundingClientRect().top)
        return tops.length > 1 && Math.max(...tops) - Math.min(...tops) <= 1
      }
      return {
        equal: Math.max(...heights) - Math.min(...heights) <= 1,
        aligned: sameRow('.archive-selection-actions button')
          && sameRow('.archive-wall-toolbar-controls .el-select__wrapper, .archive-wall-toolbar-controls button, .archive-wall-settings-trigger'),
        floating: outer.bottom < wallRect.bottom && outer.top > wallRect.top && wallRect.bottom <= window.innerHeight + 1,
        inside: controls.every((node) => {
          const r = node.getBoundingClientRect()
          return r.left >= outer.left - 1 && r.right <= outer.right + 1 && r.top >= outer.top - 1 && r.bottom <= outer.bottom + 1
        }),
      }
    })).toEqual({ equal: true, aligned: true, floating: true, inside: true })
    const top = await toolbar.evaluate(el => el.getBoundingClientRect().top)
    await cards.nth(2).press('End')
    await expect(cards.last()).toBeFocused()
    await expect.poll(() => cards.last().evaluate(el => el.getBoundingClientRect().bottom)).toBeLessThanOrEqual(top)
    expect(await toolbar.evaluate(el => el.getBoundingClientRect().top)).toBeCloseTo(top, 0)
    await page.screenshot({ path: info.outputPath(`wall-${width}.png`) })
  }
  expect(resizeErrors).toEqual([])
})

test('不支持图片比例属性时平铺卡片仍保持尺寸和操作', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await mockArchivePage(page, 3)
  await page.route('**/mock/scan-*.png', (route) => {
    const url = route.request().url()
    if (url.endsWith('scan-3.png')) {
      return route.fulfill({ status: 404 })
    }
    const [width, height] = url.endsWith('scan-1.png') ? [40, 160] : [160, 40]
    return route.fulfill({
      contentType: 'image/svg+xml',
      body: `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}"><rect width="100%" height="100%" fill="gray"/></svg>`,
    })
  })
  let interceptedStyle = false
  await page.route(url => url.pathname.endsWith('/ArchiveWall.vue') && url.searchParams.get('type') === 'style', async (route) => {
    const response = await route.fetch()
    const source = await response.text()
    expect(source).toContain('aspect-ratio: 3 / 4;')
    // 模拟旧引擎忽略 aspect-ratio，并让组件自身的不支持回退生效。
    const body = source
      .replace('aspect-ratio: 3 / 4;', 'aspect-ratio: auto;')
      .replace('@supports not (aspect-ratio: 3 / 4)', '@supports (display: block)')
    interceptedStyle = true
    await route.fulfill({ response, body })
  })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({
    archiveLayoutMode: 'wall',
    archiveWallCardWidth: 160,
    archiveWallDensity: 'compact',
  })))

  await page.goto('/archive?bah=00009301')
  const stages = page.locator('.archive-wall-image-stage')
  await expect(stages).toHaveCount(3)
  await expect(stages.nth(2).locator('.archive-wall-placeholder')).toBeVisible()
  expect(interceptedStyle).toBe(true)
  for (let index = 0; index < 3; index++) {
    const stage = await stages.nth(index).boundingBox()
    const child = await stages.nth(index).locator(':scope > *').boundingBox()
    expect(stage).not.toBeNull()
    expect(child).not.toBeNull()
    if (index === 2) { expect(stage!.height / stage!.width).toBeCloseTo(4 / 3, 2) }
    else if (index === 0) { expect(stage!.height).toBeLessThanOrEqual(720) }
    else { expect(stage!.width / stage!.height).toBeCloseTo(4, 1) }
    expect(child!.width).toBeCloseTo(stage!.width, 0)
    expect(child!.height).toBeCloseTo(stage!.height, 0)
  }
  const placeholder = stages.nth(2).locator('.archive-wall-placeholder')
  const stageBox = await stages.nth(2).boundingBox()
  const iconBox = await placeholder.locator('svg').boundingBox()
  const retry = placeholder.getByRole('button', { name: '重试', exact: true })
  const retryBox = await retry.boundingBox()
  expect(Math.abs((iconBox!.y + retryBox!.y + retryBox!.height) / 2 - (stageBox!.y + stageBox!.height / 2))).toBeLessThan(2)
  const current = await page.locator('.archive-wall-card.active').getAttribute('aria-label')
  await retry.click()
  await expect(placeholder).toBeVisible()
  await expect(page.locator('.archive-wall-card.active')).toHaveAttribute('aria-label', current!)

  await stages.first().click()
  await page.keyboard.press('Space')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeHidden()
})

test('列表复选框可辨认且全屏工具栏键盘操作与窄屏布局独立', async ({ page }, testInfo) => {
  await keepReaderToolbarVisible(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({ app: { themePalette: 'mrr', colorScheme: 'light', enableMotion: false }, layout: { enableMobileAdaptation: true } })))
  await mockArchivePage(page, 3)
  await page.goto('/archive?bah=00009301')
  await page.getByRole('button', { name: '更多显示设置' }).click()
  await chooseReadingSetting(page, '缩略图展示', '列表')
  await expect(page.locator('.thumb-strip')).toHaveClass(/\blist\b/)
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  const check = page.getByRole('checkbox', { name: '勾选第 1 张影像' })
  await expect(check).toBeVisible()
  await expect(page.locator('.thumb-strip')).toHaveClass(/\blist\b/)
  await expect.poll(() => check.evaluate(el => getComputedStyle(el).borderColor)).not.toBe('rgba(255, 255, 255, 0.85)')
  await check.focus()
  await check.press('Space')
  await expect(check).toHaveAttribute('aria-checked', 'true')
  await page.locator('.single-stage .fit-image').click()
  const viewer = page.locator('.el-image-viewer__wrapper')
  const fit = viewer.getByRole('button', { name: '按原始尺寸查看' })
  await fit.focus()
  await fit.press('Enter')
  await expect(viewer.getByRole('button', { name: '适应窗口' })).toBeVisible()
  await expect(viewer).toBeVisible()
  await viewer.getByRole('button', { name: '放大', exact: true }).press('Space')
  await expect(viewer).toBeVisible()
  await page.setViewportSize({ width: 375, height: 900 })
  const controls = viewer.locator('.el-image-viewer__actions')
  await expect.poll(async () => {
    const a = await controls.boundingBox()
    const b = await page.locator('.preview-toolbar').boundingBox()
    return !!a && !!b && a.x >= 0 && a.y >= 0 && a.x + a.width <= 375 && a.y + a.height <= 900
      && b.x >= a.x - 1 && b.y >= a.y - 1 && b.x + b.width <= a.x + a.width + 1 && b.y + b.height <= a.y + a.height + 1
  }).toBe(true)
  await page.screenshot({ path: testInfo.outputPath('viewer-narrow.png'), animations: 'disabled' })
  await page.keyboard.press('Escape')
  await expect(viewer).toBeHidden()
})

test('中等宽度保持缩略图与原图并排，窄屏回到纵向阅读', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 1000, height: 900 })
  await page.goto('/archive?bah=00800001')
  const thumbs = page.locator('.viewer-layout')
  const preview = page.locator('.preview-panel')
  await expect(thumbs).toBeVisible()
  await expect(preview).toBeVisible()
  await expect(thumbs.locator('.thumb-item').first()).toBeVisible()
  await expect(preview.locator('.fit-image')).toBeVisible()
  await expect.poll(() => preview.locator('.fit-image').evaluate((img: HTMLImageElement) => img.naturalWidth)).toBeGreaterThan(0)
  await expect.poll(async () => {
    const a = await thumbs.boundingBox()
    const b = await preview.boundingBox()
    return !!a && !!b && Math.abs(a.y - b.y) < 2 && a.x + a.width <= b.x && b.width > 400
  }).toBe(true)
  await expect(page.locator('.archive-page .el-loading-mask:visible')).toHaveCount(0)
  await expect.poll(async () => {
    const a = await page.locator('.patient-card').boundingBox()
    const b = await page.locator('.type-bar').boundingBox()
    const c = await preview.boundingBox()
    return !!a && !!b && !!c && Math.abs(a.y - b.y) < 2 && a.x + a.width <= b.x && c.y < 510
  }).toBe(true)
  const type = page.locator('.type-tab-entry').filter({ hasText: '手术记录' })
  const filter = type.getByRole('button')
  const check = type.getByRole('checkbox')
  await expect(filter).toHaveAttribute('aria-pressed', 'false')
  await check.focus()
  await check.press('Space')
  await expect(check).toBeChecked()
  await expect(filter).toHaveAttribute('aria-pressed', 'false')
  await filter.focus()
  await filter.press('Enter')
  await expect(filter).toHaveAttribute('aria-pressed', 'true')
  await expect(check).toBeChecked()
  await page.screenshot({ path: testInfo.outputPath('reading-medium.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 375, height: 900 })
  await expect.poll(async () => {
    const a = await thumbs.boundingBox()
    const b = await preview.boundingBox()
    return !!a && !!b && a.y + a.height <= b.y
  }).toBe(true)
})

test('大病案列表复用虚拟滚动，远距定位与勾选保持独立', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/archive?bah=00800999')
  await page.getByRole('button', { name: '更多显示设置' }).click()
  await chooseReadingSetting(page, '缩略图展示', '列表')
  await expect(page.locator('.thumb-strip')).toHaveClass(/\blist\b/)
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  const list = page.locator('.thumb-strip')
  await expect(list).toHaveClass(/is-virtual/)
  await expect(list.locator('.thumb-item').first()).toBeVisible()
  const position = page.getByRole('button', { name: '编辑当前影像序号' })
  const jump = page.getByRole('textbox', { name: '前往影像序号' })
  await position.click()
  await jump.fill('600')
  await jump.press('Enter')
  const last = list.getByRole('button', { name: /^第 600 张影像，/ })
  await expect(last).toHaveAttribute('aria-current', 'true')
  await expect(page.locator('.single-stage .fit-image')).toHaveAttribute('alt', '第 600 张影像')
  const renderedRows = await list.locator('.thumb-item').count()
  expect(renderedRows).toBeLessThan(60)
  await testInfo.attach('rendered-rows', { body: JSON.stringify({ total: 600, renderedRows }), contentType: 'application/json' })
  const check = list.getByRole('checkbox', { name: '勾选第 600 张影像' })
  await check.click()
  await expect(check).toHaveAttribute('aria-checked', 'true')
  await position.click()
  await jump.fill('1')
  await jump.press('Enter')
  await expect(list.getByRole('button', { name: /^第 1 张影像，/ })).toHaveAttribute('aria-current', 'true')
  await position.click()
  await jump.fill('600')
  await jump.press('Enter')
  await expect(check).toHaveAttribute('aria-checked', 'true')
  await expect(last).toBeVisible()
  await expect.poll(() => page.locator('.single-stage .fit-image').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBeGreaterThan(0)
  await page.screenshot({ path: testInfo.outputPath('virtual-list.png'), animations: 'disabled' })
})

test('顶部序号内联跳转，非法值和取消不会切图或勾选', async ({ page }, info) => {
  await page.goto('/archive?bah=00800999')
  const position = page.locator('.archive-header .archive-image-position')
  const button = position.getByRole('button', { name: '编辑当前影像序号' })
  const input = position.getByRole('textbox', { name: '前往影像序号' })
  await expect(position).toHaveText('1 / 600 张')
  await expect(page.locator('.thumb-navigation,.thumb-jump')).toHaveCount(0)
  await button.click()
  await expect(input).toBeFocused()
  await input.fill('59')
  await input.press('Enter')
  await expect(position).toHaveText('59 / 600 张')
  await expect(page.locator('.single-stage .fit-image')).toHaveAttribute('alt', '第 59 张影像')
  await expect(page.locator('.thumb-item[aria-current="true"]')).toHaveAttribute('aria-label', /^第 59 张影像，/)
  await expect(page.locator('.archive-selection-actions')).toContainText('已选 0 张')
  await button.click()
  await input.fill('601')
  await input.press('Enter')
  await expect(input).toHaveAttribute('aria-invalid', 'true')
  await input.press('Escape')
  await expect(position).toHaveText('59 / 600 张')
  await expect(button).toBeFocused()
  await button.click()
  await input.fill('1')
  await page.getByRole('heading', { name: '住院病案', exact: true }).click()
  await expect(position).toHaveText('59 / 600 张')
  await page.screenshot({ path: info.outputPath('header-desktop.png') })
  await page.setViewportSize({ width: 375, height: 900 })
  await expect(position).toBeVisible()
  await expect.poll(() => position.evaluate(el => el.getBoundingClientRect().right <= innerWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('header-mobile.png') })
})

test('URL影像定位及分类刷新不重复查询病案', async ({ page }) => {
  let searches = 0
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.endsWith('/api/v1/img/search')) {
      searches++
    }
  })
  await page.goto('/archive?bah=00800999&page=59')
  const position = page.locator('.archive-image-position')
  await expect(position).toHaveText('59 / 600 张')
  await expect(page.locator('.single-stage .fit-image')).toHaveAttribute('alt', '第 59 张影像')
  const initialSearches = searches
  await position.getByRole('button').click()
  await position.getByRole('textbox').fill('125')
  await position.getByRole('textbox').press('Enter')
  await expect(page).toHaveURL(/page=125/)
  expect(searches).toBe(initialSearches)
  await page.reload()
  await expect(position).toHaveText('125 / 600 张')
  await page.locator('.type-tab-entry').filter({ hasText: '手术记录' }).getByRole('button').click()
  await expect(position).toHaveText('1 / 150 张')
  await position.getByRole('button').click()
  await position.getByRole('textbox').fill('12')
  await position.getByRole('textbox').press('Enter')
  await expect.poll(() => new URL(page.url()).searchParams.get('page')).toBe('12')
  await expect.poll(() => new URL(page.url()).searchParams.get('type')).toBe('3')
  await page.reload()
  await expect(position).toHaveText('12 / 150 张')
  await page.goto('/archive?bah=00800002&page=999999')
  await expect(position).toHaveText('6 / 6 张')
  await page.goto('/archive?bah=00800002&page=invalid')
  await expect(position).toHaveText('1 / 6 张')
  await page.goto('/archive?bah=00800002&page=1&type=99')
  await expect(position).toHaveText('1 / 6 张')
})

test('鼠标翻页后恢复阅读快捷键，键盘聚焦按钮仍原生激活', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await page.goto('/archive?bah=00800001')
  const reader = page.getByRole('region', { name: '影像阅读区域' })
  const toolbar = page.locator('.preview-toolbar')
  const next = toolbar.getByRole('button', { name: '下一张影像' })
  const prev = toolbar.getByRole('button', { name: '上一张影像' })
  const position = page.locator('.archive-image-position')
  await expect(position).toHaveText('1 / 14 张')
  await next.click()
  await expect(reader).toBeFocused()
  await expect(position).toHaveText('2 / 14 张')
  await page.keyboard.press('Enter')
  await expect(position).toHaveText('2 / 14 张')
  await expect(page.getByRole('checkbox', { name: '勾选第 2 张影像' })).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('ArrowRight')
  await expect(position).toHaveText('3 / 14 张')
  await expect(reader).toBeFocused()
  await expect(reader).toHaveCSS('outline-style', 'none')
  await expect(reader).toHaveAttribute('data-mrr-reader-handoff', '')
  await toolbar.getByRole('button', { name: 'P3 选中', exact: true }).click()
  await expect(reader).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(toolbar.getByRole('button', { name: 'P3 已选', exact: true })).toBeVisible()
  await page.keyboard.press('Shift+Enter')
  await expect(toolbar.getByRole('button', { name: 'P3 选中', exact: true })).toBeVisible()
  await prev.click()
  await expect(reader).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('checkbox', { name: '勾选第 2 张影像' })).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Shift+Enter')
  await expect(page.getByRole('checkbox', { name: '勾选第 2 张影像' })).toHaveAttribute('aria-checked', 'false')
  await prev.focus()
  await page.keyboard.press('Tab')
  await expect(toolbar.locator('.viewer-page-button')).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(next).toBeFocused()
  await expect(reader).not.toHaveAttribute('data-mrr-reader-handoff', '')
  expect(await next.evaluate(el => el.matches(':focus-visible'))).toBe(true)
  await next.press('Enter')
  await expect(position).toHaveText('3 / 14 张')
  await expect(next).toBeFocused()
  await expect(page.getByRole('checkbox', { name: '勾选第 3 张影像' })).toHaveAttribute('aria-checked', 'false')
  await position.getByRole('button').click()
  await position.getByRole('textbox').fill('5')
  await position.getByRole('textbox').press('Enter')
  await expect(position).toHaveText('5 / 14 张')
  await expect(page.getByRole('checkbox', { name: '勾选第 5 张影像' })).toHaveAttribute('aria-checked', 'false')
})

test('鼠标分类和全屏工具栏翻页后阅读快捷键仍有效', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await page.goto('/archive?bah=00800999')
  const reader = page.getByRole('region', { name: '影像阅读区域' })
  const position = page.locator('.archive-image-position')
  await expect(position).toHaveText('1 / 600 张')
  await page.locator('.type-tab-entry').filter({ hasText: '手术记录' }).getByRole('button').click()
  await expect(reader).toBeFocused()
  await expect(position).toHaveText('1 / 150 张')
  await page.keyboard.press('ArrowRight')
  await expect(position).toHaveText('2 / 150 张')
  await expect(reader.getByRole('button', { name: '全屏', exact: true })).toBeEnabled()
  await page.keyboard.press('Space')
  const viewer = page.locator('.el-image-viewer__wrapper')
  await expect(viewer).toBeVisible()
  await page.getByRole('button', { name: '下一张影像', exact: true }).click()
  await expect(viewer).toBeFocused()
  await expect(position).toHaveText('3 / 150 张')
  await expect(viewer.locator('.viewer-selection-action')).toBeEnabled()
  await page.keyboard.press('Enter')
  await expect(position).toHaveText('3 / 150 张')
  await expect(page.getByRole('checkbox', { name: '勾选第 3 张影像' })).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('ArrowLeft')
  await expect(position).toHaveText('2 / 150 张')
  await expect(viewer).toHaveCSS('outline-style', 'none')
  await page.keyboard.press('Escape')
  await expect(viewer).toBeHidden()
  await expect(position).toHaveText('2 / 150 张')
})

test('缩略图预览与键盘焦点使用同一描边，连续切换后无残留', async ({ page }, info) => {
  await page.goto('/archive?bah=00800001&page=5')
  const reader = page.getByRole('region', { name: '影像阅读区域' })
  const cards = page.locator('.thumb-item')
  const position = page.locator('.archive-image-position')
  const active = page.locator('.thumb-item.active')
  const ring = (index: number) => cards.nth(index).evaluate(el => getComputedStyle(el, '::before').opacity)
  await cards.nth(4).click()
  await expect(reader).toBeFocused()
  await page.keyboard.press('ArrowRight')
  await expect(position).toHaveText('6 / 14 张')
  await expect(active).toHaveCount(1)
  await expect.poll(() => ring(4)).toBe('0')
  await expect.poll(() => ring(5)).toBe('1')
  await expect(cards.nth(4)).toHaveCSS('outline-style', 'none')
  await expect(active).toHaveCSS('box-shadow', 'none')
  expect(await active.evaluate(el => getComputedStyle(el, '::before').transitionDuration)).toBe('0s')
  expect(await active.evaluate(el => getComputedStyle(el.querySelector('img')!).animationName)).toBe('none')
  await expect(page.locator('.single-stage .fit-image')).toHaveCSS('animation-name', 'none')
  await page.keyboard.press('ArrowRight')
  await page.keyboard.press('ArrowLeft')
  await page.keyboard.press('ArrowRight')
  await expect(position).toHaveText('7 / 14 张')
  await expect.poll(() => ring(6)).toBe('1')
  await expect.poll(() => ring(5)).toBe('0')
  await expect(active).toHaveCount(1)
  await cards.nth(6).focus()
  await page.keyboard.press('ArrowLeft')
  await expect(cards.nth(5)).toBeFocused()
  await expect(cards.nth(5)).toHaveAttribute('aria-current', 'true')
  await expect.poll(() => ring(6)).toBe('0')
  await expect.poll(() => ring(5)).toBe('1')
  await expect(cards.nth(5)).toHaveCSS('outline-style', 'none')
  await page.keyboard.press('Enter')
  await expect(cards.nth(5).getByRole('checkbox')).toHaveAttribute('aria-checked', 'true')
  await page.screenshot({ path: info.outputPath('unified-thumbnail-ring.png') })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect.poll(() => cards.nth(5).evaluate(el => getComputedStyle(el, '::before').transitionDuration)).toMatch(/^(0s|0\.001s)$/)
  await page.keyboard.press('ArrowRight')
  await expect(cards.nth(6)).toBeFocused()
  await expect.poll(() => ring(6)).toBe('1')
  await expect.poll(() => ring(5)).toBe('0')
})

test('列表内可见影像切换不触发额外滚动', async ({ page }) => {
  await page.goto('/archive?bah=00800999')
  await page.getByRole('button', { name: '更多显示设置' }).click()
  await chooseReadingSetting(page, '缩略图展示', '列表')
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  const list = page.locator('.thumb-strip')
  await expect(list).toHaveClass(/is-virtual/)
  const second = list.getByRole('button', { name: /^第 2 张影像，/ })
  const third = list.getByRole('button', { name: /^第 3 张影像，/ })
  await second.click()
  const before = await list.evaluate(el => el.scrollTop)
  await page.keyboard.press('ArrowRight')
  await expect(third).toHaveAttribute('aria-current', 'true')
  await expect(page).toHaveURL(/page=3/)
  await expect.poll(() => list.evaluate(el => el.scrollTop)).toBe(before)
})

test('开放阅读区只保留分栏竖线，直接点击空白后按键不出现外框', async ({ page }, info) => {
  await page.goto('/archive?bah=00800999&page=175')
  const reader = page.getByRole('region', { name: '影像阅读区域' })
  const stage = reader.locator('.inline-image-viewport')
  const thumbs = page.locator('.thumb-strip')
  const split = page.locator('.viewer-layout')
  const divider = (side: '::before' | '::after') => split.evaluate((el, pseudo) => {
    const style = getComputedStyle(el, pseudo)
    return { display: style.display, width: style.width, background: style.backgroundColor }
  }, side)
  await expect(stage.locator('.fit-image')).toBeVisible()
  await expect(thumbs).toHaveCSS('border-top-width', '0px')
  await expect(stage).toHaveCSS('border-left-width', '0px')
  for (const side of ['::before', '::after'] as const) {
    const line = await divider(side)
    expect(line.display).not.toBe('none')
    expect(line.width).toBe('1px')
    expect(line.background).not.toBe('rgba(0, 0, 0, 0)')
  }
  await stage.click({ position: { x: 8, y: 8 } })
  await page.keyboard.press('ArrowRight')
  await expect(reader).toBeFocused()
  await expect(reader).toHaveCSS('outline-style', 'none')
  await expect(page.locator('.archive-image-position')).toHaveText('176 / 600 张')
  await page.keyboard.press('Enter')
  await expect(page.getByRole('checkbox', { name: '勾选第 176 张影像' })).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Enter')
  await expect(page.getByRole('checkbox', { name: '勾选第 176 张影像' })).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Shift+Enter')
  await expect(page.getByRole('checkbox', { name: '勾选第 176 张影像' })).toHaveAttribute('aria-checked', 'false')
  await page.screenshot({ path: info.outputPath('open-desktop.png') })
  await page.setViewportSize({ width: 1000, height: 900 })
  await expect.poll(async () => (await divider('::before')).display).toBe('none')
  await expect.poll(async () => (await divider('::after')).display).not.toBe('none')
  await page.setViewportSize({ width: 375, height: 900 })
  await expect.poll(async () => (await divider('::after')).display).toBe('none')
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.emulateMedia({ forcedColors: 'active' })
  await stage.click({ position: { x: 8, y: 8 } })
  await page.keyboard.press('ArrowRight')
  await expect(reader).toBeFocused()
  await expect(reader).toHaveCSS('outline-style', 'solid')
})

test('连续滚动大图与缩略图、页码和URL双向同步', async ({ page }, info) => {
  await page.setViewportSize({ width: 1920, height: 650 })
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archivePreviewMode: 'scroll', archivePreviewScale: 150 })))
  await page.goto('/archive?bah=00800001')
  const stage = page.locator('.preview-stage')
  const position = page.locator('.archive-image-position')
  const pages = page.locator('.continuous-page')
  const active = page.locator('.thumb-item.active')
  await expect(pages).toHaveCount(14)
  const centerIndex = () => stage.evaluate((el) => {
    const center = el.getBoundingClientRect().top + el.clientHeight / 2
    return [...el.querySelectorAll<HTMLElement>('.continuous-page')].findIndex((node) => {
      const rect = node.getBoundingClientRect()
      return rect.top <= center && rect.bottom >= center
    })
  })
  const seek = async (index: number) => {
    await stage.evaluate((el, i) => {
      const target = el.querySelector<HTMLElement>(`[data-index="${i}"]`)!
      el.scrollTop += target.getBoundingClientRect().top - el.getBoundingClientRect().top + (target.clientHeight - el.clientHeight) / 2
    }, index)
  }
  await seek(3)
  await expect.poll(() => centerIndex()).toBe(3)
  await expect(position).toHaveText('4 / 14 张')
  await expect(active).toHaveAttribute('aria-label', /^第 4 张影像，/)
  await expect(page).toHaveURL(/page=4/)
  await expect.poll(() => pages.nth(3).evaluate(el => el.clientHeight / el.closest('.preview-stage')!.clientHeight)).toBeGreaterThan(1.67)
  await seek(1)
  await expect(position).toHaveText('2 / 14 张')
  await expect(active).toHaveAttribute('aria-label', /^第 2 张影像，/)
  await page.locator('.thumb-item').nth(4).click()
  await expect(position).toHaveText('5 / 14 张')
  await expect.poll(() => centerIndex()).toBe(4)
  await page.keyboard.press('Enter')
  await expect(active.getByRole('checkbox')).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Enter')
  await expect(active.getByRole('checkbox')).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Shift+Enter')
  await expect(active.getByRole('checkbox')).toHaveAttribute('aria-checked', 'false')
  await page.reload()
  await expect(position).toHaveText('5 / 14 张')
  await expect.poll(() => centerIndex()).toBe(4)
  await page.screenshot({ path: info.outputPath('scroll-synchronized.png') })
})

test('缩略图直接定位不播放滚动动画，可见卡片保持原位', async ({ page }) => {
  await page.goto('/archive?bah=00800999')
  const strip = page.locator('.thumb-strip')
  const position = page.locator('.archive-image-position')
  await expect(position).toHaveText('1 / 600 张')
  await expect(strip).toHaveCSS('scroll-behavior', 'auto')
  const visible = await strip.evaluate((el) => {
    const viewport = el.getBoundingClientRect()
    return [...el.querySelectorAll<HTMLElement>('.thumb-item')].filter((card) => {
      const rect = card.getBoundingClientRect()
      return rect.top >= viewport.top && rect.bottom <= viewport.bottom
    }).map(card => card.getAttribute('aria-label')!)
  })
  expect(visible.length).toBeGreaterThan(1)
  const before = await strip.evaluate(el => el.scrollTop)
  await strip.getByRole('button', { name: visible[1], exact: true }).click()
  expect(await strip.evaluate(el => el.scrollTop)).toBe(before)
  await position.getByRole('button').click()
  await position.getByRole('textbox').fill('40')
  await position.getByRole('textbox').press('Enter')
  await expect(position).toHaveText('40 / 600 张')
  const frames = await strip.evaluate(async (el) => {
    const positions: number[] = []
    for (let i = 0; i < 12; i++) {
      await new Promise<void>(resolve => requestAnimationFrame(() => resolve()))
      positions.push(el.scrollTop)
    }
    const card = el.querySelector('.thumb-item.active')!.getBoundingClientRect()
    const viewport = el.getBoundingClientRect()
    return { positions, visible: card.top >= viewport.top - 1 && card.bottom <= viewport.bottom + 1 }
  })
  expect(frames.visible).toBe(true)
  const instant = await strip.evaluate((el) => {
    const active = el.querySelector('.thumb-item.active')!
    return {
      opacity: getComputedStyle(active, '::before').opacity,
      duration: getComputedStyle(active, '::before').transitionDuration,
      stale: [...el.querySelectorAll('.thumb-item:not(.active)')].filter(card => getComputedStyle(card, '::before').opacity !== '0').length,
      animations: [...el.querySelectorAll('img')].filter(img => getComputedStyle(img).animationName !== 'none').length,
    }
  })
  expect(instant).toEqual({ opacity: '1', duration: '0s', stale: 0, animations: 0 })
  expect(new Set(frames.positions.slice(2)).size).toBe(1)
  expect(frames.positions.at(-1)).toBeGreaterThan(before)
})

test('患者元数据未完成时连续滚动仍同步页码，并在同一查询完成后写入URL', async ({ page }) => {
  let release!: () => void
  let requested = false
  const gate = new Promise<void>((resolve) => { release = resolve })
  // The real fixture for 00800001 is linked to archive 9001 (exact header).
  await page.route(/\/api\/v1\/search\/archive-patient\/9001(?:\?|$)/, async (route) => {
    const url = new URL(route.request().url())
    expect(url.searchParams.get('bah')).toBe('00800001')
    expect(url.searchParams.get('sjh')).toBe('')
    requested = true
    await gate
    await route.continue()
  })
  try {
    await page.setViewportSize({ width: 1920, height: 650 })
    await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archivePreviewMode: 'scroll', archivePreviewScale: 150 })))
    await page.goto('/archive?bah=00800001')
    await expect.poll(() => requested).toBe(true)
    const stage = page.locator('.preview-stage')
    await expect(stage.locator('.continuous-page')).toHaveCount(14)
    await stage.evaluate((el) => {
      const target = el.querySelector<HTMLElement>('[data-index="3"]')!
      el.scrollTop += target.getBoundingClientRect().top - el.getBoundingClientRect().top + (target.clientHeight - el.clientHeight) / 2
    })
    // Header position is intentionally hidden while metadata loads; the active
    // thumbnail must already follow the reading surface before releasing it.
    await expect(page.locator('.thumb-item.active')).toHaveAttribute('aria-label', /^第 4 张影像，/)
    expect(new URL(page.url()).searchParams.get('page')).toBeNull()
    release()
    await expect(page).toHaveURL(/page=4/)
    await expect(page.locator('.archive-image-position')).toHaveText('4 / 14 张')
  }
  finally {
    release()
  }
})

test('患者元数据尚未完成时翻页，完成同一查询后保留定位', async ({ page }) => {
  let release!: () => void
  let requested = false
  const gate = new Promise<void>((resolve) => { release = resolve })
  await page.route('**/api/v1/search/patient/00800999', async (route) => {
    requested = true
    await gate
    await route.continue()
  })
  try {
    await page.goto('/archive?bah=00800999&page=175')
    await expect.poll(() => requested).toBe(true)
    const active = page.locator('.thumb-item.active')
    // 资料未返回时就能翻页。第一张可操作的图应来自链接，不能先用第 1 张处理方向键。
    await expect(active).toHaveAttribute('aria-label', /^第 175 张影像，/)
    await page.locator('.inline-image-viewport').click({ position: { x: 8, y: 8 } })
    await page.keyboard.press('ArrowRight')
    await expect(active).toHaveAttribute('aria-label', /^第 176 张影像，/)
    await expect(page).toHaveURL(/page=175/)
    await page.getByRole('button', { name: /^第 177 张影像，/ }).click()
    await expect(active).toHaveAttribute('aria-label', /^第 177 张影像，/)
    release()
    await expect(page.locator('.archive-image-position')).toHaveText('177 / 600 张')
    await expect(page).toHaveURL(/page=177/)
  }
  finally {
    release()
  }
})

test('缩略图直接Ctrl、Command点选及Shift范围选中，普通点击仍预览', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  await expect(page.locator('.archive-image-position')).toHaveText('1 / 14 张')
  const cards = page.locator('.thumb-item')
  const media = (n: number) => cards.nth(n - 1).locator('.thumb-media')
  const checked = () => cards.evaluateAll(items => items.flatMap((item, i) => item.classList.contains('checked') ? [i + 1] : []))
  await expect(cards.nth(1).locator('.thumb-check')).toHaveAttribute('aria-disabled', 'false')
  await media(2).click({ modifiers: ['Control'] })
  await expect.poll(checked).toEqual([2])
  await media(4).click({ modifiers: ['Meta'] })
  await expect.poll(checked).toEqual([2, 4])
  await media(2).click({ modifiers: ['Control'] })
  await expect.poll(checked).toEqual([4])
  await media(3).click()
  await expect.poll(checked).toEqual([4])
  await media(6).click({ modifiers: ['Shift'] })
  await expect.poll(checked).toEqual([3, 4, 5, 6])
  await media(2).click({ modifiers: ['Shift'] })
  await expect.poll(checked).toEqual([2, 3])
  await media(5).click({ modifiers: ['Control', 'Shift'] })
  await expect.poll(checked).toEqual([2, 3, 4, 5])
  await expect(page.locator('.archive-image-position')).toHaveText('5 / 14 张')
  await expect(page.locator('.archive-selection-actions')).toContainText('已选 4 张')
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await page.keyboard.press('Enter')
  await expect.poll(checked).toEqual([2, 3, 4, 5])
  await page.keyboard.press('Shift+Enter')
  await expect.poll(checked).toEqual([2, 3, 4])
})

test('全景平铺普通点击不勾选，修饰键多选且不打开全屏', async ({ page }, info) => {
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' })))
  await page.goto('/archive?bah=00800001')
  const cards = page.locator('.archive-wall-card')
  const image = (n: number) => cards.nth(n - 1).locator('.archive-wall-image-stage')
  const checked = () => cards.evaluateAll(items => items.flatMap((item, i) => item.getAttribute('aria-pressed') === 'true' ? [i + 1] : []))
  await expect(cards).toHaveCount(14)
  await expect(cards.nth(1)).toHaveAttribute('aria-pressed', 'false')
  await image(2).click()
  await expect.poll(checked).toEqual([])
  await expect(cards.nth(1)).toHaveAttribute('aria-current', 'true')
  await image(2).click({ modifiers: ['Control'] })
  await expect.poll(checked).toEqual([2])
  await image(4).click({ modifiers: ['Control'] })
  await expect.poll(checked).toEqual([2, 4])
  await image(6).click({ modifiers: ['Shift'] })
  await expect.poll(checked).toEqual([4, 5, 6])
  await image(3).click({ modifiers: ['Meta', 'Shift'] })
  await expect.poll(checked).toEqual([3, 4, 5, 6])
  await image(5).click({ modifiers: ['Meta'] })
  await expect.poll(checked).toEqual([3, 4, 6])
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await image(1).click()
  await expect.poll(checked).toEqual([3, 4, 6])
  await expect(cards.first()).toHaveAttribute('aria-current', 'true')
  await cards.nth(1).hover()
  await cards.nth(1).locator('.archive-wall-meta strong').click()
  await expect.poll(checked).toEqual([3, 4, 6])
  await expect(cards.nth(1)).toHaveAttribute('aria-current', 'true')
  await image(4).click({ modifiers: ['Shift'] })
  await expect.poll(checked).toEqual([2, 3, 4])
  await expect(page.locator('.el-image-viewer__wrapper')).toHaveCount(0)
  await page.keyboard.press('Space')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeHidden()
  await page.screenshot({ path: info.outputPath('wall-selection.png') })
})

test('分类编号默认隐藏，显示设置实时生效并持久化，悬浮信息条不遮挡影像', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await page.goto('/archive?bah=00800001')
  const types = page.locator('.type-tab-label')
  const card = page.locator('.thumb-item').first()
  const meta = card.locator('.thumb-meta')
  const toolbar = page.locator('.preview-type-select')
  await expect(types.nth(1)).toHaveText('病案首页')
  await expect(card.locator('small')).toHaveText('病案首页')
  await expect(toolbar).toContainText('病案首页')
  await page.mouse.move(1, 1)
  await expect(meta).toHaveCSS('opacity', '0')
  await expect(meta).toHaveCSS('pointer-events', 'none')
  await card.hover()
  await expect(meta).toHaveCSS('opacity', '1')
  // 核对病案期间也能悬停预览，此时还不能勾选。
  await expect(card.getByRole('checkbox')).toBeEnabled()
  await card.locator('.thumb-media').click({ modifiers: ['Control'] })
  await expect(card).toHaveClass(/checked/)
  const dot = (el: Element) => {
    const style = getComputedStyle(el, '::after')
    return { content: style.content, width: style.width, height: style.height, radius: style.borderRadius, background: style.backgroundColor, events: style.pointerEvents }
  }
  expect(await card.evaluate(dot)).toMatchObject({ width: '12px', height: '12px', radius: '50%', background: 'rgb(37, 99, 235)', events: 'none' })
  expect(await page.locator('.thumb-item:not(.checked)').first().evaluate(dot)).toMatchObject({ content: 'none' })
  await page.mouse.move(1, 1)
  await expect(meta).toHaveCSS('opacity', '0')
  const settings = page.getByRole('button', { name: '更多显示设置' })
  const toggle = page.getByRole('switch', { name: '显示分类编号' })
  await settings.click()
  await expect(toggle).toHaveAttribute('aria-checked', 'false')
  await toggle.focus()
  await toggle.press('Space')
  await expect(types.nth(1)).toHaveText('01-病案首页')
  await expect(card.locator('small')).toHaveText('01-病案首页')
  await expect(toolbar).toContainText('01-病案首页')
  await page.reload()
  await expect(types.nth(1)).toHaveText('01-病案首页')
  await settings.click()
  await expect(toggle).toHaveAttribute('aria-checked', 'true')
  await toggle.focus()
  await toggle.press('Space')
  await expect(types.nth(1)).toHaveText('病案首页')
  const wallMode = page.getByRole('radio', { name: '全景平铺' })
  await wallMode.focus()
  await wallMode.press('Space')
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  const wall = page.locator('.archive-wall-card').first()
  const wallMeta = wall.locator('.archive-wall-meta')
  await expect(wall.locator('.archive-wall-meta > span')).toHaveText('病案首页')
  await page.mouse.move(1, 1)
  await expect(wallMeta).toHaveCSS('opacity', '0')
  await wall.hover()
  await expect(wallMeta).toHaveCSS('opacity', '1')
  await wall.locator('.archive-wall-image-stage').click()
  await page.mouse.move(1, 1)
  await expect(wallMeta).toHaveCSS('opacity', '0')
  await wall.locator('.archive-wall-check').focus()
  await expect(wallMeta).toHaveCSS('opacity', '1')
  const wasSelected = await wall.getAttribute('aria-pressed') === 'true'
  await page.keyboard.press('Space')
  await expect(wall).toHaveAttribute('aria-pressed', String(!wasSelected))
  if (wasSelected) { await page.keyboard.press('Space') }
  expect(await wall.evaluate(dot)).toMatchObject({ width: '12px', height: '12px', radius: '50%', background: 'rgb(37, 99, 235)', events: 'none' })
  const normal = page.locator('.archive-wall-card:not(.checked)').first()
  expect(await normal.evaluate(dot)).toMatchObject({ content: 'none' })
  const background = () => wall.evaluate(el => getComputedStyle(el).backgroundColor)
  const light = await background()
  expect(light).not.toBe(await normal.evaluate(el => getComputedStyle(el).backgroundColor))
  await page.evaluate(() => document.documentElement.classList.add('dark'))
  await expect.poll(background).not.toBe(light)
  expect(await wall.evaluate(dot)).toMatchObject({ width: '12px', radius: '50%' })
  await wall.locator('.archive-wall-image-stage').click({ modifiers: ['Meta'] })
  expect(await wall.evaluate(dot)).toMatchObject({ content: 'none' })
})

test('分类收纳到更多菜单时确认仍能保存当前影像', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await mockArchivePage(page)
  await page.addInitScript(() => {
    localStorage.setItem('MRR-ADMIN:archive-viewer-toolbar-items', JSON.stringify(['selection']))
  })
  await page.goto('/archive?bah=00009301')
  await page.locator('.single-stage .fit-image').click()
  const bar = page.locator('.mrr-floating-viewer-toolbar')
  await expect(bar.locator('.reader-pinned-tools .preview-type-select')).toHaveCount(0)
  await bar.getByRole('button', { name: '更多工具' }).click()
  const more = bar.locator('.reader-more-panel')
  await more.locator('.preview-type-select').click()
  await page.locator('.el-select__popper.preview-type-popper .el-select-dropdown__item', { hasText: '检验单' }).click()
  await expect(page.locator('.el-dialog .el-button', { hasText: '确认切换' })).toBeVisible()
  await page.locator('.el-dialog .el-button', { hasText: '确认切换' }).click()
  await expect(more.locator('.preview-type-select')).toContainText('检验单')
  await bar.getByRole('button', { name: '更多工具' }).click()
  await expect(more).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(page.locator('.el-image-viewer__wrapper')).toBeHidden()
  const inline = page.locator('.mrr-inline-toolbar')
  await inline.getByRole('button', { name: '更多工具' }).click()
  await expect(inline.locator('.reader-more-panel .preview-type-select')).toContainText('检验单')
})

test('阅读区域回车幂等选中、组合键取消、重复抑制与单步撤销', async ({ page }) => {
  await keepReaderToolbarVisible(page)
  await page.goto('/archive?bah=00800001')
  const reader = page.getByRole('region', { name: '影像阅读区域' })
  const check = (n: number) => page.getByRole('checkbox', { name: `勾选第 ${n} 张影像` })
  await expect(check(1)).toHaveAttribute('aria-checked', 'false')
  await expect(reader.locator('.preview-image.is-loaded')).toBeVisible()
  await expect(reader.locator('.el-loading-mask')).toBeHidden()
  await reader.focus()
  await expect(reader).toBeFocused()
  await page.keyboard.press('Enter')
  await page.keyboard.press('Enter')
  await page.keyboard.down('Enter')
  await page.keyboard.down('Enter')
  await page.keyboard.up('Enter')
  await expect(check(1)).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('ArrowRight')
  // A repeat held over a page change must not select the new page.
  await reader.evaluate(el => el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', repeat: true, bubbles: true, cancelable: true })))
  await expect(check(2)).toHaveAttribute('aria-checked', 'false')
  await expect(reader.locator('.viewer-progress')).toHaveText('2 / 14')
  await expect(reader.locator('.viewer-selection-action')).toBeEnabled()
  await page.keyboard.press('Enter')
  await expect(check(2)).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Shift+Enter')
  await page.keyboard.press('Shift+Enter')
  await expect(check(2)).toHaveAttribute('aria-checked', 'false')
  await expect(check(1)).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Control+z')
  await expect(check(2)).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Control+z')
  await expect(check(2)).toHaveAttribute('aria-checked', 'true')
  // Dedicated checkbox uses the same explicit Enter semantics.
  await check(2).focus()
  await check(2).press('Enter')
  await expect(check(2)).toHaveAttribute('aria-checked', 'true')
  await check(2).press('Shift+Enter')
  await expect(check(2)).toHaveAttribute('aria-checked', 'false')
  await check(2).press('Space')
  await expect(check(2)).toHaveAttribute('aria-checked', 'true')
  await check(2).click()
  await expect(check(2)).toHaveAttribute('aria-checked', 'false')
  await reader.focus()
  await page.keyboard.press('Space')
  const viewer = page.locator('.el-image-viewer__wrapper')
  await expect(viewer).toBeVisible()
  // 全屏外框可能早于影像就绪。加载中按键应被拒绝，成功选页要等当前图可操作。
  const selection = viewer.locator('.viewer-selection-action')
  await expect(viewer.locator('.viewer-progress')).toHaveText('2 / 14')
  await expect(selection).toBeEnabled()
  await viewer.focus()
  await expect(viewer).toBeFocused()
  await page.keyboard.press('Enter')
  await page.keyboard.press('Enter')
  await expect(check(2)).toHaveAttribute('aria-checked', 'true')
  await page.keyboard.press('Shift+Enter')
  await expect(check(2)).toHaveAttribute('aria-checked', 'false')
  await selection.focus()
  await selection.press('Enter')
  await selection.press('Enter')
  await expect(selection).toHaveAttribute('aria-pressed', 'true')
  await selection.press('Shift+Enter')
  await expect(selection).toHaveAttribute('aria-pressed', 'false')
  await viewer.locator('.viewer-page-button').click()
  const input = viewer.getByRole('textbox', { name: '跳转页码' })
  await input.fill('3')
  await input.press('Enter')
  await expect(viewer.locator('.viewer-progress')).toHaveText('3 / 14')
  await expect(check(3)).toHaveAttribute('aria-checked', 'false')
  await viewer.focus()
  await page.keyboard.press('Escape')
  await expect(viewer).toBeHidden()
})

test('平铺卡片及勾选按钮的回车不反转，取消与鼠标切换独立', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('MRR-ADMIN:archive-local-preferences', JSON.stringify({ archiveLayoutMode: 'wall' })))
  await page.goto('/archive?bah=00800001')
  const card = page.locator('.archive-wall-card').first()
  await expect(card).toBeVisible()
  // 影像列表可先于查询结束渲染，加载期间页面有意忽略阅读快捷键。
  await expect(page.locator('.archive-page .el-loading-mask:visible')).toHaveCount(0)
  await expect(card).toHaveAttribute('aria-pressed', 'false')
  await card.focus()
  await expect(card).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(card).toHaveAttribute('aria-pressed', 'true')
  await page.keyboard.press('Enter')
  await expect(card).toHaveAttribute('aria-pressed', 'true')
  const check = card.locator('.archive-wall-check')
  await check.focus()
  await expect(check).toBeFocused()
  await check.press('Enter')
  await expect(card).toHaveAttribute('aria-pressed', 'true')
  await check.press('Shift+Enter')
  await expect(card).toHaveAttribute('aria-pressed', 'false')
  await card.hover()
  await check.click()
  await expect(card).toHaveAttribute('aria-pressed', 'true')
  await check.click()
  await expect(card).toHaveAttribute('aria-pressed', 'false')
})

test('选中和取消消息独立开关，重复回车不提示，批量合并且刷新记忆', async ({ page }) => {
  await page.goto('/archive?bah=00800001')
  const reader = page.getByRole('region', { name: '影像阅读区域' })
  const check = page.getByRole('checkbox', { name: '勾选第 1 张影像' })
  const settingsButton = page.getByRole('button', { name: '更多显示设置' })
  const added = page.getByRole('switch', { name: '选中时消息提示', exact: true })
  const removed = page.getByRole('switch', { name: '取消选中时消息提示', exact: true })
  const messages = page.locator('.el-message').filter({ hasText: /已选中|已取消选中/ })
  await expect(check).toBeVisible()
  await expect(check).toHaveAttribute('aria-disabled', 'false')
  await settingsButton.click()
  await expect(added).toHaveAttribute('aria-checked', 'false')
  await expect(removed).toHaveAttribute('aria-checked', 'false')
  await added.focus()
  await added.press('Space')
  await expect(added).toHaveAttribute('aria-checked', 'true')
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  await reader.focus()
  await page.keyboard.press('Enter')
  await expect(messages).toContainText('已选中 1 张影像 · 当前已选 1 张')
  await expect(messages).toHaveCount(0, { timeout: 5000 })
  await expect(reader).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(messages).toHaveCount(0)
  await page.keyboard.press('Shift+Enter')
  await expect(check).toHaveAttribute('aria-checked', 'false')
  await expect(messages).toHaveCount(0)
  await settingsButton.click()
  await added.focus()
  await added.press('Space')
  await removed.focus()
  await removed.press('Space')
  await expect(added).toHaveAttribute('aria-checked', 'false')
  await expect(removed).toHaveAttribute('aria-checked', 'true')
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  await reader.focus()
  await page.keyboard.press('Enter')
  await expect(messages).toHaveCount(0)
  await page.keyboard.press('Space')
  const viewer = page.locator('.el-image-viewer__wrapper')
  await expect(viewer).toBeVisible()
  await viewer.focus()
  await page.keyboard.press('Shift+Enter')
  await expect(messages).toContainText('已取消选中 1 张影像 · 当前已选 0 张')
  await expect(messages).toHaveCount(0, { timeout: 5000 })
  await page.keyboard.press('Shift+Enter')
  await expect(messages).toHaveCount(0)
  await page.keyboard.press('Escape')
  await page.reload()
  await settingsButton.click()
  await expect(added).toHaveAttribute('aria-checked', 'false')
  await expect(removed).toHaveAttribute('aria-checked', 'true')
  await added.focus()
  await added.press('Space')
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(page.locator('.archive-reading-settings-dialog')).toBeHidden()
  // 刷新后缩略图可以先预览，资料核对完成后才能设置批选起点。
  await expect(check).toHaveAttribute('aria-disabled', 'false')
  await page.locator('.thumb-item').nth(0).locator('.thumb-media').click()
  await page.locator('.thumb-item').nth(3).locator('.thumb-media').click({ modifiers: ['Shift'] })
  await expect(messages).toContainText('已选中 4 张影像 · 当前已选 4 张')
  await expect(messages).toHaveCount(0, { timeout: 5000 })
  await reader.focus()
  await page.keyboard.press('Control+z')
  await expect(messages).toContainText('已取消选中 4 张影像 · 当前已选 0 张')
})
