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
      attachTo: document.body,
      props: { image: { imageUrl: '/a.png' } as GalleryImage, previewList: ['/a.png', '/b.png', '/c.png'], index: 0, total: 3, isSelected: false, displayMode: 'scroll', onSelect },
      global: { directives: { loading: () => {} }, stubs: { ElButton: true, ContinuousPageBatch: false } },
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
      await wrapper.setProps({ index: 1, image: { imageUrl: '/b.png' } as GalleryImage })
      expect(element.scrollTop).toBe(1200)
      await wrapper.setProps({ loading: false })
      element.scrollTop = 2300
      await stage.trigger('scroll')
      expect(frames.size).toBe(1)
      const viewer = wrapper.vm
      viewer.openImageViewer()
      expect(viewer.isImageViewerOpen).toBe(false)
      expect(frames.size).toBe(1)
      // jsdom 不实际下载图片，模拟同一页的原图完成加载。
      const image = wrapper.findAll('.continuous-page img')[1]
      Object.defineProperties(image.element, {
        complete: { value: true },
        naturalWidth: { value: 600 },
        naturalHeight: { value: 1000 },
      })
      await image.trigger('load')
      viewer.openImageViewer()
      expect(viewer.isImageViewerOpen).toBe(true)
      runFrame()
      expect(onSelect.mock.calls).toEqual([[1]])
      viewer.closeImageViewer()
      await nextTick()
      await stage.trigger('scroll')
      expect(frames.size).toBe(1)
      await wrapper.setProps({ previewList: ['/d.png', '/e.png'], total: 2, index: 0, image: { imageUrl: '/d.png' } as GalleryImage })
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

it('返回旧页时必须等新实例加载完成才预取，当前页失败立即停止预取', async () => {
  vi.useFakeTimers()
  const created: HTMLImageElement[] = []
  vi.stubGlobal('Image', class {
    constructor() {
      const image = document.createElement('img')
      created.push(image)
      return image
    }
  })
  const urls = ['/a.png', '/b.png']
  const row = (index: number) => ({ index, image: { imageUrl: urls[index] } as GalleryImage })
  const wrapper = shallowMount(PreviewPanel, {
    props: { ...row(0), previewList: urls, total: 2, isSelected: false, displayMode: 'single' },
    global: { directives: { loading: () => {} }, stubs: { ElButton: true } },
  })
  const ready = () => {
    const target = document.createElement('img')
    target.src = urls[0]
    Object.defineProperties(target, { naturalWidth: { value: 1200 }, naturalHeight: { value: 1500 } })
    wrapper.getComponent({ name: 'LongImageReader' }).vm.$emit('ready', { target })
  }
  try {
    ready()
    await nextTick()
    await wrapper.setProps(row(1))
    await wrapper.setProps(row(0))
    await vi.advanceTimersByTimeAsync(250)
    expect(created).toHaveLength(0)
    ready()
    await nextTick()
    await vi.advanceTimersByTimeAsync(250)
    expect(created).toHaveLength(1)
    wrapper.getComponent({ name: 'LongImageReader' }).vm.$emit('failed')
    await nextTick()
    expect(created[0].hasAttribute('src')).toBe(false)
  }
  finally { wrapper.unmount(); vi.useRealTimers() }
})
