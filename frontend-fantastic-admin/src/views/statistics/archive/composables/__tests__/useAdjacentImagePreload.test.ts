import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick, ref } from 'vue'
import { useAdjacentImagePreload } from '../useAdjacentImagePreload'

describe('adjacent image preload', () => {
  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('waits for the current image, bounds speculative requests and cancels on list replacement', async () => {
    vi.useFakeTimers()
    const created: FakeImage[] = []
    class FakeImage {
      src = ''
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      constructor() { created.push(this) }
      removeAttribute() { this.src = '' }
    }
    vi.stubGlobal('Image', FakeImage)
    const urls = ref(['a', 'b', 'c', 'd'])
    const index = ref(1)
    const ready = ref(false)
    const wrapper = mount(defineComponent({
      setup() {
        useAdjacentImagePreload(() => urls.value, () => index.value, () => ready.value)
        return () => null
      },
    }))
    await vi.advanceTimersByTimeAsync(200)
    expect(created).toHaveLength(0)
    ready.value = true
    await nextTick()
    await vi.advanceTimersByTimeAsync(179)
    expect(created).toHaveLength(0)
    await vi.advanceTimersByTimeAsync(1)
    expect(created.map(img => img.src)).toEqual(['c', 'a'])
    ready.value = false
    urls.value = ['new-case']
    await nextTick()
    expect(created.every(img => img.src === '' && img.onload === null && img.onerror === null)).toBe(true)
    await vi.advanceTimersByTimeAsync(500)
    expect(created).toHaveLength(2)
    wrapper.unmount()
  })
})

describe('相邻页预加载生命周期', () => {
  afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals() })
  it('中止和失败可重试，成功页不重复加载，不请求当前页副本', async () => {
    vi.useFakeTimers()
    const created: HTMLImageElement[] = []
    vi.stubGlobal('Image', class {
      constructor() {
        const image = document.createElement('img')
        created.push(image)
        return image
      }
    })
    const ready = ref(false)
    const urls = ['a', 'b', 'c']
    const wrapper = mount(defineComponent({
      setup() {
        useAdjacentImagePreload(() => urls, () => 1, () => ready.value)
        return () => null
      },
    }))
    const toggle = async (value: boolean) => {
      ready.value = value
      await nextTick()
      await vi.advanceTimersByTimeAsync(200)
    }
    try {
      await toggle(true)
      created[0].dispatchEvent(new Event('error'))
      await toggle(false)
      expect(created[1].hasAttribute('src')).toBe(false)
      await toggle(true)
      expect(created.slice(2).map(img => img.getAttribute('src'))).toEqual(['c', 'a'])
      created[2].dispatchEvent(new Event('load'))
      await toggle(false)
      urls[0] = 'b'
      await toggle(true)
      expect(created).toHaveLength(4)
    }
    finally { wrapper.unmount() }
  })
})

it('切到后台时取消预取，返回后仅为仍在阅读的页面恢复', async () => {
  vi.useFakeTimers()
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  const created: HTMLImageElement[] = []
  vi.stubGlobal('Image', class {
    constructor() {
      const image = document.createElement('img')
      created.push(image)
      return image
    }
  })
  const enabled = ref(false)
  const urls = ['a', 'b']
  const wrapper = mount(defineComponent({
    setup() {
      useAdjacentImagePreload(() => urls, () => 0, () => enabled.value)
      return () => null
    },
  }))
  const visibility = (value: boolean) => {
    hidden.mockReturnValue(value)
    document.dispatchEvent(new Event('visibilitychange'))
  }
  try {
    enabled.value = true
    await nextTick()
    await vi.advanceTimersByTimeAsync(200)
    expect(created).toHaveLength(1)
    visibility(true)
    expect(created[0].hasAttribute('src')).toBe(false)
    visibility(false)
    await vi.advanceTimersByTimeAsync(200)
    expect(created).toHaveLength(2)
    visibility(true)
    enabled.value = false
    visibility(false)
    await vi.advanceTimersByTimeAsync(200)
    expect(created).toHaveLength(2)
  }
  finally { wrapper.unmount(); hidden.mockRestore(); vi.useRealTimers(); vi.unstubAllGlobals() }
})
