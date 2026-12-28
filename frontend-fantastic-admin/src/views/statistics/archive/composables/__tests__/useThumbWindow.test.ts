import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, nextTick, ref } from 'vue'
import { useThumbWindow } from '../useThumbWindow'

let onResize: () => void
const disconnected = vi.fn()
beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('ResizeObserver', class {
    disconnect = disconnected
    observe = vi.fn()
    constructor(callback: () => void) { onResize = callback }
  })
})
afterEach(() => {
  document.querySelectorAll('.thumb-window-test').forEach(el => el.remove())
  vi.unstubAllGlobals()
  vi.useRealTimers()
  vi.clearAllMocks()
})

function fixture(secondHeight = 278.125) {
  const el = document.createElement('div')
  el.className = 'thumb-window-test'
  document.body.appendChild(el)
  el.style.rowGap = '8px'
  el.style.paddingTop = '8px'
  Object.defineProperty(el, 'clientHeight', { value: 740 })
  const cards = [278.125, secondHeight].map((height) => {
    const card = document.createElement('div')
    card.className = 'thumb-item'
    el.appendChild(card)
    const rect = vi.spyOn(card, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 202, height))
    return rect
  })
  const enabled = ref(true)
  const pageSize = ref(20)
  const images = ref(Array.from({ length: 600 }, (_, n) => n))
  const scope = effectScope()
  const rows = scope.run(() => useThumbWindow(ref(el), () => enabled.value, ref(202), pageSize, () => images.value))!
  return { rows, scope, el, cards, pageSize, images, enabled }
}

describe('单列大档案缩略图窗口', () => {
  it('亚像素高度不累计取整误差，越界不滚动，回到首屏只保留一批', () => {
    const { rows, scope, el } = fixture()
    try {
      expect(rows.style.value?.height).toBe('171667px')
      expect(rows.reveal(-1)).toBe(false)
      expect(rows.reveal(600)).toBe(false)
      expect(el.scrollTop).toBe(0)
      rows.focused.value = 0
      expect(rows.reveal(599)).toBe(true)
      expect(el.scrollTop).toBe(170935)
      expect(rows.indices.value).toHaveLength(21)
      expect(rows.indices.value.slice(0, 2)).toEqual([0, 580])
      expect(rows.indices.value.at(-1)).toBe(599)
      rows.focused.value = null
      expect(rows.indices.value).toHaveLength(20)
      rows.reveal(0)
      expect(el.scrollTop).toBe(8)
      expect(rows.indices.value).toEqual(Array.from({ length: 20 }, (_, n) => n))
    }
    finally { scope.stop() }
  })

  it('调整批量、档案和列数后重新计算，避免旧下标超出新档案', async () => {
    const { rows, scope, images, pageSize, enabled } = fixture()
    try {
      rows.reveal(599)
      rows.focused.value = 590
      images.value = images.value.slice(0, 100)
      pageSize.value = 28
      await nextTick()
      rows.reveal(99)
      expect(rows.indices.value).toHaveLength(28)
      expect(rows.indices.value.at(-1)).toBe(99)
      rows.focused.value = 99
      rows.reveal(0)
      expect(rows.indices.value.at(-1)).toBe(99)
      enabled.value = false
      await nextTick()
      expect(rows.indices.value).toEqual([])
      expect(rows.reveal(20)).toBe(false)
      expect(disconnected).toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it('尺寸不稳时退出窗口，恢复后重新测量，释放时取消待执行的观察回调', async () => {
    const { rows, scope, cards } = fixture(300)
    try {
      expect(rows.style.value).toBeUndefined()
      cards[1].mockReturnValue(new DOMRect(0, 0, 202, 278.125))
      onResize()
      onResize()
      await vi.advanceTimersByTimeAsync(20)
      expect(rows.step.value).toBe(286.125)
      cards[0].mockReturnValue(new DOMRect(0, 0, 202, 400))
      onResize()
      await vi.advanceTimersByTimeAsync(20)
      expect(rows.geometry.value).toBeNull()
      onResize()
    }
    finally { scope.stop() }
    expect(vi.getTimerCount()).toBe(0)
    expect(disconnected).toHaveBeenCalled()
  })

  it('换页后复用已知行高，尺寸通知仍能识别新卡片变高', async () => {
    const { rows, scope, cards, el } = fixture()
    try {
      await nextTick()
      for (const rect of cards) { rect.mockClear() }
      el.querySelectorAll('.thumb-item').forEach(card => card.remove())
      const changed = document.createElement('div')
      changed.className = 'thumb-item'
      const same = changed.cloneNode() as HTMLElement
      el.append(same, changed)
      const firstRect = vi.spyOn(same, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 202, 278.125))
      const nextRect = vi.spyOn(changed, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 202, 290))
      expect(rows.reveal(599)).toBe(true)
      await nextTick()
      expect(firstRect).not.toHaveBeenCalled()
      expect(nextRect).not.toHaveBeenCalled()
      expect(rows.indices.value.at(-1)).toBe(599)
      onResize()
      onResize()
      vi.advanceTimersToNextFrame()
      expect(firstRect).toHaveBeenCalledOnce()
      expect(nextRect).toHaveBeenCalledOnce()
      expect(rows.geometry.value).toBeNull()
      for (const rect of cards) { expect(rect).not.toHaveBeenCalled() }
    }
    finally { scope.stop() }
  })

  it('没有尺寸观察能力的环境继续使用逐批加载', () => {
    vi.stubGlobal('ResizeObserver', undefined)
    const { rows, scope } = fixture()
    try {
      expect(rows.geometry.value).toBeNull()
      expect(rows.reveal(599)).toBe(false)
    }
    finally { scope.stop() }
  })
})
