import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import OcrPanel from '../OcrPanel.vue'

const api = vi.hoisted(() => ({
  getOcrFact: vi.fn(),
  getOcrJobs: vi.fn(),
  createOcrJob: vi.fn(),
  cancelOcrJob: vi.fn(),
  getOcrJob: vi.fn(),
}))
vi.mock('@/api/modules/ocr', () => api)
const permissions = reactive({ read: true, text: true })
vi.mock('@/utils/session', () => ({ hasPermission: (p: string) => p === 'ocr:read' ? permissions.read : p === 'ocr:text-read' ? permissions.text : true }))
vi.mock('../ClassificationReview.vue', () => ({ default: { template: '<div />' } }))
const session = reactive({ token: 'synthetic-a', sessionEpoch: 1 })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session }))

function panel() {
  return mount(OcrPanel, {
    props: { scanId: 11, unclassified: true, expectedArchiveId: 1 },
    global: {
      stubs: {
        'el-config-provider': { template: '<div><slot /></div>' },
        'el-button': { template: '<button><slot /></button>' },
        'MrrDrawer': { props: ['modelValue', 'footer', 'size', 'destroyOnClose'], template: '<div v-if="modelValue"><slot /></div>' },
        'el-alert': { props: ['title'], template: '<p>{{ title }}</p>' },
        'el-input': {
          props: ['modelValue', 'type', 'readonly'],
          template: `<textarea v-if="type === 'textarea'" :value="modelValue" :readonly="readonly" /><input v-else :value="modelValue" :readonly="readonly" />`,
        },
        'el-tag': true,
        'el-progress': true,
      },
    },
  })
}

describe('病案工作台 OCR 身份隔离', () => {
  beforeEach(() => { permissions.read = true; permissions.text = true; vi.resetAllMocks() })
  it.each(['CANCELLED', 'CANCEL_REQUESTED'])('取消返回 %s 后旧进度不能重新开放取消', async (status) => {
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 1, status: 'PENDING' } })
    api.getOcrJobs.mockResolvedValue({ data: [{ id: 'task', archiveId: 1 }] })
    api.getOcrJob.mockResolvedValue({ data: { id: 'task', archiveId: 1, status: 'RUNNING' } })
    api.cancelOcrJob.mockResolvedValue({ data: { id: 'task', archiveId: 1, status } })
    vi.useFakeTimers()
    let resolveLate!: (response: unknown) => void
    const wrapper = panel()
    try {
      await wrapper.get('button').trigger('click')
      await flushPromises()
      const vm = wrapper.vm as any
      api.getOcrJob.mockImplementationOnce(() => new Promise((resolve) => { resolveLate = resolve }))
      await vi.advanceTimersByTimeAsync(3000)
      await vm.cancel()
      resolveLate({ data: { id: 'task', archiveId: 1, status: 'RUNNING' } })
      await flushPromises()
      expect(vm.job.status).toBe(status)
      expect(vm.tracking).toBe(status === 'CANCEL_REQUESTED')
      await vm.cancel()
      expect(api.cancelOcrJob).toHaveBeenCalledTimes(1)
      api.getOcrJob.mockResolvedValue({ data: { id: 'task', archiveId: 1, status: 'CANCELLED' } })
      await vi.advanceTimersByTimeAsync(3000)
      expect(vm.job.status).toBe('CANCELLED')
      expect(vm.tracking).toBe(false)
      expect(api.getOcrJob).toHaveBeenCalledTimes(status === 'CANCELLED' ? 2 : 3)
    }
    finally { wrapper.unmount(); vi.useRealTimers() }
  })

  it.each(['list', 'poll', 'cancel'])('%s 拒绝访问时关闭抽屉并清除全文', async (step) => {
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 1, text: '合成文字' } })
    api.getOcrJobs.mockResolvedValue({ data: [{ id: 'task', archiveId: 1 }] })
    api.getOcrJob.mockResolvedValue({ data: { id: 'task', archiveId: 1, status: 'RUNNING' } })
    const denied = { code: 403 }
    if (step === 'list') { api.getOcrJobs.mockRejectedValueOnce(denied) }
    if (step === 'poll') { api.getOcrJob.mockRejectedValueOnce(denied) }
    const wrapper = panel()
    try {
      await wrapper.get('button').trigger('click')
      await flushPromises()
      const vm = wrapper.vm as any
      if (step === 'cancel') {
        api.cancelOcrJob.mockRejectedValueOnce(denied)
        await vm.cancel()
      }
      expect(vm.open).toBe(false)
      expect(vm.fact).toBeNull()
      expect(vm.job).toBeNull()
    }
    finally { wrapper.unmount() }
  })

  it('读取、低置信度、成功、未知和失败状态不会混淆', async () => {
    let resolve!: (value: unknown) => void
    api.getOcrFact.mockImplementationOnce(() => new Promise(r => resolve = r))
    api.getOcrJobs.mockResolvedValue({ data: [] })
    const wrapper = panel()
    await wrapper.setProps({ inline: true })
    await wrapper.get('button').trigger('click')
    const tag = () => wrapper.get('.mrr-status-tag')
    expect(tag().text()).toBe('正在读取')
    expect(tag().classes()).toContain('mrr-status-tag--info')
    resolve({ data: { scanId: 11, archiveId: 1, status: 'LOW_CONFIDENCE' } })
    await flushPromises()
    expect(tag().text()).toBe('文字质量较低')
    expect(tag().classes()).toContain('mrr-status-tag--warning')
    const refresh = () => wrapper.findAll('button').find(b => b.text() === '刷新')!.trigger('click')
    for (const [status, label, tone] of [['SUCCEEDED', '识别完成', 'success'], ['FUTURE_STATE', 'FUTURE_STATE', 'neutral'], ['FAILED', '识别失败', 'danger']]) {
      api.getOcrFact.mockResolvedValueOnce({ data: { scanId: 11, archiveId: 1, status } })
      await refresh()
      await flushPromises()
      expect(tag().text()).toBe(label)
      expect(tag().classes()).toContain(`mrr-status-tag--${tone}`)
    }
    api.getOcrFact.mockResolvedValueOnce({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED' } })
    api.getOcrJobs.mockRejectedValueOnce(new Error('synthetic job list failure'))
    await refresh()
    await flushPromises()
    expect(tag().text()).toBe('结果待核对')
    expect(tag().classes()).toContain('mrr-status-tag--warning')
    api.getOcrFact.mockRejectedValueOnce(new Error('synthetic fact failure'))
    await refresh()
    await flushPromises()
    expect(tag().text()).toBe('读取失败')
    expect(tag().classes()).toContain('mrr-status-tag--danger')
    api.getOcrFact.mockResolvedValueOnce({ data: null })
    await refresh()
    await flushPromises()
    expect(tag().text()).toBe('暂无结果')
    expect(tag().classes()).toContain('mrr-status-tag--neutral')
    wrapper.unmount()
  })

  it('拒绝属于其他病案的 OCR 内容并禁止基于错误身份创建任务', async () => {
    vi.clearAllMocks()
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 2, status: 'SUCCEEDED', text: '不得显示的合成文本' } })
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('无法读取文字识别结果')
    expect(wrapper.get('.mrr-status-tag--danger').text()).toBe('读取失败')
    expect(wrapper.get('textarea').element.value).toBe('')
    expect(api.getOcrJobs).not.toHaveBeenCalled()
    await (wrapper.vm as any).run(false)
    expect(api.createOcrJob).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('内嵌面板切换已选影像时保留展开状态但不接受旧文本', async () => {
    vi.clearAllMocks()
    let resolve!: (value: unknown) => void
    api.getOcrFact.mockImplementationOnce(() => new Promise(r => resolve = r))
    const wrapper = panel()
    await wrapper.setProps({ inline: true })
    await wrapper.get('button').trigger('click')
    api.getOcrFact.mockResolvedValueOnce({ data: { scanId: 12, archiveId: 1, status: 'SUCCEEDED', text: '新影像合成文本' } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    await wrapper.setProps({ scanId: 12 })
    await flushPromises()
    resolve({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '旧影像合成文本' } })
    await flushPromises()
    expect(wrapper.get('section[aria-label="影像文字识别"]').exists()).toBe(true)
    expect(wrapper.get('textarea').element.value).toBe('新影像合成文本')
    await wrapper.findAll('button').find(b => b.text() === '收起识别')!.trigger('click')
    expect(wrapper.find('textarea').exists()).toBe(false)
    wrapper.unmount()
  })

  it('外置工具栏仅在明确打开且有权限时读取OCR，收起释放状态', async () => {
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '合成原文' } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    const wrapper = panel()
    await wrapper.setProps({ inline: true, externalTrigger: true })
    expect(wrapper.find('button').exists()).toBe(false)
    expect(api.getOcrFact).not.toHaveBeenCalled()
    ;(wrapper.vm as any).togglePanel()
    await flushPromises()
    expect(wrapper.emitted('openChange')?.at(-1)).toEqual([true])
    expect(wrapper.get('textarea').element.value).toBe('合成原文')
    ;(wrapper.vm as any).togglePanel()
    await flushPromises()
    expect(wrapper.emitted('openChange')?.at(-1)).toEqual([false])
    expect(wrapper.find('textarea').exists()).toBe(false)
    permissions.read = false
    await flushPromises()
    ;(wrapper.vm as any).togglePanel()
    await flushPromises()
    expect(api.getOcrFact).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('任务身份不一致时禁止继续发起识别，文本权限撤销立即隐藏内容', async () => {
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '合成原文' } })
    api.getOcrJobs.mockResolvedValue({ data: [{ id: 'task', archiveId: 1 }] })
    api.getOcrJob.mockResolvedValue({ data: { id: 'task', archiveId: 2, status: 'RUNNING' } })
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('任务身份不一致')
    await (wrapper.vm as any).run(false)
    expect(api.createOcrJob).not.toHaveBeenCalled()
    permissions.text = false
    await flushPromises()
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(api.getOcrFact).toHaveBeenLastCalledWith(11, false, expect.any(AbortSignal))
    permissions.read = false
    await flushPromises()
    expect(wrapper.text()).toBe('')
    wrapper.unmount()
  })

  it('关闭、同token会话替换取消OCR读取，迟到响应不能恢复旧文字', async () => {
    let resolve!: (value: unknown) => void
    api.getOcrFact.mockImplementationOnce(() => new Promise(r => resolve = r))
    api.getOcrFact.mockResolvedValueOnce({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '新合成文本' } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    const signal = api.getOcrFact.mock.lastCall?.[2] as AbortSignal
    ;(wrapper.vm as any).togglePanel()
    expect(signal.aborted).toBe(true)
    ;(wrapper.vm as any).togglePanel()
    await flushPromises()
    resolve({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '旧合成文本' } })
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('新合成文本')
    session.sessionEpoch++
    await flushPromises()
    expect(wrapper.find('textarea').exists()).toBe(false)
    wrapper.unmount()
  })

  it('撤销全文权限取消旧全文读取，重新请求仅元数据', async () => {
    let resolve!: (value: unknown) => void
    api.getOcrFact.mockImplementationOnce(() => new Promise(r => resolve = r))
    api.getOcrFact.mockResolvedValueOnce({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: null } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    const signal = api.getOcrFact.mock.lastCall?.[2] as AbortSignal
    permissions.text = false
    expect(signal.aborted).toBe(true)
    await flushPromises()
    expect(api.getOcrFact).toHaveBeenLastCalledWith(11, false, expect.any(AbortSignal))
    resolve({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '旧全文' } })
    await flushPromises()
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('旧全文')
    wrapper.unmount()
  })

  it('创建任务期间撤销全文权限不丢失有效创建回执', async () => {
    let resolve!: (value: unknown) => void
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '合成文字' } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    api.createOcrJob.mockImplementationOnce(() => new Promise(r => resolve = r))
    api.getOcrJob.mockResolvedValue({ data: { id: 'new-job', archiveId: 1, status: 'SUCCESS' } })
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    await flushPromises()
    const pending = (wrapper.vm as any).run(false)
    permissions.text = false
    await flushPromises()
    expect(wrapper.find('textarea').exists()).toBe(false)
    resolve({ data: { id: 'new-job', archiveId: 1 } })
    await pending
    await flushPromises()
    expect(api.getOcrJob).toHaveBeenCalledWith('new-job', expect.any(AbortSignal))
    expect(wrapper.text()).toContain('SUCCESS')
    wrapper.unmount()
  })

  it('创建结果不明确时禁止重复提交，普通全文刷新不能清除写入提示', async () => {
    api.getOcrFact.mockResolvedValue({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '合成文字' } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    api.createOcrJob.mockRejectedValueOnce(new Error('synthetic uncertain write'))
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    await flushPromises()
    await (wrapper.vm as any).run(false)
    expect(wrapper.text()).toContain('创建识别任务未确认')
    permissions.text = false
    await flushPromises()
    expect(wrapper.text()).toContain('创建识别任务未确认')
    await (wrapper.vm as any).run(false)
    expect(api.createOcrJob).toHaveBeenCalledTimes(1)
    await wrapper.findAll('button').find(b => b.text() === '刷新')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('创建识别任务未确认')
    wrapper.unmount()
  })

  it('会话变更关闭 OCR 面板并丢弃迟到结果', async () => {
    vi.clearAllMocks()
    let resolve!: (value: unknown) => void
    api.getOcrFact.mockImplementationOnce(() => new Promise(r => resolve = r))
    const wrapper = panel()
    await wrapper.get('button').trigger('click')
    session.token = 'synthetic-b'
    resolve({ data: { scanId: 11, archiveId: 1, status: 'SUCCEEDED', text: '旧会话合成文本' } })
    await flushPromises()
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(api.getOcrJobs).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['same', 'scan', 'session'])('迟到拒绝只清除同一会话及影像的全文 %s', async (scope) => {
    let reject!: (cause: unknown) => void
    api.getOcrFact.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
      .mockResolvedValueOnce({ data: { scanId: scope === 'scan' ? 12 : 11, archiveId: 1, status: 'SUCCEEDED', text: '合成结果' } })
    api.getOcrJobs.mockResolvedValue({ data: [] })
    const wrapper = panel()
    try {
      const vm = wrapper.vm as any
      await wrapper.get('button').trigger('click')
      if (scope === 'scan') { await wrapper.setProps({ scanId: 12 }) }
      else if (scope === 'session') {
        session.sessionEpoch++
        await wrapper.get('button').trigger('click')
      }
      else { await vm.load(true) }
      await flushPromises()
      expect(vm.fact?.text).toBe('合成结果')
      reject({ response: { status: 403 } })
      await flushPromises()
      expect(vm.open).toBe(scope !== 'same')
      expect(vm.fact?.text).toBe(scope === 'same' ? undefined : '合成结果')
    }
    finally { wrapper.unmount() }
  })
})
