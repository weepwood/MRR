import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import { computed, defineComponent, h, nextTick, ref } from 'vue'
import { useThumbLayout } from '../useThumbLayout'

function fixture() {
  const key = ref(1)
  const root = ref<HTMLElement | null>(null)
  const count = ref(43)
  const images = computed(() => Array.from({ length: count.value }, (_, i) => i))
  const mode = ref<'thumb' | 'list'>('thumb')
  let layout!: ReturnType<typeof useThumbLayout>
  const wrapper = mount(defineComponent({
    setup() {
      layout = useThumbLayout(root, mode, ref(180), ref(20), () => images.value)
      return () => h('div', { key: key.value, ref: root })
    },
  }))
  return { key, root, count, mode, layout, wrapper }
}

describe('缩略图滚动加载', () => {
  it('滚动到底不会超过实际图片数，列表虚拟化时不累加缩略图', async () => {
    const { root, layout, mode, count, wrapper } = fixture()
    try {
      await nextTick()
      for (let i = 0; i < 50; i++) { root.value!.dispatchEvent(new Event('scroll')) }
      expect(layout.visibleCount.value).toBe(43)
      mode.value = 'list'
      count.value = 600
      await nextTick()
      await nextTick()
      const before = layout.visibleCount.value
      root.value!.dispatchEvent(new Event('scroll'))
      expect(layout.visibleCount.value).toBe(before)
    }
    finally { wrapper.unmount() }
  })

  it('替换或卸载容器后，旧元素滚动不会触发额外加载', async () => {
    const { root, layout, key, wrapper } = fixture()
    const previous = root.value!
    key.value++
    await nextTick()
    const current = root.value!
    const initial = layout.visibleCount.value
    try {
      previous.dispatchEvent(new Event('scroll'))
      expect(layout.visibleCount.value).toBe(initial)
      current.dispatchEvent(new Event('scroll'))
      expect(layout.visibleCount.value).toBeGreaterThan(initial)
    }
    finally { wrapper.unmount() }
    const last = layout.visibleCount.value
    expect(root.value).toBeNull()
    current.dispatchEvent(new Event('scroll'))
    expect(layout.visibleCount.value).toBe(last)
  })
})
