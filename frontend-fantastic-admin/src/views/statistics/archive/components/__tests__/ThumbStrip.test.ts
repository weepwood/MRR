import type { GalleryImage } from '../../types'
import { shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import { nextTick, ref } from 'vue'
import ThumbStrip from '../ThumbStrip.vue'

it('小档换号每张只核对一次勾选，键盘定位复用结果，改选时刷新', async () => {
  const rows = (base: number) => Array.from({ length: 6 }, (_, i) => ({
    id: base + i,
    imageUrl: `/synthetic/${base + i}.png`,
    btype: 3,
  } as GalleryImage))
  const selected = ref(202)
  const isSelected = vi.fn((img: GalleryImage) => img.id === selected.value)
  const wrapper = shallowMount(ThumbStrip, {
    attachTo: document.body,
    props: { images: rows(100), selectedIndex: 0, isSelected },
  })
  try {
    await nextTick()
    await nextTick()
    isSelected.mockClear()
    await wrapper.setProps({ images: rows(200) })
    await nextTick()
    expect(wrapper.findAll('.thumb-media img').map(img => img.attributes('src'))).toEqual(rows(200).map(row => row.imageUrl))
    expect(wrapper.find('.thumb-item.checked img').attributes('src')).toBe('/synthetic/202.png')
    expect(isSelected).toHaveBeenCalledTimes(6)
    const cards = wrapper.findAll<HTMLElement>('.thumb-item')
    cards[0].element.focus()
    const move = wrapper.setProps({ selectedIndex: 4 })
    wrapper.vm.scrollToIndex(4)
    await move
    await nextTick()
    expect(document.activeElement).toBe(cards[4].element)
    expect(isSelected).toHaveBeenCalledTimes(6)
    selected.value = 204
    await nextTick()
    expect(wrapper.findAll('.thumb-item.checked')).toHaveLength(1)
    expect(cards[2].find('.thumb-check').attributes('aria-checked')).toBe('false')
    expect(cards[4].find('.thumb-check').attributes('aria-checked')).toBe('true')
    expect(cards[4].find('.thumb-check svg').exists()).toBe(true)
  }
  finally { wrapper.unmount() }
})
