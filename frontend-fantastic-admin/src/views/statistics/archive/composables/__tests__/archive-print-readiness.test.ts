import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope } from 'vue'
import { createPrintPlan, defaultPrintSettings } from '../../utils/print-document'
import { useArchivePrint } from '../useArchivePrint'

const message = vi.hoisted(() => ({ error: vi.fn(), warning: vi.fn() }))
vi.mock('@/store/modules/user', () => ({
  useUserStore: () => ({ token: 'synthetic', sessionEpoch: 1, isSessionVerified: true, profile: { roleCode: 'ADMIN' }, sharedSessionIsCurrent: () => true }),
}))
vi.mock('element-plus', () => ({ ElMessage: message }))
vi.mock('@/api/modules/archive-export', () => ({ downloadSelectedImagesPdf: vi.fn(), getSelectedImagesPdfExportPlan: vi.fn() }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => true }) }))
vi.mock('../useArchiveExportJob', () => ({
  useArchiveExportJob: () => ({
    job: { value: null },
    creating: { value: false },
    cancelling: { value: false },
    downloading: { value: false },
    start: vi.fn(),
    cancel: vi.fn(),
    discard: vi.fn(),
    download: vi.fn(),
    dismiss: vi.fn(),
  }),
}))
const scopes: ReturnType<typeof effectScope>[] = []
function printer(ready: Array<boolean | 'pending'>) {
  const create = document.createElement.bind(document)
  const pages = ready.map((state) => {
    const image = create('img')
    Object.defineProperty(image, 'complete', { configurable: true, value: state !== 'pending' })
    Object.defineProperty(image, 'naturalWidth', { configurable: true, value: state === true ? 100 : 0 })
    return image
  })
  const doc = { open: vi.fn(), write: vi.fn(), close: vi.fn(), images: pages }
  const win = { document: doc, focus: vi.fn(), print: vi.fn(), addEventListener: vi.fn(), removeEventListener: vi.fn() }
  vi.spyOn(document, 'createElement').mockImplementation((tag) => {
    const element = create(tag)
    if (tag === 'iframe') { Object.defineProperty(element, 'contentWindow', { value: win }) }
    return element
  })
  const scope = effectScope()
  scopes.push(scope)
  const task = scope.run(() => useArchivePrint())!
  const images = ready.map((_, index) => ({ id: index + 1, imageUrl: `/synthetic-${index}.jpg` }))
  return { task, scope, win, pages, images, doc }
}
function succeed(image: HTMLImageElement) {
  Object.defineProperty(image, 'complete', { configurable: true, value: true })
  Object.defineProperty(image, 'naturalWidth', { configurable: true, value: 100 })
  image.dispatchEvent(new Event('load'))
}
beforeEach(() => { vi.useFakeTimers(); vi.clearAllMocks() })
afterEach(() => {
  scopes.splice(0).forEach(scope => scope.stop())
  document.querySelectorAll('iframe').forEach(frame => frame.remove())
  vi.clearAllTimers(); vi.restoreAllMocks(); vi.useRealTimers()
})

describe('print readiness and cleanup', () => {
  it('同帧乱序回包只刷新一次等待提示，最后一张就绪不等下一帧', async () => {
    const p = printer(['pending', 'pending', 'pending', 'pending', 'pending'])
    const pending = p.task.printSelected(p.images)
    const start = p.task.printPreparation.value
    expect(start).toEqual({ state: 'waiting', ready: 0, total: 5, index: 0 })
    const schedule = vi.spyOn(globalThis, 'requestAnimationFrame')
    for (const i of [3, 0, 2]) { succeed(p.pages[i]) }
    expect(schedule).toHaveBeenCalledOnce()
    expect(p.task.printPreparation.value).toBe(start)
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value).toEqual({ state: 'waiting', ready: 3, total: 5, index: 1 })
    succeed(p.pages[1])
    expect(p.win.print).not.toHaveBeenCalled()
    succeed(p.pages[4])
    await pending
    expect(p.win.print).toHaveBeenCalledOnce()
    expect(p.task.printPreparation.value).toBeNull()
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value).toBeNull()
  })

  it('未刷新进度时失败立即报告真实数量和来源，旧帧不覆盖错误', async () => {
    const p = printer(['pending', 'pending', 'pending'])
    const pending = p.task.printSelected(p.images)
    succeed(p.pages[1])
    p.pages[2].dispatchEvent(new Event('error'))
    const failure = p.task.printPreparation.value
    expect(failure).toEqual({ state: 'failed', ready: 1, total: 3, index: 2 })
    await pending
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value).toBe(failure)
    expect(p.win.print).not.toHaveBeenCalled()
  })

  it('取消后当帧重试不继承旧进度，销毁时清除排队的刷新', async () => {
    const p = printer(['pending', 'pending', 'pending'])
    const request = vi.spyOn(globalThis, 'requestAnimationFrame')
    const cancel = vi.spyOn(globalThis, 'cancelAnimationFrame')
    const first = p.task.printSelected(p.images)
    succeed(p.pages[0])
    const scheduled = request.mock.results.at(-1)?.value
    expect(scheduled).toEqual(expect.any(Number))
    p.task.cancelPrint()
    expect(cancel).toHaveBeenCalledWith(scheduled)
    const second = p.task.printSelected(p.images)
    await first
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value).toEqual({ state: 'waiting', ready: 1, total: 3, index: 1 })
    succeed(p.pages[2])
    p.scope.stop()
    await second
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value).toBeNull()
    expect(p.win.print).not.toHaveBeenCalled()
    expect(message.error).not.toHaveBeenCalled()
  })

  it('等待提示还未刷新时超时，以实际未完成项为准', async () => {
    const p = printer(['pending', 'pending', 'pending'])
    const pending = p.task.printSelected(p.images)
    vi.advanceTimersByTime(4999)
    succeed(p.pages[0])
    succeed(p.pages[2])
    vi.advanceTimersByTime(1)
    await pending
    expect(p.task.printPreparation.value).toEqual({ state: 'timeout', ready: 2, total: 3, index: 1 })
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value?.state).toBe('timeout')
    expect(p.win.print).not.toHaveBeenCalled()
  })

  it('识别乱序就绪与超时的具体位置，取消后不保留上次错误', async () => {
    const p = printer(['pending', true, 'pending'])
    const pending = p.task.printSelected(p.images)
    expect(p.task.printPreparation.value).toEqual({ state: 'waiting', ready: 1, total: 3, index: 0 })
    Object.defineProperty(p.pages[2], 'naturalWidth', { value: 100 })
    p.pages[2].dispatchEvent(new Event('load'))
    vi.advanceTimersToNextFrame()
    expect(p.task.printPreparation.value).toEqual({ state: 'waiting', ready: 2, total: 3, index: 0 })
    await vi.advanceTimersByTimeAsync(5000)
    await pending
    expect(p.task.printPreparation.value).toEqual({ state: 'timeout', ready: 2, total: 3, index: 0 })
    expect(p.win.print).not.toHaveBeenCalled()
    expect(document.querySelector('iframe')).toBeNull()
    // jsdom 删除 iframe 后排入下一帧样式刷新。让虚拟时钟推进一帧，再核对没有残留任务。
    await vi.advanceTimersByTimeAsync(20)
    expect(vi.getTimerCount()).toBe(0)
    p.task.cancelPrint()
    expect(p.task.printPreparation.value).toBeNull()
  })

  it('已损坏、加载失败和清单数量不符均阻止输出，数量异常不推测缺失位置', async () => {
    const p = printer([true, false])
    await p.task.printSelected(p.images)
    expect(p.task.printPreparation.value).toMatchObject({ state: 'failed', index: 1 })
    expect(p.win.print).not.toHaveBeenCalled()
    expect(message.error).toHaveBeenCalledOnce()
    expect(document.querySelector('iframe')).toBeNull()
    Object.defineProperty(p.pages[1], 'complete', { value: false })
    const retry = p.task.printSelected(p.images)
    expect(p.task.printPreparation.value).toMatchObject({ state: 'waiting', index: 1 })
    p.pages[1].dispatchEvent(new Event('error'))
    await retry
    expect(p.task.printPreparation.value).toMatchObject({ state: 'failed', index: 1 })
    p.doc.images = [p.pages[0]]
    await p.task.printSelected(p.images)
    expect(p.task.printPreparation.value).toMatchObject({ state: 'mismatch', index: null })
    expect(p.win.print).not.toHaveBeenCalled()
    expect(p.task.printing.value).toBe(false)
  })
  it('uses the confirmed filename in both native document titles and restores the application title', async () => {
    const p = printer([true])
    const original = document.title
    const name = '00800001-00800001-测试甲'
    const plan = createPrintPlan(p.images, defaultPrintSettings(), '', 14, name)
    p.win.print.mockImplementation(() => { expect(document.title).toBe(name) })
    await p.task.printSelected(p.images, plan)
    expect(p.doc.write.mock.calls[0][0]).toContain(`<title>${name}</title>`)
    expect(p.win.print).toHaveBeenCalledOnce()
    expect(document.title).toBe(original)
  })
  it('cleans a frame if document generation fails before waiting begins', async () => {
    const p = printer([true])
    p.doc.write.mockImplementation(() => { throw new Error('synthetic document failure') })
    await p.task.printSelected(p.images)
    expect(p.win.print).not.toHaveBeenCalled()
    expect(document.querySelector('iframe')).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('cleans immediately on afterprint without leaving a fallback timer', async () => {
    const p = printer([true])
    p.win.print.mockImplementation(() => {
      const listener = p.win.addEventListener.mock.calls[0][1] as () => void
      listener()
    })
    await p.task.printSelected(p.images)
    expect(p.win.print).toHaveBeenCalledOnce()
    expect(document.querySelector('iframe')).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('rejects a document whose loaded image count differs from the confirmed selection', async () => {
    const p = printer([true])
    const images = [...p.images, { id: 2, imageUrl: '/synthetic-2.jpg' }]
    await p.task.printSelected(images, createPrintPlan(images, defaultPrintSettings()))
    expect(p.win.print).not.toHaveBeenCalled()
    expect(message.error).toHaveBeenCalledOnce()
    expect(document.querySelector('iframe')).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('rejects a page load error and releases the waiting frame', async () => {
    const p = printer(['pending'])
    const remove = vi.spyOn(p.pages[0], 'removeEventListener')
    const pending = p.task.printSelected(p.images)
    p.pages[0].dispatchEvent(new Event('error'))
    await pending
    expect(p.win.print).not.toHaveBeenCalled()
    expect(document.querySelector('iframe')).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
    expect(remove).toHaveBeenCalledWith('load', expect.any(Function))
    expect(remove).toHaveBeenCalledWith('error', expect.any(Function))
  })
  it('holds the frame lock until afterprint cleanup, then allows another print', async () => {
    const p = printer([true])
    await p.task.printSelected(p.images)
    await p.task.printSelected(p.images)
    expect(p.win.print).toHaveBeenCalledOnce()
    expect(document.querySelectorAll('iframe')).toHaveLength(1)
    const afterPrint = p.win.addEventListener.mock.calls[0][1] as () => void
    afterPrint()
    await p.task.printSelected(p.images)
    expect(p.win.print).toHaveBeenCalledTimes(2)
    p.scope.stop()
    expect(document.querySelector('iframe')).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('does not print incomplete pages after the readiness deadline', async () => {
    const p = printer(['pending'])
    const pending = p.task.printSelected(p.images)
    await vi.advanceTimersByTimeAsync(5000)
    await pending
    expect(p.win.print).not.toHaveBeenCalled()
    expect(message.error).toHaveBeenCalledOnce()
    expect(document.querySelector('iframe')).toBeNull()
  })
  it('does not print after leaving the page while images are loading', async () => {
    const p = printer(['pending'])
    const pending = p.task.printSelected(p.images)
    p.scope.stop()
    Object.defineProperty(p.pages[0], 'naturalWidth', { value: 100 })
    p.pages[0].dispatchEvent(new Event('load'))
    await vi.advanceTimersByTimeAsync(5000)
    await pending
    expect(p.win.print).not.toHaveBeenCalled()
    expect(document.querySelector('iframe')).toBeNull()
    expect(message.error).not.toHaveBeenCalled()
  })
  it('cleans the frame immediately when native print throws', async () => {
    const p = printer([true])
    p.win.print.mockImplementation(() => { throw new Error('synthetic print failure') })
    await p.task.printSelected(p.images)
    expect(document.querySelector('iframe')).toBeNull()
    expect(p.task.printing.value).toBe(false)
  })
  it('marks landscape pages for rotation while keeping portrait and square pages upright', async () => {
    const p = printer([true, true, true])
    Object.defineProperty(p.pages[0], 'naturalHeight', { value: 50 })
    Object.defineProperty(p.pages[1], 'naturalHeight', { value: 200 })
    Object.defineProperty(p.pages[2], 'naturalHeight', { value: 100 })
    await p.task.printSelected(p.images)
    expect(p.pages[0].classList.contains('rotate-landscape')).toBe(true)
    expect(p.pages[1].classList.contains('rotate-landscape')).toBe(false)
    expect(p.pages[2].classList.contains('rotate-landscape')).toBe(false)
    const html = p.doc.write.mock.calls[0][0] as string
    expect(html).toContain('rotate-landscape')
    expect(html).toContain('rotate(-90deg)')
    // 页容器高度必须留出余量并禁止拆分，否则恰好整页会被分页舍入切出空白页
    expect(html).toContain('height:296.4mm')
    expect(html).toContain('break-inside: avoid')
    expect(html).toContain('size: 210mm 297mm')
    await vi.advanceTimersByTimeAsync(2000)
    expect(document.querySelector('iframe')).toBeNull()
  })
  it('preserves selected order and prints once only after every page succeeds', async () => {
    const p = printer([true, 'pending'])
    const pending = p.task.printSelected(p.images)
    expect(p.win.print).not.toHaveBeenCalled()
    Object.defineProperty(p.pages[1], 'naturalWidth', { value: 100 })
    p.pages[1].dispatchEvent(new Event('load'))
    await pending
    expect(p.win.print).toHaveBeenCalledOnce()
    const html = p.doc.write.mock.calls[0][0] as string
    expect(html.indexOf('/synthetic-0.jpg')).toBeLessThan(html.indexOf('/synthetic-1.jpg'))
    await vi.advanceTimersByTimeAsync(2000)
    expect(document.querySelector('iframe')).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('does not invoke native printing when authorization changes during image loading', async () => {
    const p = printer(['pending'])
    let allowed = true
    const pending = p.task.printSelected(p.images, undefined, () => allowed)
    allowed = false
    Object.defineProperty(p.pages[0], 'naturalWidth', { value: 100 })
    p.pages[0].dispatchEvent(new Event('load'))
    await pending
    expect(p.win.print).not.toHaveBeenCalled()
    expect(document.querySelector('iframe')).toBeNull()
  })
  it.each(['permission', 'order', 'source'] as const)('打印窗口聚焦时发生 %s 变化，禁止送印并释放窗口', async (change) => {
    const p = printer([true, true])
    let allowed = true
    p.win.focus.mockImplementationOnce(() => {
      if (change === 'permission') { allowed = false }
      else if (change === 'order') { p.pages.reverse() }
      else { p.pages[0].setAttribute('src', '/synthetic-replaced.jpg') }
    })
    await p.task.printSelected(p.images, undefined, () => allowed)
    expect(p.win.focus).toHaveBeenCalledOnce()
    expect(p.win.print).not.toHaveBeenCalled()
    expect(p.task.printing.value).toBe(false)
    expect(document.querySelector('iframe')).toBeNull()
    if (allowed) { expect(p.task.printPreparation.value?.state).toBe('mismatch') }
    else { expect(message.error).not.toHaveBeenCalled() }
  })

  it('聚焦时取消并启动新任务，旧窗口不得送印或清理新窗口', async () => {
    const p = printer([true])
    let next: Promise<void> | undefined
    p.win.focus.mockImplementationOnce(() => {
      p.task.cancelPrint()
      next = p.task.printSelected(p.images)
    })
    await p.task.printSelected(p.images)
    await next
    expect(p.win.focus).toHaveBeenCalledTimes(2)
    expect(p.win.print).toHaveBeenCalledOnce()
    expect(document.querySelectorAll('iframe')).toHaveLength(1)
    expect(p.task.printing.value).toBe(true)
    p.task.cancelPrint()
    expect(document.querySelector('iframe')).toBeNull()
  })

  it('cancels preparation without invoking native print or raising an error', async () => {
    const p = printer(['pending'])
    const pending = p.task.printSelected(p.images)
    p.task.cancelPrint()
    await pending
    expect(p.win.print).not.toHaveBeenCalled()
    expect(document.querySelector('iframe')).toBeNull()
    expect(message.error).not.toHaveBeenCalled()
  })
  it('does not allocate a second frame for overlapping print requests', async () => {
    const p = printer(['pending'])
    const first = p.task.printSelected(p.images)
    const second = p.task.printSelected(p.images)
    expect(document.querySelectorAll('iframe')).toHaveLength(1)
    p.pages[0].dispatchEvent(new Event('error'))
    await vi.advanceTimersByTimeAsync(5000)
    await Promise.all([first, second])
  })
})

it('缺少 afterprint 时保持忙碌至兜底清理，再次确认可打印', async () => {
  const p = printer([true])
  await p.task.printSelected(p.images)
  expect(p.task.printing.value).toBe(true)
  await p.task.printSelected(p.images)
  expect(p.win.print).toHaveBeenCalledOnce()
  await vi.advanceTimersByTimeAsync(2000)
  expect(p.task.printing.value).toBe(false)
  await p.task.printSelected(p.images)
  expect(p.win.print).toHaveBeenCalledTimes(2)
  p.task.cancelPrint()
  expect(p.task.printing.value).toBe(false)
})

it.each(['revoked', 'offline', 'switch', 'approved'])('打印前最后复核 %s', async (scenario) => {
  const p = printer([true])
  let finish!: (allowed: boolean) => void
  let current = true
  const permission = new Promise<boolean>((resolve) => { finish = resolve })
  const check = vi.fn(async () => {
    const allowed = await permission
    if (scenario === 'offline') { throw new Error('synthetic') }
    return allowed
  })
  const pending = p.task.printSelected(p.images, undefined, () => current, check)
  await Promise.resolve()
  await Promise.resolve()
  expect(p.win.print).not.toHaveBeenCalled()
  if (scenario === 'switch') { current = false }
  finish(scenario !== 'revoked')
  await pending
  expect(check).toHaveBeenCalledOnce()
  expect(p.win.print).toHaveBeenCalledTimes(scenario === 'approved' ? 1 : 0)
  if (scenario !== 'approved') {
    expect(p.task.printing.value).toBe(false)
    expect(document.querySelector('iframe')).toBeNull()
  }
})
