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
    expect(distant).toHaveBeenCalled()
    distant.mockClear()
    intersect(true)
    await nextTick()
    expect(wrapper.get('.archive-wall-card img').attributes('src')).toBe('/synthetic/0.png')
    intersect(false)
    await nextTick()
    expect(wrapper.find('.archive-wall-card img').exists()).toBe(false)
    expect(distant).not.toHaveBeenCalled()
  }
  finally { wrapper.unmount(); vi.unstubAllGlobals() }
})
