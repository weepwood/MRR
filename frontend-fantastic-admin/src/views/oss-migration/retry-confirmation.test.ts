import { flushPromises, mount, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { h, KeepAlive, nextTick, ref } from 'vue'
import * as api from '@/api/modules/oss'
import Page from './index.vue'

const { confirm, success, warning, error } = vi.hoisted(() => ({ confirm: vi.fn(), success: vi.fn(), warning: vi.fn(), error: vi.fn() }))
// Session and independently tested history panel are outside these page lifecycle fixtures.
vi.mock('@/utils/session', () => ({ isAdminUser: () => false }))
vi.mock('element-plus', () => ({ ElMessage: { success, warning, error } }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm } }))
vi.mock('./composables/useMigrationPolling', () => ({ useMigrationPolling: () => ({ startPolling: vi.fn(), stopPolling: vi.fn(), startOverviewRefresh: vi.fn(), stopOverviewRefresh: vi.fn() }) }))
vi.mock('@/composables/useTableActionLayout', () => ({ useTableActionLayout: () => ({ maxInlineActions: ref(1), actionColumnWidth: ref(120) }) }))
vi.mock('@/api/modules/oss', () => Object.fromEntries(['cancelMigrationJob', 'createMigrationJob', 'pauseMigrationJob', 'resumeMigrationJob', 'getMigrationJob', 'getMigrationJobs', 'getMigrationLogs', 'getMigrationReadiness', 'getMigrationStatistics', 'getPendingFolders', 'getPendingManagementRecords', 'getWaitingSjhRecords', 'retryMigrationScans', 'uploadByBah', 'uploadToOss'].map(name => [name, vi.fn()])))

interface State {
  handleStartAutomatic: () => Promise<void>
  handleStartJob: () => Promise<void>
  handleCancelJob: () => Promise<void>
  handleAutoControl: (action: 'pause' | 'resume') => Promise<void>
  jobForm: { limit: number }
  handleBahUpload: () => Promise<void>
  handleManualUpload: () => Promise<void>
  selectedRecords: { id: number }[]
  bahInput: string
  manualSjh: string
  handleRetryFailed: () => Promise<void>
  selectedLogs: { scanId: number, migrationStatus: string }[]
  loading: { start: boolean, retry: boolean, logs: boolean }
  currentJob?: { id: number, status: string, mode?: string, pauseReason?: string }
  retryFeedback?: { type: string, message: string }
}
function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const globalOptions = { directives: { loading: () => {} }, stubs: { 'el-card': true, 'el-icon': true, 'el-switch': true, 'el-button': true, 'el-tag': true, 'el-alert': true, 'el-progress': true, 'el-table': true, 'el-table-column': true, 'el-form': true, 'el-form-item': true, 'el-segmented': true, 'el-radio-button': true, 'el-select': true, 'el-option': true, 'el-input': true, 'el-input-number': true, 'el-tabs': true, 'el-tab-pane': true, 'el-pagination': true, 'MrrDialog': true, 'MrrDrawer': true, 'el-descriptions': true, 'el-descriptions-item': true, 'MrrMetricCard': true, 'MrrStatusTag': true, 'MrrFilterBar': true, 'MrrTableActions': true, 'MrrFilterActionButton': true, 'ArchiveMigrationHistory': true } }
const wrappers: ReturnType<typeof shallowMount>[] = []
function select(vm: State) {
  vm.selectedLogs = [1, 2, 1].map(scanId => ({ scanId, migrationStatus: 'failed' }))
}
async function setup() {
  const wrapper = shallowMount(Page, { global: globalOptions })
  wrappers.push(wrapper)
  await flushPromises()
  const vm = wrapper.vm as unknown as State
  select(vm)
  return { wrapper, vm }
}
beforeEach(() => {
  vi.resetAllMocks()
  confirm.mockResolvedValue(undefined)
  vi.mocked(api.getMigrationReadiness).mockResolvedValue({ data: { ready: false } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
  vi.mocked(api.getMigrationJobs).mockResolvedValue({ data: { list: [] } } as Awaited<ReturnType<typeof api.getMigrationJobs>>)
  vi.mocked(api.getMigrationStatistics).mockResolvedValue({ data: { totalCount: 0, migratedCount: 0, pendingCount: 0 } } as Awaited<ReturnType<typeof api.getMigrationStatistics>>)
  vi.mocked(api.getPendingFolders).mockResolvedValue({ data: [] } as Awaited<ReturnType<typeof api.getPendingFolders>>)
  vi.mocked(api.getPendingManagementRecords).mockResolvedValue({ data: { list: [] } } as Awaited<ReturnType<typeof api.getPendingManagementRecords>>)
  vi.mocked(api.getMigrationLogs).mockResolvedValue({ data: { list: [] } } as Awaited<ReturnType<typeof api.getMigrationLogs>>)
  vi.mocked(api.retryMigrationScans).mockResolvedValue({ data: { updated: 2 } } as Awaited<ReturnType<typeof api.retryMigrationScans>>)
})
afterEach(() => { wrappers.splice(0).forEach(wrapper => wrapper.unmount()) })

describe('手工上传结果核对', () => {
  it.each(['整份', '按图'])('%s提交后中断，只刷新核对，不自动重传', async (mode) => {
    const { vm } = await setup()
    vm.bahInput = '731542'
    vm.selectedRecords = [{ id: 42 }]
    const request = mode === '整份' ? api.uploadByBah : api.uploadToOss
    vi.mocked(request).mockRejectedValueOnce(new Error('private-source'))
    await (mode === '整份' ? vm.handleBahUpload() : vm.handleManualUpload())
    expect(request).toHaveBeenCalledTimes(1)
    expect(warning).toHaveBeenCalledWith(expect.stringContaining('部分影像可能已上传'))
    expect(warning).not.toHaveBeenCalledWith(expect.stringContaining('private-source'))
    expect(success).not.toHaveBeenCalled()
    for (const read of [api.getMigrationStatistics, api.getMigrationLogs, api.getPendingFolders, api.getPendingManagementRecords]) {
      expect(read).toHaveBeenCalledTimes(2)
    }
  })

  it('按图确认期间不重复提交，取消后不触发刷新', async () => {
    const { vm } = await setup()
    vm.selectedRecords = [{ id: 42 }]
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const first = vm.handleManualUpload()
    await vm.handleManualUpload()
    decision.reject('cancel')
    await first
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(api.uploadToOss).not.toHaveBeenCalled()
    expect(api.getMigrationStatistics).toHaveBeenCalledTimes(1)
  })

  it.each([401, 403])('拒绝上传不读回或重试：%s', async (status) => {
    const { vm } = await setup()
    vm.bahInput = '731542'
    vi.mocked(api.uploadByBah).mockRejectedValueOnce({ response: { status } })
    await vm.handleBahUpload()
    expect(error).toHaveBeenCalledWith(expect.stringContaining('权限'))
    expect(api.uploadByBah).toHaveBeenCalledTimes(1)
    expect(api.getMigrationStatistics).toHaveBeenCalledTimes(1)
  })

  it('已发请求卸载后不刷新或展示迟到错误', async () => {
    const { vm, wrapper } = await setup()
    vm.bahInput = '731542'
    const request = deferred<Awaited<ReturnType<typeof api.uploadByBah>>>()
    vi.mocked(api.uploadByBah).mockReturnValueOnce(request.promise)
    const pending = vm.handleBahUpload()
    await flushPromises()
    expect(api.uploadByBah).toHaveBeenCalledTimes(1)
    wrapper.unmount()
    request.reject(new Error('private-source'))
    await pending
    expect(api.getMigrationStatistics).toHaveBeenCalledTimes(1)
    expect(warning).not.toHaveBeenCalled()
    expect(error).not.toHaveBeenCalled()
  })
})

describe('整份病案上传', () => {
  it('高位病案号缺上架号不提交，确认后保留原始编号', async () => {
    const { vm } = await setup()
    vm.bahInput = '0010000000'
    await vm.handleBahUpload()
    expect(confirm).not.toHaveBeenCalled()
    expect(api.uploadByBah).not.toHaveBeenCalled()
    vm.manualSjh = '077001234'
    vi.mocked(api.uploadByBah).mockResolvedValue({ data: { results: [] } } as Awaited<ReturnType<typeof api.uploadByBah>>)
    await vm.handleBahUpload()
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(api.uploadByBah).toHaveBeenCalledWith('0010000000', '077001234')
    expect(warning).toHaveBeenCalledWith(expect.stringContaining('未收到上传明细'))
    expect(success).not.toHaveBeenCalled()
  })

  it('确认期间离开页面则不提交', async () => {
    const { vm, wrapper } = await setup()
    vm.bahInput = '0071321'
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const pending = vm.handleBahUpload()
    wrapper.unmount()
    decision.resolve(undefined)
    await pending
    expect(api.uploadByBah).not.toHaveBeenCalled()
  })

  it('低位病案取消确认后不上传', async () => {
    const { vm } = await setup()
    vm.bahInput = '0071321'
    confirm.mockRejectedValueOnce('cancel')
    await vm.handleBahUpload()
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(api.uploadByBah).not.toHaveBeenCalled()
  })
})

describe('失败重置确认范围', () => {
  it('确认使用去重快照，不受随后选择变化影响', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const task = vm.handleRetryFailed()
    expect(confirm.mock.calls[0]?.[0]).toContain('2 条')
    vm.selectedLogs = [{ scanId: 3, migrationStatus: 'failed' }]
    decision.resolve(undefined)
    await task
    expect(api.retryMigrationScans).toHaveBeenCalledWith([1, 2])
  })
  it('确认期间禁止重入，取消后恢复', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const task = vm.handleRetryFailed()
    expect(vm.loading.retry).toBe(true)
    await vm.handleRetryFailed()
    expect(confirm).toHaveBeenCalledTimes(1)
    decision.reject('cancel')
    await task
    expect(vm.loading.retry).toBe(false)
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
  })
  it('确认后出现活动任务时不提交', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const task = vm.handleRetryFailed()
    vm.currentJob = { id: 9, status: 'running' }
    decision.resolve(undefined)
    await task
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
  })
  it('日志加载时不打开确认或提交', async () => {
    const { vm } = await setup()
    vm.loading.logs = true
    await vm.handleRetryFailed()
    expect(confirm).not.toHaveBeenCalled()
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
  })
  it.each([0, 1, undefined, -1, 3, 0.5])('非全部合法结果不误报成功：%s', async (updated) => {
    const { vm } = await setup()
    vi.mocked(api.retryMigrationScans).mockResolvedValueOnce({ data: { updated } } as Awaited<ReturnType<typeof api.retryMigrationScans>>)
    await vm.handleRetryFailed()
    expect(success).not.toHaveBeenCalled()
    expect(vm.retryFeedback?.type).toBe('warning')
  })
  it('全部更新给出确认范围内的成功数量', async () => {
    const { vm } = await setup()
    await vm.handleRetryFailed()
    expect(vm.retryFeedback?.type).toBe('success')
    expect(vm.retryFeedback?.message).toContain('2/2')
  })
  it.each([403, 0])('拒绝或网络异常不自动重试：%s', async (status) => {
    const { vm } = await setup()
    vi.mocked(api.retryMigrationScans).mockRejectedValueOnce({ response: status ? { status } : undefined, message: 'private-path' })
    await vm.handleRetryFailed()
    expect(api.retryMigrationScans).toHaveBeenCalledTimes(1)
    expect(success).not.toHaveBeenCalled()
    expect(vm.retryFeedback?.message).not.toContain('private')
    expect(vm.retryFeedback).toBeDefined()
    expect(vm.loading.retry).toBe(false)
  })
  it('卸载后即使确认返回也不发POST', async () => {
    const { vm, wrapper } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const task = vm.handleRetryFailed()
    wrapper.unmount()
    decision.resolve(undefined)
    await task
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
  })
  it('缓存离开时已发请求保持防重，回来不接受迟到反馈', async () => {
    const visible = ref(true)
    const parent = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(Page) : h('div') }) }, { global: globalOptions })
    wrappers.push(parent)
    await flushPromises()
    const vm = parent.findComponent(Page).vm as unknown as State
    select(vm)
    const request = deferred<Awaited<ReturnType<typeof api.retryMigrationScans>>>()
    vi.mocked(api.retryMigrationScans).mockReturnValueOnce(request.promise)
    const task = vm.handleRetryFailed()
    await flushPromises()
    visible.value = false
    await nextTick()
    visible.value = true
    await nextTick()
    expect(vm.loading.retry).toBe(true)
    await vm.handleRetryFailed()
    expect(api.retryMigrationScans).toHaveBeenCalledTimes(1)
    request.resolve({ data: { updated: 2 } } as Awaited<ReturnType<typeof api.retryMigrationScans>>)
    await task
    expect(vm.loading.retry).toBe(false)
    expect(success).not.toHaveBeenCalled()
    expect(vm.retryFeedback).toBeUndefined()
  })
  it.each([0, -1, 1.5, 2147483648])('非法ID不进入确认：%s', async (scanId) => {
    const { vm } = await setup()
    vm.selectedLogs = [{ scanId, migrationStatus: 'failed' }]
    await vm.handleRetryFailed()
    expect(confirm).not.toHaveBeenCalled()
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
  })
  it.each([1000, 1001])('唯一ID上限：%s', async (count) => {
    const { vm } = await setup()
    vm.selectedLogs = Array.from({ length: count }, (_, i) => ({ scanId: i + 1, migrationStatus: 'failed' }))
    vi.mocked(api.retryMigrationScans).mockResolvedValueOnce({ data: { updated: count } } as Awaited<ReturnType<typeof api.retryMigrationScans>>)
    await vm.handleRetryFailed()
    expect(api.retryMigrationScans).toHaveBeenCalledTimes(count === 1000 ? 1 : 0)
  })
  it('确认后日志开始加载则不提交', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const task = vm.handleRetryFailed()
    vm.loading.logs = true
    decision.resolve(undefined)
    await task
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
    expect(vm.loading.retry).toBe(false)
  })
  it('旧确认结束不能清除新确认的busy', async () => {
    const visible = ref(true)
    const parent = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(Page) : h('div') }) }, { global: globalOptions })
    wrappers.push(parent)
    await flushPromises()
    const vm = parent.findComponent(Page).vm as unknown as State
    select(vm)
    const old = deferred<void>()
    const current = deferred<void>()
    confirm.mockReturnValueOnce(old.promise).mockReturnValueOnce(current.promise)
    const a = vm.handleRetryFailed()
    visible.value = false
    await nextTick()
    visible.value = true
    await nextTick()
    const b = vm.handleRetryFailed()
    old.resolve(undefined)
    await a
    expect(vm.loading.retry).toBe(true)
    expect(api.retryMigrationScans).not.toHaveBeenCalled()
    current.reject('cancel')
    await b
    expect(vm.loading.retry).toBe(false)
  })
  it('已发请求离页后迟到错误不回填或重试', async () => {
    const { vm, wrapper } = await setup()
    const request = deferred<Awaited<ReturnType<typeof api.retryMigrationScans>>>()
    vi.mocked(api.retryMigrationScans).mockReturnValueOnce(request.promise)
    const task = vm.handleRetryFailed()
    await vi.waitFor(() => expect(api.retryMigrationScans).toHaveBeenCalledWith([1, 2]))
    expect(vm.loading.retry).toBe(true)
    wrapper.unmount()
    request.reject(new Error('late private error'))
    await task
    expect(vm.retryFeedback).toBeUndefined()
    expect(error).not.toHaveBeenCalled()
    expect(warning).not.toHaveBeenCalled()
    expect(api.retryMigrationScans).toHaveBeenCalledTimes(1)
  })
})

describe('迁移任务确认与页面归属', () => {
  beforeEach(() => {
    vi.mocked(api.getMigrationReadiness).mockResolvedValue({ data: { ready: true } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
    vi.mocked(api.createMigrationJob).mockResolvedValue({ data: { id: 21, status: 'running' } })
  })

  it.each(['handleStartAutomatic', 'handleStartJob', 'handleCancelJob', 'resume'] as const)('卸载后旧确认不再发起写入：%s', async (action) => {
    const { vm, wrapper } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    if (action === 'handleCancelJob') { vm.currentJob = { id: 11, status: 'running' } }
    if (action === 'resume') { vm.currentJob = { id: 11, mode: 'auto', status: 'paused', pauseReason: 'DISK_SPACE' } }
    const pending = action === 'resume' ? vm.handleAutoControl('resume') : vm[action]()
    expect(confirm).toHaveBeenCalledOnce()
    wrapper.unmount()
    decision.resolve(undefined)
    await pending
    expect(api.createMigrationJob).not.toHaveBeenCalled()
    expect(api.cancelMigrationJob).not.toHaveBeenCalled()
    expect(api.resumeMigrationJob).not.toHaveBeenCalled()
  })

  it('确认后出现其他活动任务，不再创建迁移任务', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const pending = vm.handleStartAutomatic()
    vm.currentJob = { id: 31, status: 'running' }
    decision.resolve(undefined)
    await pending
    expect(api.createMigrationJob).not.toHaveBeenCalled()
    expect(vm.currentJob.id).toBe(31)
  })

  it('批次确认范围改变时要求重新确认，不按新范围提交', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    vm.jobForm.limit = 10
    const pending = vm.handleStartJob()
    expect(confirm.mock.calls[0][0]).toContain('最多 10 本')
    vm.jobForm.limit = 90
    decision.resolve(undefined)
    await pending
    expect(api.createMigrationJob).not.toHaveBeenCalled()
    expect(vm.loading.start).toBe(false)
    await vm.handleStartJob()
    expect(api.createMigrationJob).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ mode: 'batch', migrationUnit: 'archive', limit: 90 }))
  })

  it('自动与批次共用确认锁，取消后允许重新创建', async () => {
    const { vm } = await setup()
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const pending = vm.handleStartAutomatic()
    await vm.handleStartJob()
    decision.reject('cancel')
    await pending
    expect(confirm).toHaveBeenCalledOnce()
    expect(api.createMigrationJob).not.toHaveBeenCalled()
    await vm.handleStartAutomatic()
    expect(api.createMigrationJob).toHaveBeenCalledExactlyOnceWith({ mode: 'auto', migrationUnit: 'archive' })
  })

  it('已发创建在离页后仍只提交一次，不再刷新或展示旧回执', async () => {
    const { vm, wrapper } = await setup()
    const result = deferred<Awaited<ReturnType<typeof api.createMigrationJob>>>()
    vi.mocked(api.createMigrationJob).mockReturnValueOnce(result.promise)
    const pending = vm.handleStartAutomatic()
    await flushPromises()
    expect(api.createMigrationJob).toHaveBeenCalledOnce()
    wrapper.unmount()
    result.resolve({ data: { id: 11, status: 'running' } })
    await pending
    expect(api.cancelMigrationJob).not.toHaveBeenCalled()
    expect(api.getMigrationReadiness).toHaveBeenCalledOnce()
    expect(success).not.toHaveBeenCalled()
  })

  it('确认停止期间当前任务已切换时不提交', async () => {
    const { vm } = await setup()
    vm.currentJob = { id: 11, status: 'running' }
    const pending = vm.handleCancelJob()
    vm.currentJob = { id: 12, status: 'running' }
    await pending
    expect(api.cancelMigrationJob).not.toHaveBeenCalled()
    expect(vm.currentJob.id).toBe(12)
  })

  it('停止请求已发出，旧回执不能覆盖新任务', async () => {
    const { vm } = await setup()
    const result = deferred<Awaited<ReturnType<typeof api.cancelMigrationJob>>>()
    vi.mocked(api.cancelMigrationJob).mockReturnValueOnce(result.promise)
    vm.currentJob = { id: 11, status: 'running' }
    const pending = vm.handleCancelJob()
    await flushPromises()
    expect(api.cancelMigrationJob).toHaveBeenCalledExactlyOnceWith(11)
    vm.currentJob = { id: 12, status: 'running' }
    result.resolve({ data: { id: 11, status: 'cancelled' } })
    await pending
    expect(vm.currentJob.id).toBe(12)
    expect(success).not.toHaveBeenCalled()
  })

  it('缓存离页后重返，之前的确认不能恢复提交资格', async () => {
    const visible = ref(true)
    const parent = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(Page) : h('div') }) }, { global: globalOptions })
    wrappers.push(parent)
    await flushPromises()
    const vm = parent.findComponent(Page).vm as unknown as State
    const decision = deferred<void>()
    confirm.mockReturnValueOnce(decision.promise)
    const pending = vm.handleStartAutomatic()
    expect(confirm).toHaveBeenCalledOnce()
    visible.value = false
    await nextTick()
    visible.value = true
    await nextTick()
    decision.resolve(undefined)
    await pending
    expect(api.createMigrationJob).not.toHaveBeenCalled()
    expect(vm.loading.start).toBe(false)
  })

  it('故障暂停原因变化后，不执行先前的继续确认', async () => {
    const { vm } = await setup()
    vm.currentJob = { id: 11, mode: 'auto', status: 'paused', pauseReason: 'DISK_SPACE' }
    const pending = vm.handleAutoControl('resume')
    expect(confirm).toHaveBeenCalledOnce()
    vm.currentJob.pauseReason = 'UNCERTAIN_WRITE'
    await pending
    expect(api.resumeMigrationJob).not.toHaveBeenCalled()
  })

  it('创建缺失任务编号时不显示成功，只读回查', async () => {
    const { vm } = await setup()
    vi.mocked(api.createMigrationJob).mockResolvedValueOnce({ data: { status: 'running' } })
    await vm.handleStartAutomatic()
    expect(api.createMigrationJob).toHaveBeenCalledOnce()
    expect(api.getMigrationReadiness).toHaveBeenCalledTimes(2)
    expect(vm.currentJob).toBeUndefined()
    expect(warning).toHaveBeenCalledOnce()
    expect(success).not.toHaveBeenCalled()
  })

  it('停止返回其他任务，不更新任务也不显示成功', async () => {
    const { vm } = await setup()
    vm.currentJob = { id: 11, status: 'running' }
    vi.mocked(api.cancelMigrationJob).mockResolvedValueOnce({ data: { id: 12, status: 'cancelled' } })
    await vm.handleCancelJob()
    expect(api.cancelMigrationJob).toHaveBeenCalledExactlyOnceWith(11)
    expect(vm.currentJob.id).toBe(11)
    expect(warning).toHaveBeenCalledOnce()
    expect(success).not.toHaveBeenCalled()
  })
})
