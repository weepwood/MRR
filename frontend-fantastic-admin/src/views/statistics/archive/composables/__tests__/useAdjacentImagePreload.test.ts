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
