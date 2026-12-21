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
    global: { directives: { loading: () => {} } },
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
