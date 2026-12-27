import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import ClassificationReview from '../ClassificationReview.vue'

const api = vi.hoisted(() => ({
  getClassificationSuggestions: vi.fn(),
  getOcrItems: vi.fn(),
  getRecordTypes: vi.fn(),
  reviewClassification: vi.fn(),
  updateImageType: vi.fn(),
}))
vi.mock('@/api/modules/classification', () => api)
vi.mock('@/api/modules/image', () => api)
const permissions = reactive({ read: true, review: true, override: true, edit: true })
vi.mock('@/utils/session', () => ({
  hasPermission: (p: string) => ({
    'classification:read': permissions.read,
    'record:read': permissions.read,
    'classification:review': permissions.review,
    'classification:override': permissions.override,
    'record:edit': permissions.edit,
  })[p] ?? false,
}))
const session = reactive({ token: 'synthetic', sessionEpoch: 1 })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session }))

function deferred() {
  let resolve!: (value: unknown) => void
  let reject!: (error: unknown) => void
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
function suggestion(id: number, status = 'PENDING') {
  return { id, scanId: id + 100, suggestedType: 1, reviewStatus: status, autoStatus: 'NONE' }
}
function openReview() {
  return mount(ClassificationReview, {
    props: { jobId: 'job-a' },
    global: {
      directives: { loading: () => {} },
      stubs: {
        'el-alert': { props: ['title'], template: '<p>{{ title }}</p>' },
        'el-table': { template: '<div><slot /></div>' },
        'el-table-column': true,
        'el-select': true,
        'el-option': true,
        'el-button': { props: ['disabled'], template: '<button :disabled="disabled"><slot /></button>' },
        'MrrScanContentDialog': true,
      },
    },
  })
}
function state(wrapper: ReturnType<typeof openReview>) {
  return (wrapper.vm as any)
}

describe('分类审核写入与读取隔离', () => {
  beforeEach(() => {
    Object.assign(permissions, { read: true, review: true, override: true, edit: true })
    vi.resetAllMocks()
    api.getClassificationSuggestions.mockResolvedValue({ data: [suggestion(1)] })
    api.getOcrItems.mockResolvedValue({ data: [{ scanId: 5, status: 'FAILED', suggestedType: null }] })
    api.getRecordTypes.mockResolvedValue({ data: [{ value: 1, label: '类型' }] })
    api.reviewClassification.mockResolvedValue({})
    api.updateImageType.mockResolvedValue({})
  })

  it('旧任务的失败和finally不能释放新任务写入锁或重复提交', async () => {
    const old = deferred()
    const next = deferred()
    api.reviewClassification.mockReturnValueOnce(old.promise).mockReturnValueOnce(next.promise)
    const wrapper = openReview()
    try {
      await flushPromises()
      const vm = state(wrapper)
      const first = vm.review(vm.suggestions[0], 'ACCEPT')
      await vm.review(vm.suggestions[0], 'REJECT')
      expect(api.reviewClassification).toHaveBeenCalledTimes(1)
      api.getClassificationSuggestions.mockResolvedValue({ data: [suggestion(2)] })
      await wrapper.setProps({ jobId: 'job-b' })
      await flushPromises()
      const second = vm.review(vm.suggestions[0], 'ACCEPT')
      old.reject(new Error('old job'))
      await first
      expect(vm.busy).toBe(true)
      expect(vm.actionError).toBe('')
      await vm.review(vm.suggestions[0], 'REJECT')
      expect(api.reviewClassification).toHaveBeenCalledTimes(2)
      api.getClassificationSuggestions.mockResolvedValue({ data: [suggestion(2, 'ACCEPTED')] })
      next.resolve({})
      await second
      expect(vm.busy).toBe(false)
      expect(vm.suggestions[0].reviewStatus).toBe('ACCEPTED')
    }
    finally { wrapper.unmount() }
  })

  it('权限、队列成员与正式类型在实际调用前校验', async () => {
    const wrapper = openReview()
    try {
      await flushPromises()
      const vm = state(wrapper)
      const row = vm.suggestions[0]
      permissions.review = false
      await vm.review(row, 'ACCEPT')
      permissions.review = true
      permissions.override = false
      vm.manualTypes[row.scanId] = 1
      await vm.review(row, 'OVERRIDE')
      permissions.override = true
      vm.manualTypes[row.scanId] = 999
      await vm.review(row, 'OVERRIDE')
      await vm.review(suggestion(99), 'ACCEPT')
      expect(api.reviewClassification).not.toHaveBeenCalled()
      permissions.edit = false
      vm.manualTypes[5] = 1
      await vm.manual(vm.unresolved[0])
      expect(api.updateImageType).not.toHaveBeenCalled()
      permissions.edit = true
      await vm.manual(vm.unresolved[0])
      expect(api.updateImageType).toHaveBeenCalledExactlyOnceWith(5, { btype: 1 }, true)
      expect(vm.unresolved).toEqual([])
    }
    finally { wrapper.unmount() }
  })

  it('不明确的写入阻止重试直到显式刷新确认，读取失败不推进游标', async () => {
    const wrapper = openReview()
    try {
      await flushPromises()
      const vm = state(wrapper)
      api.reviewClassification.mockRejectedValueOnce(new Error('uncertain'))
      await vm.review(vm.suggestions[0], 'ACCEPT')
      expect(vm.actionError).toContain('审核结果未确认')
      await vm.review(vm.suggestions[0], 'ACCEPT')
      expect(api.reviewClassification).toHaveBeenCalledTimes(1)
      vm.refresh()
      await flushPromises()
      expect(vm.actionError).toBe('')
      api.getOcrItems.mockRejectedValueOnce(new Error('page failed'))
      vm.nextPage()
      await flushPromises()
      expect(vm.after).toBe(0)
      expect(vm.itemAfter).toBe(0)
      expect(vm.suggestions[0].id).toBe(1)
      expect(vm.loadError).toContain('读取失败')
      await vm.review(vm.suggestions[0], 'REJECT')
      expect(api.reviewClassification).toHaveBeenCalledTimes(1)
    }
    finally { wrapper.unmount() }
  })

  it('撤销读取权限和同token换会话取消读取、清空数据与预览', async () => {
    const wrapper = openReview()
    try {
      await flushPromises()
      const vm = state(wrapper)
      vm.showImage(101)
      expect(vm.previewScan).toBe(101)
      const pending = deferred()
      api.getClassificationSuggestions.mockReturnValueOnce(pending.promise)
      vm.refresh()
      const signal = api.getClassificationSuggestions.mock.lastCall?.[2] as AbortSignal
      permissions.read = false
      expect(signal.aborted).toBe(true)
      expect(vm.previewScan).toBeNull()
      expect(vm.suggestions).toEqual([])
      pending.resolve({ data: [suggestion(99)] })
      await flushPromises()
      expect(vm.suggestions).toEqual([])
      permissions.read = true
      await flushPromises()
      expect(vm.suggestions[0].id).toBe(1)
      session.sessionEpoch++
      await flushPromises()
      expect(vm.suggestions).toEqual([])
      expect(wrapper.find('section').exists()).toBe(false)
      const count = api.getClassificationSuggestions.mock.calls.length
      await wrapper.setProps({ jobId: 'new-job' })
      expect(api.getClassificationSuggestions).toHaveBeenCalledTimes(count)
    }
    finally { wrapper.unmount() }
  })

  it.each(['manual', 'review'])('%s 写入被拒绝立即清空队列和预览', async (action) => {
    const wrapper = openReview()
    try {
      await flushPromises()
      const vm = state(wrapper)
      vm.showImage(101)
      vm.manualTypes[5] = 1
      if (action === 'manual') {
        api.updateImageType.mockRejectedValueOnce({ code: 403 })
        await vm.manual(vm.unresolved[0])
      }
      else {
        api.reviewClassification.mockRejectedValueOnce({ response: { status: 401 } })
        await vm.review(vm.suggestions[0], 'ACCEPT')
      }
      expect(vm.suggestions).toEqual([])
      expect(vm.unresolved).toEqual([])
      expect(vm.previewScan).toBeNull()
      expect(vm.manualTypes).toEqual({})
      expect(vm.busy).toBe(false)
    }
    finally { wrapper.unmount() }
  })

  it('读取访问拒绝清除已加载证据和预览，审核状态不将拒绝误报失败', async () => {
    const wrapper = openReview()
    try {
      await flushPromises()
      const vm = state(wrapper)
      expect(vm.reviewStatus(suggestion(1, 'REJECTED'))).toEqual({ label: '已拒绝', tone: 'neutral' })
      expect(vm.reviewStatus(suggestion(1, 'SUPERSEDED'))).toEqual({ label: '已被替代', tone: 'neutral' })
      expect(vm.reviewStatus(suggestion(1, 'FUTURE'))).toEqual({ label: 'FUTURE', tone: 'neutral' })
      vm.showImage(101)
      api.getOcrItems.mockRejectedValueOnce({ response: { status: 403 } })
      vm.refresh()
      await flushPromises()
      expect(vm.suggestions).toEqual([])
      expect(vm.previewScan).toBeNull()
      expect(vm.loadError).toContain('读取失败')
      expect(vm.loading).toBe(false)
    }
    finally { wrapper.unmount() }
  })

  it.each([false, true])('迟到拒绝按审核任务清除预览与队列，切换任务 %s', async (switchJob) => {
    const pending = deferred()
    api.getClassificationSuggestions.mockReturnValueOnce(pending.promise)
    const wrapper = openReview()
    try {
      const vm = state(wrapper)
      if (switchJob) { await wrapper.setProps({ jobId: 'job-b' }) }
      else { await vm.load(true) }
      await flushPromises()
      vm.showImage(101)
      expect(vm.previewScan).toBe(101)
      pending.reject({ code: 401 })
      await flushPromises()
      expect(vm.previewScan).toBe(switchJob ? 101 : null)
      expect(vm.suggestions).toHaveLength(switchJob ? 1 : 0)
    }
    finally { wrapper.unmount() }
  })
})
