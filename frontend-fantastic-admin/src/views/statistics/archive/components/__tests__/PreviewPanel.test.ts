import type { GalleryImage } from '../../types'
import { shallowMount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import PreviewPanel from '../PreviewPanel.vue'

vi.mock('element-plus/es/components/image-viewer/style/css', () => ({}))
vi.mock('../PreviewActionBar.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../PreviewViewerToolbar.vue', () => ({ default: { template: '<div />' } }))

afterEach(() => vi.unstubAllGlobals())

describe('连续影像滚动同步', () => {
  it('以视口中心识别超高影像，列表替换和卸载取消旧帧', async () => {
    const frames = new Map<number, FrameRequestCallback>()
    let frameId = 0
    vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
      frames.set(++frameId, callback)
      return frameId
    })
    vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id))
    const onSelect = vi.fn()
    const wrapper = shallowMount(PreviewPanel, {
      props: { image: { imageUrl: '/a.png' } as GalleryImage, previewList: ['/a.png', '/b.png', '/c.png'], index: 0, total: 3, isSelected: false, displayMode: 'scroll', onSelect },
      global: { directives: { loading: () => {} } },
    })
    const runFrame = () => {
      const callbacks = [...frames.values()]
      frames.clear()
      callbacks.forEach(callback => callback(0))
    }
    try {
      await nextTick()
      await nextTick()
      await nextTick()
      const stage = wrapper.get('.preview-stage')
      const element = stage.element as HTMLElement
      Object.defineProperty(element, 'clientHeight', { configurable: true, value: 300 })
      vi.spyOn(element, 'getBoundingClientRect').mockReturnValue({ top: 0, bottom: 300 } as DOMRect)
      wrapper.findAll('.continuous-page').forEach((page, index) => {
        const el = page.element as HTMLElement
        Object.defineProperty(el, 'clientHeight', { configurable: true, value: 1000 })
        vi.spyOn(el, 'getBoundingClientRect').mockImplementation(() => ({ top: index * 1016 - element.scrollTop, bottom: index * 1016 + 1000 - element.scrollTop } as DOMRect))
      })
      // The images are already rendered while patient metadata is pending.
      await wrapper.setProps({ loading: true })
      element.scrollTop = 1200
      await stage.trigger('scroll')
      runFrame()
      expect(onSelect.mock.calls).toEqual([[1]])
      await wrapper.setProps({ index: 1 })
      expect(element.scrollTop).toBe(1200)
      await wrapper.setProps({ loading: false })
      element.scrollTop = 2300
      await stage.trigger('scroll')
      expect(frames.size).toBe(1)
      const viewer = wrapper.vm as unknown as { openImageViewer: () => void, closeImageViewer: () => void }
      viewer.openImageViewer()
      runFrame()
      expect(onSelect.mock.calls).toEqual([[1]])
      viewer.closeImageViewer()
      await nextTick()
      await stage.trigger('scroll')
      expect(frames.size).toBe(1)
      await wrapper.setProps({ previewList: ['/d.png', '/e.png'], total: 2, index: 0 })
      await nextTick()
      expect(frames.size).toBe(0)
      runFrame()
      expect(onSelect.mock.calls).toEqual([[1]])
      element.scrollTop += 100
      await stage.trigger('scroll')
      wrapper.unmount()
      expect(frames.size).toBe(0)
      runFrame()
      expect(onSelect.mock.calls).toEqual([[1]])
    }
    finally {
      if (wrapper.exists()) { wrapper.unmount() }
    }
  })
})
