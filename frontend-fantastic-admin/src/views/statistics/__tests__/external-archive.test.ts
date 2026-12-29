import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import ExternalArchivePage from '../external-archive.vue'

const api = vi.hoisted(() => ({
  clearExternalArchiveSession: vi.fn(),
  exchangeExternalArchiveTicket: vi.fn(),
  getExternalArchiveContext: vi.fn(),
  setExternalArchiveSession: vi.fn(),
}))

const router = vi.hoisted(() => ({
  back: vi.fn(),
  replace: vi.fn(),
}))

const route = vi.hoisted(() => ({
  name: 'externalArchive',
  query: {
    ticket: 'ticket-123',
  } as Record<string, string>,
}))

vi.mock('@/api/modules/external-archive', () => api)
vi.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => router,
}))

const session = {
  clientId: 'his',
  externalUserId: 'doctor-1',
  allowDownload: false,
  expiresIn: 600,
  cases: [
    {
      bah: '123456',
      patientName: '测试患者',
    },
  ],
}

const stubs = {
  'el-button': {
    emits: ['click'],
    template: '<button type="button" @click="$emit(\'click\')"><slot /></button>',
  },
  'el-result': {
    props: ['title', 'subTitle', 'icon'],
    template: '<section class="result-stub"><h1>{{ title }}</h1><p>{{ subTitle }}</p><slot name="extra" /></section>',
  },
}

function mountPage() {
  return mount(ExternalArchivePage, {
    global: { stubs },
  })
}

describe('external archive timeout recovery', () => {
  beforeEach(() => {
    sessionStorage.clear()
    route.query = { ticket: 'ticket-123' }
    api.clearExternalArchiveSession.mockReset()
    api.exchangeExternalArchiveTicket.mockReset()
    api.getExternalArchiveContext.mockReset()
    api.setExternalArchiveSession.mockReset()
    router.back.mockReset()
    router.replace.mockReset().mockResolvedValue(undefined)
  })

  it.each(['success', 'failure'])('卸载后忽略迟到的票据交换 %s', async (outcome) => {
    let finish!: () => void
    api.exchangeExternalArchiveTicket.mockImplementationOnce(() => new Promise((resolve, reject) => {
      finish = () => outcome === 'success' ? resolve({ data: session }) : reject(new Error('expired'))
    }))
    const page = mountPage()
    page.unmount()
    api.clearExternalArchiveSession.mockClear()
    finish()
    await flushPromises()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
    expect(api.clearExternalArchiveSession).not.toHaveBeenCalled()
    expect(router.replace).not.toHaveBeenCalled()
  })

  it('redirects to the current archive page after the Ticket is exchanged', async () => {
    api.exchangeExternalArchiveTicket.mockResolvedValue({ data: session })

    mountPage()
    await flushPromises()

    expect(api.setExternalArchiveSession).toHaveBeenCalledWith(session)
    expect(router.replace).toHaveBeenCalledWith({
      path: '/archive',
      query: { external: 'ticket', bah: '123456' },
    })
    expect(sessionStorage.getItem('MRR-EXTERNAL-ARCHIVE:session')).toBeNull()
  })

  it.each(['ticket', 'cookie'])('指定住院记录与 %s 返回的授权不匹配时不能回退到首项', async (entry) => {
    route.query = { bah: '000123', sjh: '02', ...(entry === 'ticket' ? { ticket: 'synthetic' } : {}) }
    const grant = { ...session, cases: [{ bah: '000123', sjh: '01' }, { bah: '123', sjh: '02' }] }
    const request = entry === 'ticket' ? api.exchangeExternalArchiveTicket : api.getExternalArchiveContext
    request.mockResolvedValueOnce({ data: grant })
    const wrapper = mountPage()
    await flushPromises()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
    expect(router.replace).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('重新发起访问')
    wrapper.unmount()
  })

  it('明确传入匹配的病案号和上架号时只打开对应的住院记录', async () => {
    route.query = { ticket: 'synthetic', bah: '000123', sjh: '02' }
    const grant = { ...session, cases: [{ bah: '000123', sjh: '01' }, { bah: '000123', sjh: '02' }] }
    api.exchangeExternalArchiveTicket.mockResolvedValueOnce({ data: grant })
    const wrapper = mountPage()
    await flushPromises()
    expect(api.setExternalArchiveSession).toHaveBeenCalledWith(grant)
    expect(router.replace).toHaveBeenCalledWith({ path: '/archive', query: { external: 'ticket', bah: '000123', sjh: '02' } })
    wrapper.unmount()
  })

  it('时间无效的外部授权不能跳转到档案页', async () => {
    api.exchangeExternalArchiveTicket.mockResolvedValue({ data: { ...session, expiresIn: 0 } })
    const wrapper = mountPage()
    await flushPromises()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
    expect(router.replace).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('clears unverified memory state and offers recovery actions after a timeout', async () => {
    api.exchangeExternalArchiveTicket.mockRejectedValue({
      code: 'ECONNABORTED',
      message: 'timeout of 60000ms exceeded',
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('连接时间较长')
    expect(wrapper.text()).toContain('继续等待')
    expect(wrapper.text()).toContain('重新尝试')
    expect(wrapper.text()).toContain('返回上一页')
    expect(api.clearExternalArchiveSession).toHaveBeenCalled()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
  })

  it('continues with a longer timeout using the same ticket, never an unrelated cookie', async () => {
    api.exchangeExternalArchiveTicket.mockRejectedValueOnce({
      code: 'ETIMEDOUT',
      message: 'request timed out',
    })
    api.getExternalArchiveContext.mockResolvedValueOnce({ data: { ...session, externalUserId: 'old-cookie' } })
    api.exchangeExternalArchiveTicket.mockResolvedValueOnce({ data: session })

    const wrapper = mountPage()
    await flushPromises()

    const continueButton = wrapper.findAll('button').find(button => button.text() === '继续等待')
    expect(continueButton).toBeDefined()
    await continueButton!.trigger('click')
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(api.getExternalArchiveContext).not.toHaveBeenCalled()
    expect(api.exchangeExternalArchiveTicket).toHaveBeenLastCalledWith('ticket-123', { timeout: 180_000, signal: expect.any(AbortSignal) })
    expect(api.setExternalArchiveSession).toHaveBeenCalledWith(session)
    expect(router.replace).toHaveBeenCalledWith({
      path: '/archive',
      query: { external: 'ticket', bah: '123456' },
    })
  })

  it('still treats explicit authorization rejection as a terminal error', async () => {
    api.exchangeExternalArchiveTicket.mockRejectedValue({
      message: '外部影像访问票据无效或已过期',
      response: { status: 403 },
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('无法访问影像档案袋')
    expect(wrapper.text()).not.toContain('继续等待')
    expect(api.clearExternalArchiveSession).toHaveBeenCalled()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
  })
  it('离开票据交换页后迟到成功不能恢复会话或导航', async () => {
    let resolve!: (value: unknown) => void
    api.exchangeExternalArchiveTicket.mockReturnValueOnce(new Promise((r) => { resolve = r }))
    const wrapper = mountPage()
    wrapper.unmount()
    resolve({ data: session })
    await flushPromises()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
    expect(router.replace).not.toHaveBeenCalled()
  })
  it('离开旧交换页后迟到错误不能清除新会话', async () => {
    let reject!: (reason: unknown) => void
    api.exchangeExternalArchiveTicket.mockReturnValueOnce(new Promise((_r, j) => { reject = j }))
    const wrapper = mountPage()
    wrapper.unmount()
    api.clearExternalArchiveSession.mockClear()
    reject({ response: { status: 401 } })
    await flushPromises()
    expect(api.clearExternalArchiveSession).not.toHaveBeenCalled()
  })
  it('已消费票据的重试不读取旧Cookie并提示重新发起', async () => {
    api.exchangeExternalArchiveTicket.mockRejectedValueOnce({ code: 'ETIMEDOUT' })
      .mockRejectedValueOnce({ response: { status: 401 } })
    api.getExternalArchiveContext.mockResolvedValue({ data: session })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '重新尝试')!.trigger('click')
    await flushPromises()
    expect(api.getExternalArchiveContext).not.toHaveBeenCalled()
    expect(api.setExternalArchiveSession).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('请从外部系统重新发起访问')
    wrapper.unmount()
  })
  it('无票据入口仍允许恢复已授权Cookie上下文', async () => {
    route.query = {}
    api.getExternalArchiveContext.mockResolvedValueOnce({ data: session })
    const wrapper = mountPage()
    await flushPromises()
    expect(api.getExternalArchiveContext).toHaveBeenCalledOnce()
    expect(api.setExternalArchiveSession).toHaveBeenCalledWith(session)
    expect(router.replace).toHaveBeenCalledOnce()
    wrapper.unmount()
  })
})
