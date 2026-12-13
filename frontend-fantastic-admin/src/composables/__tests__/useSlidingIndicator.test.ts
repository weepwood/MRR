import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick, ref, watch } from 'vue'
import { useSlidingIndicator } from '../useSlidingIndicator'

class ResizeObserverMock {
  static instances: ResizeObserverMock[] = []
  readonly observed = new Set<Element>()
  disconnected = false

  constructor(private readonly callback: ResizeObserverCallback) {
    ResizeObserverMock.instances.push(this)
  }

  observe(target: Element) { this.observed.add(target) }
  unobserve(target: Element) { this.observed.delete(target) }
  disconnect() {
    this.observed.clear()
    this.disconnected = true
  }

  trigger(targets = [...this.observed]) {
    const entries = targets.map(target => ({
      target,
      contentRect: target.getBoundingClientRect(),
    }) as ResizeObserverEntry)
    this.callback(entries, this as unknown as ResizeObserver)
  }
}

const frames = new Map<number, FrameRequestCallback>()
let nextFrame = 0

function flushFrames() {
  while (frames.size) {
    for (const [id, callback] of [...frames]) {
      frames.delete(id)
      callback(0)
    }
  }
}

beforeEach(() => {
  ResizeObserverMock.instances = []
  frames.clear()
  nextFrame = 0
  vi.stubGlobal('ResizeObserver', ResizeObserverMock)
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    const id = ++nextFrame
    frames.set(id, callback)
    return id
  })
  vi.stubGlobal('cancelAnimationFrame', (id: number) => { frames.delete(id) })
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('useSlidingIndicator', () => {
  it('卸载早于nextTick时不重新注册观察器和窗口监听', async () => {
    const listener = vi.spyOn(window, 'addEventListener')
    let refresh!: (animate?: boolean) => void
    const Demo = defineComponent({
      setup() {
        const track = ref<HTMLElement>()
        refresh = useSlidingIndicator(() => track.value, el => el.querySelector('button')).refresh
        return { track }
      },
      template: '<div ref="track"><button>Tab</button></div>',
    })
    const wrapper = mount(Demo, { attachTo: document.body })
    try {
      refresh()
      wrapper.unmount()
      await nextTick()
      await nextTick()
      refresh()
      await nextTick()
      expect(ResizeObserverMock.instances).toHaveLength(0)
      expect(listener.mock.calls.filter(([name]) => name === 'resize')).toHaveLength(0)
      expect(frames.size).toBe(0)
    }
    finally { listener.mockRestore() }
  })

  it('挂载后排队刷新在卸载时取消，迟到观察器不得修改旧底板', async () => {
    let refresh!: (animate?: boolean) => void
    const Demo = defineComponent({
      setup() {
        const track = ref<HTMLElement>()
        refresh = useSlidingIndicator(() => track.value, el => el.querySelector('button')).refresh
        return { track }
      },
      template: '<div ref="track"><button>Tab</button></div>',
    })
    const wrapper = mount(Demo, { attachTo: document.body })
    const track = wrapper.get('div').element as HTMLElement
    const button = wrapper.get('button').element as HTMLElement
    Object.defineProperty(button, 'offsetWidth', { value: 60, configurable: true })
    await nextTick()
    await nextTick()
    flushFrames()
    const observer = ResizeObserverMock.instances[0]
    expect(track.style.getPropertyValue('--mrr-indicator-width')).toBe('60px')
    refresh()
    wrapper.unmount()
    Object.defineProperty(button, 'offsetWidth', { value: 100, configurable: true })
    observer.trigger([track, button])
    await nextTick()
    await nextTick()
    expect(observer.disconnected).toBe(true)
    expect(frames.size).toBe(0)
    expect(track.style.getPropertyValue('--mrr-indicator-width')).toBe('60px')
  })

  it('首次定位不播放动画，切换后跟随选项宽度，尺寸变化静默重算', async () => {
    let refresh: ((animate?: boolean) => void) | undefined
    const active = ref('first')
    const Demo = defineComponent({
      setup() {
        const track = ref<HTMLElement>()
        const indicator = useSlidingIndicator(
          () => track.value,
          element => element.querySelector<HTMLElement>('[data-selected="true"]'),
        )
        refresh = indicator.refresh
        watch(active, () => { void indicator.refresh(true) }, { flush: 'post' })
        return { active, track }
      },
      template: `
        <div ref="track" class="track">
          <button data-tab="first" :data-selected="active === 'first' ? 'true' : 'false'" @click="active = 'first'">First</button>
          <button data-tab="second" :data-selected="active === 'second' ? 'true' : 'false'" @click="active = 'second'">Second</button>
        </div>
      `,
    })

    const wrapper = mount(Demo, { attachTo: document.body })
    const track = wrapper.get('.track').element as HTMLElement
    const first = wrapper.get('[data-tab="first"]').element as HTMLElement
    const second = wrapper.get('[data-tab="second"]').element as HTMLElement
    Object.defineProperty(first, 'offsetLeft', { configurable: true, value: 8 })
    Object.defineProperty(first, 'offsetWidth', { configurable: true, value: 56 })
    Object.defineProperty(second, 'offsetLeft', { configurable: true, value: 68 })
    Object.defineProperty(second, 'offsetWidth', { configurable: true, value: 0, writable: true })

    await nextTick()
    refresh?.(false)
    await nextTick()
    await nextTick()
    flushFrames()
    expect(track.style.getPropertyValue('--mrr-indicator-left')).toBe('8px')
    expect(track.style.getPropertyValue('--mrr-indicator-width')).toBe('56px')
    expect(track.hasAttribute('data-indicator-ready')).toBe(true)
    expect(track.hasAttribute('data-indicator-still')).toBe(false)

    const observer = ResizeObserverMock.instances[0]
    expect(observer.observed.has(track)).toBe(true)
    expect(observer.observed.has(first)).toBe(true)

    observer.trigger([track])
    observer.trigger([track, first]) // a resize must consume the later initial observation too
    flushFrames()
    observer.trigger([first])
    expect(track.hasAttribute('data-indicator-still')).toBe(true)
    flushFrames()
    await wrapper.get('[data-tab="second"]').trigger('click')
    await nextTick()
    await nextTick()
    flushFrames()
    expect(track.style.getPropertyValue('--mrr-indicator-left')).toBe('8px')
    expect(track.style.getPropertyValue('--mrr-indicator-width')).toBe('56px')
    expect(observer.observed.has(first)).toBe(false)
    expect(observer.observed.has(second)).toBe(true)

    Object.defineProperty(second, 'offsetWidth', { configurable: true, value: 92, writable: true })
    observer.trigger() // the entering tab has a real width; finish the pending animated move
    expect(track.style.getPropertyValue('--mrr-indicator-left')).toBe('68px')
    expect(track.style.getPropertyValue('--mrr-indicator-width')).toBe('92px')
    expect(track.hasAttribute('data-indicator-still')).toBe(false)

    observer.trigger()
    expect(track.hasAttribute('data-indicator-still')).toBe(true)
    flushFrames()
    expect(track.hasAttribute('data-indicator-still')).toBe(false)

    wrapper.unmount()
    expect(observer.disconnected).toBe(true)
  })
})
