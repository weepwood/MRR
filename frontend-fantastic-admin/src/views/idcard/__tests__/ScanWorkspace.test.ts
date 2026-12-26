import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'

import ScanImgPage from '../ScanWorkspace.vue'

// 身份证查询命中区间内病案后会自动加载图片，借此走通页面的真实数据链路。
const { getBAHByIdCard, getImgApiByBah, updateImageType } = vi.hoisted(() => ({
  getBAHByIdCard: vi.fn(),
  getImgApiByBah: vi.fn(),
  updateImageType: vi.fn(),
}))
vi.mock('@/api/modules/search', () => ({ getBAHByIdCard }))
vi.mock('@/api/modules/image', () => ({
  getImgApiByBah,
  updateImageType,
}))
vi.mock('element-plus', () => ({
  ElMessage: Object.assign(vi.fn(), { error: vi.fn(), success: vi.fn() }),
}))

const edit = ref(true)
const read = ref(true)
vi.mock('@/utils/session', () => ({ hasPermission: (key: string) => key === 'record:edit' ? edit.value : read.value }))
const record = { id: 1, bah: '00790000', department: '内科', name: '测试', admissionTime: '2019-01-01T00:00:00' }
const imageList = [
  { id: 11, bah: '00790000', btype: 1, pages: 1, img_url: 'https://example.test/p1.jpg' },
  { id: 12, bah: '00790000', btype: 1, pages: 2, img_url: 'https://example.test/p2.jpg' },
  { id: 13, bah: '00790000', btype: 1, pages: 3, img_url: 'https://example.test/p3.jpg' },
]

// el-image 用原生 img 转发 load/error，父组件的失败/重试逻辑走的仍是组件事件契约。
const ElImageStub = {
  name: 'GalleryImageStub',
  props: ['src'],
  emits: ['load', 'error', 'show', 'switch', 'close'],
  template: '<div class="el-image-stub"><img class="stub-img" :src="src" @load="$emit(\'load\', $event)" @error="$emit(\'error\', $event)"></div>',
}

function mountPage() {
  return mount(ScanImgPage, {
    // attach 到真实 document，焦点移入/归还的断言才有意义
    attachTo: document.body,
    props: { idCard: '110101199001011234' },
    global: {
      stubs: {
        'el-image': ElImageStub,
        'MrrTooltip': { template: '<span><slot /></span>' },
        'el-icon': { template: '<span><slot /></span>' },
        'el-button': { emits: ['click'], template: '<button @click="$emit(\'click\')"><slot /></button>' },
        'AppLoading': { template: '<div class="app-loading" />' },
        'AppEmpty': { props: ['description'], template: '<div class="app-empty">{{ description }}</div>' },
        'AppError': { props: ['message'], template: '<div class="app-error">{{ message }}<button class="app-error-retry" @click="$emit(\'retry\')">重试</button></div>' },
      },
    },
  })
}

async function mountLoadedPage() {
  const wrapper = mountPage()
  await flushPromises()
  await flushPromises()
  expect(wrapper.findAll('.thumb-item')).toHaveLength(3)
  return wrapper
}

function activeThumbIndex(wrapper: ReturnType<typeof mountPage>) {
  return wrapper.findAll('.thumb-item').findIndex(item => item.classes().includes('active'))
}

describe('scan-img 查看器小修包', () => {
  beforeEach(() => {
    read.value = true
    edit.value = true
    getBAHByIdCard.mockReset().mockResolvedValue({ data: [record] })
    getImgApiByBah.mockReset().mockResolvedValue({ data: imageList })
  })

  it('精确查询混入其他号码时拒绝整批并阻止自动读图', async () => {
    getBAHByIdCard.mockResolvedValueOnce({ data: [record, { ...record, bah: '00790001', idCard: '0'.repeat(15), name: 'synthetic-other' }] })
    const wrapper = mountPage()
    await flushPromises()
    expect(getImgApiByBah).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('synthetic-other')
    expect(wrapper.get('[role=alert]').text()).toContain('查询失败')
    wrapper.unmount()
  })

  it.each([403, 503])('切换住院后同一会话的迟到影像错误 %i', async (status) => {
    let reject!: (error: unknown) => void
    getBAHByIdCard.mockResolvedValueOnce({ data: [record, { ...record, id: 2, bah: '00790001' }] })
    getImgApiByBah.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
      .mockResolvedValueOnce({ data: imageList.map(row => ({ ...row, bah: '00790001' })) })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('.id-result-item')[1].trigger('click')
    await flushPromises()
    expect(getImgApiByBah).toHaveBeenCalledTimes(2)
    expect(wrapper.find('.stub-img').exists()).toBe(true)
    reject({ response: { status } })
    await flushPromises()
    expect(wrapper.emitted('denied')?.length ?? 0).toBe(status === 403 ? 1 : 0)
    expect(wrapper.findAll('.id-result-item')).toHaveLength(status === 403 ? 0 : 2)
    expect(wrapper.find('.stub-img').exists()).toBe(status !== 403)
    wrapper.unmount()
  })

  it('改类请求在切换住院后被拒仍清除同一会话数据', async () => {
    let reject!: (error: unknown) => void
    getBAHByIdCard.mockResolvedValueOnce({ data: [record, { ...record, id: 2, bah: '00790001' }] })
    updateImageType.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
    const wrapper = await mountLoadedPage()
    await wrapper.get('.type-picker-toggle').trigger('click')
    await wrapper.get('.type-option:not(.active)').trigger('click')
    expect(updateImageType).toHaveBeenCalledOnce()
    await wrapper.findAll('.id-result-item')[1].trigger('click')
    await flushPromises()
    reject({ response: { status: 401 } })
    await flushPromises()
    expect(wrapper.emitted('denied')).toHaveLength(1)
    expect(wrapper.findAll('.id-result-item')).toHaveLength(0)
    wrapper.unmount()
  })

  it('旧页面卸载后影像拒绝不影响新会话', async () => {
    let reject!: (error: unknown) => void
    getImgApiByBah.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
    const old = mountPage()
    await flushPromises()
    expect(getImgApiByBah).toHaveBeenCalledOnce()
    old.unmount()
    const current = await mountLoadedPage()
    reject({ response: { status: 403 } })
    await flushPromises()
    expect(old.emitted('denied')).toBeUndefined()
    expect(current.find('.stub-img').exists()).toBe(true)
    current.unmount()
  })

  it('身份查询被拒时通知父页面销毁明文且不读取影像', async () => {
    getBAHByIdCard.mockRejectedValueOnce({ response: { status: 403 } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.emitted('denied')).toHaveLength(1)
    expect(getImgApiByBah).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('离开时取消查询，忽略未响应取消的迟到结果', async () => {
    let resolve!: (value: unknown) => void
    getBAHByIdCard.mockReturnValueOnce(new Promise((done) => { resolve = done }))
    const wrapper = mountPage()
    await flushPromises()
    const signal = getBAHByIdCard.mock.calls[0][1] as AbortSignal
    wrapper.unmount()
    expect(signal.aborted).toBe(true)
    resolve({ data: [record] })
    await flushPromises()
    expect(getImgApiByBah).not.toHaveBeenCalled()
  })

  it('异常响应不能展示为查无记录', async () => {
    getBAHByIdCard.mockResolvedValueOnce({ data: null })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('查询失败')
    expect(wrapper.text()).not.toContain('未查询到相关住院记录')
    wrapper.unmount()
  })

  it('使用患者查询接口的小写入院时间，兼容旧响应并隐藏无效值', async () => {
    getBAHByIdCard.mockResolvedValueOnce({ data: [
      { id: 1, bah: '00790000', admissiontime: '2024-09-05 08:30:00' },
      { ...record, id: 2, bah: '00790001' },
      { id: 3, bah: '00790002', admissiontime: 'invalid' },
    ] })
    const wrapper = mountPage()
    await flushPromises()
    const times = wrapper.findAll('.rec-time').map(item => item.text())
    expect(times[0]).toContain('2024')
    expect(times[1]).toContain('2019')
    expect(times[2]).toBe('-')
    wrapper.unmount()
  })

  it('不自动选择重复、异常或上架号矛盾的历史患者记录', async () => {
    getBAHByIdCard.mockResolvedValueOnce({ data: [
      record,
      { ...record, id: 2, bah: '790000', sjh: '123' },
      { ...record, id: 3, bah: 'X00790001' },
      { ...record, id: 4, bah: '00790002', sjh: '456' },
    ] })
    const wrapper = mountPage()
    await flushPromises()
    expect(getImgApiByBah).not.toHaveBeenCalled()
    expect(wrapper.findAll('.id-result-item')).toHaveLength(4)
    for (const item of wrapper.findAll('.id-result-item')) {
      expect(item.attributes('aria-disabled')).toBe('true')
      await item.trigger('keydown.enter')
      await item.trigger('click')
    }
    expect(getImgApiByBah).not.toHaveBeenCalled()
    expect(wrapper.findAll('[aria-current="true"]')).toHaveLength(0)
    wrapper.unmount()
  })

  it('返回其他病案的影像时不展示混合列表', async () => {
    getImgApiByBah.mockResolvedValueOnce({ data: [imageList[0], { ...imageList[1], bah: '00790001' }] })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findAll('.thumb-item')).toHaveLength(0)
    expect(wrapper.text()).toContain('影像编号与当前病案不一致')
    wrapper.unmount()
  })

  it('普通滚轮不切页，Ctrl+滚轮才切到下一页', async () => {
    const wrapper = await mountLoadedPage()
    const viewer = wrapper.get('.viewer-source')
    expect(activeThumbIndex(wrapper)).toBe(0)

    await viewer.trigger('wheel', { deltaY: 120 })
    expect(activeThumbIndex(wrapper)).toBe(0)

    await viewer.trigger('wheel', { deltaY: 120, ctrlKey: true })
    expect(activeThumbIndex(wrapper)).toBe(1)
    wrapper.unmount()
  })

  it('缩略图加载失败进入显式失败态，点击重试后清除失败态并重挂图片', async () => {
    const wrapper = await mountLoadedPage()
    const firstThumb = wrapper.findAll('.thumb-item')[0]
    await firstThumb.get('.stub-img').trigger('error')

    const failed = wrapper.findAll('.thumb-item')[0].get('.thumb-load-failed')
    expect(failed.text()).toContain('加载失败，点击重试')
    expect(failed.attributes('role')).toBe('button')

    await failed.trigger('click')
    const retriedThumb = wrapper.findAll('.thumb-item')[0]
    expect(retriedThumb.find('.thumb-load-failed').exists()).toBe(false)
    expect(retriedThumb.find('.stub-img').exists()).toBe(true)
    wrapper.unmount()
  })

  it('全屏只预加载相邻页，换页、关闭及卸载释放旧引用', async () => {
    const wrapper = await mountLoadedPage()
    const requests: HTMLImageElement[] = []
    vi.stubGlobal('Image', class {
      constructor() {
        const img = document.createElement('img')
        requests.push(img)
        return img
      }
    })
    try {
      const viewer = wrapper.get('.viewer-source').getComponent({ name: 'GalleryImageStub' })
      const activeUrls = () => requests.filter(img => img.hasAttribute('src')).map(img => img.src)
      viewer.vm.$emit('show')
      await flushPromises()
      expect(activeUrls()).toEqual([imageList[1].img_url])
      viewer.vm.$emit('switch', 1)
      await flushPromises()
      expect(activeUrls()).toEqual([imageList[0].img_url, imageList[2].img_url])
      viewer.vm.$emit('close')
      await flushPromises()
      expect(activeUrls()).toEqual([])
      wrapper.get('.viewer-source').getComponent({ name: 'GalleryImageStub' }).vm.$emit('show')
      await flushPromises()
      expect(activeUrls()).toHaveLength(2)
    }
    finally {
      wrapper.unmount()
      vi.unstubAllGlobals()
    }
    expect(requests.every(img => !img.hasAttribute('src'))).toBe(true)
  })

  it('主图加载失败显示 AppError，重试后恢复图片', async () => {
    const wrapper = await mountLoadedPage()
    await wrapper.get('.viewer-source .stub-img').trigger('error')

    const error = wrapper.get('.viewer-source .app-error')
    expect(error.text()).toContain('图片加载失败')

    await error.get('.app-error-retry').trigger('click')
    expect(wrapper.find('.viewer-source .app-error').exists()).toBe(false)
    expect(wrapper.find('.viewer-source .stub-img').exists()).toBe(true)
    wrapper.unmount()
  })

  it('切换类型按钮打开浮层，Esc 关闭并把焦点还给按钮', async () => {
    const wrapper = await mountLoadedPage()
    const toggle = wrapper.get('.type-picker-toggle')
    await toggle.trigger('click')
    await flushPromises()
    expect(wrapper.find('.type-picker').exists()).toBe(true)

    await wrapper.get('.type-picker').trigger('keydown.esc')
    expect(wrapper.find('.type-picker').exists()).toBe(false)
    expect(document.activeElement).toBe(toggle.element)
    wrapper.unmount()
  })
  it('撤销改类权限关闭选单，撤销读取清空缩略图和患者', async () => {
    const wrapper = await mountLoadedPage()
    try {
      await wrapper.get('.type-picker-toggle').trigger('click')
      edit.value = false
      await flushPromises()
      expect(wrapper.find('.type-picker').exists()).toBe(false)
      expect(wrapper.find('.type-picker-toggle').exists()).toBe(false)
      read.value = false
      await flushPromises()
      expect(wrapper.findAll('.thumb-item')).toHaveLength(0)
      expect(wrapper.text()).not.toContain(record.bah)
    }
    finally { wrapper.unmount() }
  })
})
