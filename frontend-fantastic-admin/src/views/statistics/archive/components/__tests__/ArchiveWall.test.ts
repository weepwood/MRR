import type { GalleryImage } from '../../types'
import { shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import ArchiveWall from '../ArchiveWall.vue'

vi.mock('element-plus/es/components/image-viewer/style/css', () => ({}))

it('平铺换案后旧哨兵不能追加新病案卡片，当前哨兵每批只追加一次', async () => {
  const callbacks: (() => void)[] = []
  vi.stubGlobal('IntersectionObserver', class {
    constructor(private callback: IntersectionObserverCallback) {}
    observe(el: Element) {
      if (el.classList.contains('archive-wall-load-sentinel')) {
        callbacks.push(() => this.callback([{ isIntersecting: true, target: el } as IntersectionObserverEntry], this as unknown as IntersectionObserver))
      }
    }

    unobserve() {}
    disconnect() {}
  })
  const rows = (base: number) => Array.from({ length: 150 }, (_, i) => ({
    id: base + i,
    imageUrl: `/synthetic/${base + i}.png`,
    btype: 3,
  } as GalleryImage))
  const wrapper = shallowMount(ArchiveWall, {
    props: { images: rows(100), selectedIndex: 0, isSelected: () => false },
    global: { directives: { loading: () => {} }, stubs: { ElButton: true } },
  })
  const cards = () => wrapper.findAll('.archive-wall-card').length
  try {
    await nextTick()
    expect(cards()).toBe(60)
    await wrapper.setProps({ images: rows(500) })
    await nextTick()
    callbacks[0]()
    await nextTick()
    expect(cards()).toBe(60)
    expect(callbacks).toHaveLength(2)
    callbacks[1]()
    callbacks[1]()
    await nextTick()
    expect(cards()).toBe(100)
    await wrapper.setProps({ selectedIndex: 149 })
    expect(cards()).toBe(150)
  }
  finally { wrapper.unmount(); vi.unstubAllGlobals() }
})

it('两千张全景中单个卡片进出资源窗口时不重新读取远处影像', async () => {
  const distant = vi.fn(() => '/synthetic/1999.png')
  const images = Array.from({ length: 2000 }, (_, id) => ({
    id: id + 1,
    get imageUrl() { return id === 1999 ? distant() : `/synthetic/${id}.png` },
    btype: 3,
  } as GalleryImage))
  let intersect!: (visible: boolean) => void
  vi.stubGlobal('IntersectionObserver', class {
    constructor(private callback: IntersectionObserverCallback) {}
    observe(el: Element) {
      if (!el.classList.contains('archive-wall-card') || el.previousElementSibling) { return }
      intersect = isIntersecting => this.callback([{ target: el, isIntersecting } as IntersectionObserverEntry], this as unknown as IntersectionObserver)
    }

    unobserve() {}
    disconnect() {}
  })
  const wrapper = shallowMount(ArchiveWall, {
    props: { images, selectedIndex: 1999, isSelected: () => false },
    global: { directives: { loading: () => {} }, stubs: { ElButton: true } },
  })
  try {
    await nextTick()
    expect(wrapper.findAll('.archive-wall-card')).toHaveLength(2000)
    expect(wrapper.findAll('.archive-wall-meta strong')).toHaveLength(1)
    expect(distant).toHaveBeenCalled()
    distant.mockClear()
    intersect(true)
    await nextTick()
    expect(wrapper.get('.archive-wall-card img').attributes('src')).toBe('/synthetic/0.png')
    expect(wrapper.get('.archive-wall-meta strong').text()).toBe('P1')
    intersect(false)
    await nextTick()
    expect(wrapper.find('.archive-wall-card img').exists()).toBe(false)
    expect(wrapper.findAll('.archive-wall-meta strong')).toHaveLength(1)
    expect(distant).not.toHaveBeenCalled()
  }
  finally { wrapper.unmount(); vi.unstubAllGlobals() }
})

it('低配滚动中一闪而过的图片不请求，留在视口的图片正常加载，卸载时丢弃等待读取的地址', async () => {
  vi.useFakeTimers()
  vi.spyOn(navigator, 'hardwareConcurrency', 'get').mockReturnValue(2)
  const enter = new Map<Element, (visible: boolean) => void>()
  vi.stubGlobal('IntersectionObserver', class {
    constructor(private callback: IntersectionObserverCallback) {}
    observe(el: Element) {
      if (!el.classList.contains('archive-wall-card')) { return }
      enter.set(el, isIntersecting => this.callback([{ target: el, isIntersecting } as IntersectionObserverEntry], this as unknown as IntersectionObserver))
    }

    unobserve() {}
    disconnect() {}
  })
  const images = Array.from({ length: 120 }, (_, i) => ({ id: i + 1, imageUrl: `/sample/${i}`, btype: 3 } as GalleryImage))
  const wrapper = shallowMount(ArchiveWall, {
    props: { images, selectedIndex: 0, isSelected: () => false },
    global: { directives: { loading: () => {} }, stubs: { ElButton: true } },
  })
  let unmounted = false
  try {
    await nextTick()
    const [, brief, kept, pending, first] = wrapper.findAll('.archive-wall-card')
    const wall = wrapper.get('.archive-wall')
    await wall.trigger('scroll')
    enter.get(first.element)!(true)
    await nextTick()
    expect(first.get('img').attributes('src')).toBe('/sample/4')
    await wall.trigger('scroll')
    enter.get(brief.element)!(true)
    enter.get(kept.element)!(true)
    await nextTick()
    const skipped = brief.get('img').element
    expect(skipped.hasAttribute('src')).toBe(false)
    enter.get(brief.element)!(false)
    await nextTick()
    // 连续两帧位置不再变时即可补图，不必用满 50ms 的掠过保护时间。
    await vi.advanceTimersByTimeAsync(34)
    expect(skipped.hasAttribute('src')).toBe(false)
    expect(kept.get('img').attributes('src')).toBe('/sample/2')
    // 静置后一次跨过半屏，第一批仍需等一个稳定帧。其间继续滚动不能提前开始。
    await vi.advanceTimersByTimeAsync(120)
    Object.defineProperty(wall.element, 'clientHeight', { value: 600 })
    wall.element.scrollTop = 480
    await wall.trigger('scroll')
    enter.get(pending.element)!(true)
    await nextTick()
    const abandoned = pending.get('img').element
    expect(abandoned.hasAttribute('src')).toBe(false)
    await vi.advanceTimersByTimeAsync(16)
    await wall.trigger('scroll')
    await vi.advanceTimersByTimeAsync(16)
    expect(abandoned.hasAttribute('src')).toBe(false)
    wrapper.unmount()
    unmounted = true
    await vi.advanceTimersByTimeAsync(120)
    expect(abandoned.hasAttribute('src')).toBe(false)
  }
  finally {
    if (!unmounted) { wrapper.unmount() }
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  }
})
