import type { MigrationJob } from '@/api/modules/oss'
import { flushPromises, mount, shallowMount } from '@vue/test-utils'
import { ElMessage } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { h, KeepAlive, nextTick, ref } from 'vue'
import { getReviewImage } from '@/api/modules/classification'
import * as api from '@/api/modules/oss'
import Page from './index.vue'

const { start, stop, error, pollingMode } = vi.hoisted(() => ({ start: vi.fn(), stop: vi.fn(), error: vi.fn(), pollingMode: { real: false } }))
// Session and independently tested history panel are outside these page lifecycle fixtures.
vi.mock('@/utils/session', () => ({ isAdminUser: () => false }))
vi.mock('./composables/useMigrationPolling', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./composables/useMigrationPolling')>()
  return { useMigrationPolling: (...args: Parameters<typeof actual.useMigrationPolling>) => pollingMode.real
    ? actual.useMigrationPolling(...args)
    : { startPolling: start, stopPolling: stop, startOverviewRefresh: vi.fn(), stopOverviewRefresh: vi.fn() } }
})
vi.mock('@/composables/useTableActionLayout', () => ({ useTableActionLayout: () => ({ maxInlineActions: ref(1), actionColumnWidth: ref(120) }) }))
vi.mock('element-plus', () => ({ ElMessage: { error, success: vi.fn(), warning: vi.fn() } }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm: vi.fn() } }))
vi.mock('@/api/modules/classification', () => ({ getReviewImage: vi.fn() }))
vi.mock('@/api/modules/oss', () => Object.fromEntries(['cancelMigrationJob', 'createMigrationJob', 'getMigrationJob', 'getMigrationJobs', 'getMigrationLogs', 'getMigrationReadiness', 'getMigrationStatistics', 'getPendingFolders', 'getPendingManagementRecords', 'getWaitingSjhRecords', 'retryMigrationScans', 'uploadByBah', 'uploadToOss'].map(name => [name, vi.fn()])))

interface State {
  handleCancelJob: () => Promise<void>
  loadReadiness: () => Promise<void>
  autoRefresh: boolean
  currentJob?: MigrationJob
  jobs: MigrationJob[]
  jobPage: number
  loading: { jobs: boolean, detail: boolean, records: boolean, logs: boolean }
  records: { id?: number }[]
  logs: { scanId?: number }[]
  logPage: number
  loadRecords: () => Promise<void>
  loadLogs: () => Promise<void>
  loadJobs: () => Promise<void>
  showJobDetail: (job: MigrationJob) => Promise<void>
  jobDetail?: MigrationJob
  jobHistoryError: boolean
  jobHistoryPage?: number
  jobDetailError: boolean
  jobDrawerVisible: boolean
  migrationPreviewVisible: boolean
  migrationPreviewUrl: string
  migrationPreviewLoading: boolean
  migrationPreviewError: string
  showMigrationPreview: (id: number) => Promise<void>
  logActions: (row: { scanId?: number, migrationStatus?: string, ossUrl?: string }) => unknown[]
}
function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: Error) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const history = (id: number) => ({ data: { list: [{ id, status: 'completed' }], total: 20 } })
const globalOptions = { directives: { loading: () => {} }, stubs: { 'el-card': true, 'el-icon': true, 'el-switch': true, 'el-button': true, 'el-tag': true, 'el-alert': true, 'el-progress': true, 'el-table': true, 'el-table-column': true, 'el-form': true, 'el-form-item': true, 'el-segmented': true, 'el-radio-button': true, 'el-select': true, 'el-option': true, 'el-input': true, 'el-input-number': true, 'el-tabs': true, 'el-tab-pane': true, 'el-pagination': true, 'MrrDialog': true, 'MrrDrawer': true, 'el-descriptions': true, 'el-descriptions-item': true, 'MrrMetricCard': true, 'MrrTableActions': true, 'MrrFilterActionButton': true, 'ArchiveMigrationHistory': true } }
const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup() {
  const wrapper = shallowMount(Page, { global: globalOptions })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, vm: wrapper.vm as unknown as State }
}
beforeEach(() => {
  vi.clearAllMocks()
  pollingMode.real = false
  vi.mocked(api.getMigrationReadiness).mockResolvedValue({ data: { ready: false, activeJob: { id: 99, status: 'running' } } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
  vi.mocked(api.getMigrationJobs).mockResolvedValue(history(1) as Awaited<ReturnType<typeof api.getMigrationJobs>>)
  vi.mocked(api.getMigrationStatistics).mockResolvedValue({ data: { totalCount: 0, migratedCount: 0, pendingCount: 0 } } as Awaited<ReturnType<typeof api.getMigrationStatistics>>)
  vi.mocked(api.getPendingFolders).mockResolvedValue({ data: [] } as Awaited<ReturnType<typeof api.getPendingFolders>>)
  vi.mocked(api.getPendingManagementRecords).mockResolvedValue({ data: { list: [] } } as Awaited<ReturnType<typeof api.getPendingManagementRecords>>)
  vi.mocked(api.getMigrationLogs).mockResolvedValue({ data: { list: [] } } as Awaited<ReturnType<typeof api.getMigrationLogs>>)
})
afterEach(() => {
  wrappers.splice(0).forEach(wrapper => wrapper.unmount())
  vi.restoreAllMocks()
})

it.each(['pending', 'running', 'cancelling', 'paused'])('概览无活动任务时核对原任务 %s 的最终状态', async (status) => {
  const { vm } = await setup()
  vm.currentJob = { id: 99, status }
  vi.mocked(api.getMigrationReadiness).mockResolvedValueOnce({ data: { ready: true } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
  vi.mocked(api.getMigrationJob).mockResolvedValueOnce({ data: { id: 99, status: 'cancelled' } } as Awaited<ReturnType<typeof api.getMigrationJob>>)
  await vm.loadReadiness()
  expect(api.getMigrationJob).toHaveBeenCalledWith(99)
  expect(vm.currentJob.status).toBe('cancelled')
})

it('核对原任务时不接受其他任务的终态', async () => {
  const { vm } = await setup()
  vm.currentJob = { id: 99, status: 'cancelling' }
  vi.mocked(api.getMigrationReadiness).mockResolvedValueOnce({ data: { ready: true } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
  vi.mocked(api.getMigrationJob).mockResolvedValueOnce({ data: { id: 98, status: 'cancelled' } } as Awaited<ReturnType<typeof api.getMigrationJob>>)
  await expect(vm.loadReadiness()).rejects.toThrow('未确认原任务状态')
  expect(vm.currentJob).toEqual({ id: 99, status: 'cancelling' })
})

it('同一任务的停止回执迟到时不能覆盖已确认终态', async () => {
  const { vm } = await setup()
  const result = deferred<Awaited<ReturnType<typeof api.cancelMigrationJob>>>()
  vi.mocked(api.cancelMigrationJob).mockReturnValueOnce(result.promise)
  const pending = vm.handleCancelJob()
  await flushPromises()
  expect(api.cancelMigrationJob).toHaveBeenCalledWith(99)
  vm.currentJob = { id: 99, status: 'cancelled' }
  result.resolve({ data: { id: 99, status: 'cancelling' } } as Awaited<ReturnType<typeof api.cancelMigrationJob>>)
  await pending
  expect(vm.currentJob.status).toBe('cancelled')
  expect(ElMessage.success).not.toHaveBeenCalled()
})

it('任务已先完成时不把取消响应提示为停止成功', async () => {
  const { vm } = await setup()
  vi.mocked(api.cancelMigrationJob).mockResolvedValueOnce({ data: { id: 99, status: 'completed' } } as Awaited<ReturnType<typeof api.cancelMigrationJob>>)
  await vm.handleCancelJob()
  expect(api.cancelMigrationJob).toHaveBeenCalledWith(99)
  expect(vm.currentJob?.status).toBe('completed')
  expect(ElMessage.success).not.toHaveBeenCalled()
  expect(ElMessage.warning).toHaveBeenCalledWith('任务已完成，请核对迁移结果')
})

describe('迁移受控影像预览', () => {
  it('成功日志无签名地址也可通过当前 Scan ID 预览，关闭时回收 Blob', async () => {
    const create = vi.fn(() => 'blob:synthetic-preview')
    const revoke = vi.fn()
    vi.stubGlobal('URL', class extends URL {
      static createObjectURL = create
      static revokeObjectURL = revoke
    })
    try {
      const { vm } = await setup()
      expect(vm.logActions({ scanId: 7, migrationStatus: 'success' })).toHaveLength(1)
      expect(vm.logActions({ scanId: 8, migrationStatus: 'failed', ossUrl: 'https://invalid.example/' })).toHaveLength(0)
      vi.mocked(getReviewImage).mockResolvedValueOnce(new Blob(['synthetic'], { type: 'image/png' }))
      await vm.showMigrationPreview(7)
      expect(getReviewImage).toHaveBeenCalledWith(7, expect.any(AbortSignal))
      expect(vm.migrationPreviewUrl).toBe('blob:synthetic-preview')
      vm.migrationPreviewVisible = false
      await nextTick()
      expect(revoke).toHaveBeenCalledWith('blob:synthetic-preview')
      expect(vm.migrationPreviewUrl).toBe('')
    }
    finally { vi.unstubAllGlobals() }
  })
  it('关闭预览后拒绝迟到内容，并将拒绝响应显示为安全提示', async () => {
    const { vm } = await setup()
    const pending = deferred<Blob>()
    vi.mocked(getReviewImage).mockReturnValueOnce(pending.promise)
    const task = vm.showMigrationPreview(7)
    const signal = vi.mocked(getReviewImage).mock.calls.at(-1)?.[1]
    vm.migrationPreviewVisible = false
    await nextTick()
    expect(signal?.aborted).toBe(true)
    pending.resolve(new Blob(['synthetic'], { type: 'image/png' }))
    await task
    expect(vm.migrationPreviewUrl).toBe('')
    vi.mocked(getReviewImage).mockRejectedValueOnce(new Error('synthetic forbidden'))
    await vm.showMigrationPreview(8)
    expect(vm.migrationPreviewError).toBe('当前影像不可读取或无访问权限')
    expect(vm.migrationPreviewLoading).toBe(false)
  })
})

describe('oSS任务监控一致性', () => {
  it('历史任务页不清除readiness确认的当前活动任务，也不停止追踪', async () => {
    const { vm } = await setup()
    expect(vm.currentJob?.id).toBe(99)
    vm.jobPage = 2
    await vm.loadJobs()
    expect(vm.currentJob?.id).toBe(99)
    expect(stop).not.toHaveBeenCalled()
  })
  it('迟到的历史页不覆盖新页，旧finally不提前结束loading', async () => {
    const { vm } = await setup()
    const old = deferred<ReturnType<typeof history>>()
    const current = deferred<ReturnType<typeof history>>()
    vi.mocked(api.getMigrationJobs).mockReturnValueOnce(old.promise as ReturnType<typeof api.getMigrationJobs>).mockReturnValueOnce(current.promise as ReturnType<typeof api.getMigrationJobs>)
    const a = vm.loadJobs()
    vm.jobPage = 2
    const b = vm.loadJobs()
    old.resolve(history(10))
    await a
    expect(vm.loading.jobs).toBe(true)
    current.resolve(history(20))
    await b
    expect(vm.jobs[0]?.id).toBe(20)
  })
  it('旧迁移记录响应不能覆盖新查询或提前结束加载', async () => {
    const { vm } = await setup()
    const first = deferred<Awaited<ReturnType<typeof api.getPendingManagementRecords>>>()
    const second = deferred<Awaited<ReturnType<typeof api.getPendingManagementRecords>>>()
    vi.mocked(api.getPendingManagementRecords).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const a = vm.loadRecords()
    const b = vm.loadRecords()
    first.resolve({ data: { list: [{ id: 1 }] } } as Awaited<ReturnType<typeof api.getPendingManagementRecords>>)
    await a
    expect(vm.loading.records).toBe(true)
    expect(vm.records).toEqual([])
    second.resolve({ data: { list: [{ id: 2 }] } } as Awaited<ReturnType<typeof api.getPendingManagementRecords>>)
    await b
    expect(vm.records[0]?.id).toBe(2)
    expect(vm.loading.records).toBe(false)
  })
  it('迟到的旧日志页不能覆盖当前页', async () => {
    const { vm } = await setup()
    const first = deferred<Awaited<ReturnType<typeof api.getMigrationLogs>>>()
    vi.mocked(api.getMigrationLogs).mockReturnValueOnce(first.promise).mockResolvedValueOnce({ data: { list: [{ scanId: 20 }], total: 40 } } as Awaited<ReturnType<typeof api.getMigrationLogs>>)
    const a = vm.loadLogs()
    vm.logPage = 2
    await vm.loadLogs()
    first.resolve({ data: { list: [{ scanId: 10 }], total: 40 } } as Awaited<ReturnType<typeof api.getMigrationLogs>>)
    await a
    expect(vm.logs[0]?.scanId).toBe(20)
    expect(vm.loading.logs).toBe(false)
  })
  it('缓存离页使记录与日志在途读取失效，返回后补读并忽略旧错误', async () => {
    const visible = ref(true)
    const parent = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(Page) : h('div') }) }, { global: globalOptions })
    wrappers.push(parent)
    await flushPromises()
    const vm = parent.findComponent(Page).vm as unknown as State
    const records = deferred<Awaited<ReturnType<typeof api.getPendingManagementRecords>>>()
    const logs = deferred<Awaited<ReturnType<typeof api.getMigrationLogs>>>()
    vi.mocked(api.getPendingManagementRecords).mockReturnValueOnce(records.promise)
    vi.mocked(api.getMigrationLogs).mockReturnValueOnce(logs.promise)
    const a = vm.loadRecords()
    const b = vm.loadLogs()
    visible.value = false
    await nextTick()
    expect(vm.loading.records).toBe(false)
    expect(vm.loading.logs).toBe(false)
    vi.mocked(api.getPendingManagementRecords).mockClear().mockResolvedValue({ data: { list: [{ id: 2 }] } } as Awaited<ReturnType<typeof api.getPendingManagementRecords>>)
    vi.mocked(api.getMigrationLogs).mockClear().mockResolvedValue({ data: { list: [{ scanId: 20 }] } } as Awaited<ReturnType<typeof api.getMigrationLogs>>)
    visible.value = true
    await flushPromises()
    expect(api.getPendingManagementRecords).toHaveBeenCalledTimes(1)
    expect(api.getMigrationLogs).toHaveBeenCalledTimes(1)
    records.reject(new Error('synthetic old record failure'))
    logs.resolve({ data: { list: [{ scanId: 10 }] } } as Awaited<ReturnType<typeof api.getMigrationLogs>>)
    await Promise.all([a, b])
    expect(vm.records[0]?.id).toBe(2)
    expect(vm.logs[0]?.scanId).toBe(20)
    expect(error).not.toHaveBeenCalled()
  })
  it('详情乱序返回时只显示最后选择的任务', async () => {
    const { vm } = await setup()
    const old = deferred<{ data: MigrationJob }>()
    vi.mocked(api.getMigrationJob).mockReturnValueOnce(old.promise as ReturnType<typeof api.getMigrationJob>).mockResolvedValueOnce({ data: { id: 2, status: 'completed' } } as Awaited<ReturnType<typeof api.getMigrationJob>>)
    const a = vm.showJobDetail({ id: 1 })
    await vm.showJobDetail({ id: 2 })
    old.resolve({ data: { id: 1, status: 'failed' } })
    await a
    expect(vm.jobDetail?.id).toBe(2)
  })
  it('详情失败不将列表摘要冒充完整详情，随后可重试', async () => {
    const { vm } = await setup()
    vi.mocked(api.getMigrationJob).mockRejectedValueOnce(new Error('synthetic failure'))
    await vm.showJobDetail({ id: 1, status: 'running' })
    expect(vm.jobDetail).toBeUndefined()
    expect(vm.jobDetailError).toBe(true)
    vi.mocked(api.getMigrationJob).mockResolvedValueOnce({ data: { id: 1, totalCount: 10 } } as Awaited<ReturnType<typeof api.getMigrationJob>>)
    await vm.showJobDetail({ id: 1 })
    expect(vm.jobDetail?.totalCount).toBe(10)
    expect(vm.jobDetailError).toBe(false)
  })
  it('关闭详情后不接受迟到响应', async () => {
    const { vm } = await setup()
    const pending = deferred<{ data: MigrationJob }>()
    vi.mocked(api.getMigrationJob).mockReturnValueOnce(pending.promise as ReturnType<typeof api.getMigrationJob>)
    const task = vm.showJobDetail({ id: 1 })
    vm.jobDrawerVisible = false
    await nextTick()
    pending.resolve({ data: { id: 1 } })
    await task
    expect(vm.jobDetail).toBeUndefined()
    expect(vm.loading.detail).toBe(false)
  })
  it('卸载后旧历史和详情不能回填', async () => {
    const { vm, wrapper } = await setup()
    const historyRead = deferred<ReturnType<typeof history>>()
    const detailRead = deferred<{ data: MigrationJob }>()
    vi.mocked(api.getMigrationJobs).mockReturnValueOnce(historyRead.promise as ReturnType<typeof api.getMigrationJobs>)
    vi.mocked(api.getMigrationJob).mockReturnValueOnce(detailRead.promise as ReturnType<typeof api.getMigrationJob>)
    const a = vm.loadJobs()
    const b = vm.showJobDetail({ id: 1 })
    wrapper.unmount()
    historyRead.resolve(history(20))
    detailRead.resolve({ data: { id: 1 } })
    await Promise.all([a, b])
    expect(vm.jobs[0]?.id).toBe(1)
    expect(vm.jobDetail).toBeUndefined()
  })
  it('最新历史失败保留旧页并可重试，旧失败不能污染新成功', async () => {
    const { vm } = await setup()
    vm.jobPage = 2
    vi.mocked(api.getMigrationJobs).mockRejectedValueOnce(new Error('current failure'))
    await vm.loadJobs()
    expect(vm.jobs[0]?.id).toBe(1)
    expect(vm.jobHistoryPage).toBe(1)
    expect(vm.jobHistoryError).toBe(true)
    const old = deferred<ReturnType<typeof history>>()
    vi.mocked(api.getMigrationJobs).mockReturnValueOnce(old.promise as ReturnType<typeof api.getMigrationJobs>).mockResolvedValueOnce(history(2) as Awaited<ReturnType<typeof api.getMigrationJobs>>)
    const task = vm.loadJobs()
    await vm.loadJobs()
    old.reject(new Error('old failure'))
    await task
    expect(vm.jobs[0]?.id).toBe(2)
    expect(vm.jobHistoryPage).toBe(2)
    expect(vm.jobHistoryError).toBe(false)
    expect(error).not.toHaveBeenCalled()
  })
  it('空详情和错误任务ID不能冒充所选详情', async () => {
    const { vm } = await setup()
    for (const data of [undefined, { id: 2 }]) {
      vi.mocked(api.getMigrationJob).mockResolvedValueOnce({ data } as Awaited<ReturnType<typeof api.getMigrationJob>>)
      await vm.showJobDetail({ id: 1 })
      expect(vm.jobDetail).toBeUndefined()
      expect(vm.jobDetailError).toBe(true)
    }
  })
  it('旧详情错误不能结束新请求的loading或覆盖新错误状态', async () => {
    const { vm } = await setup()
    const old = deferred<{ data: MigrationJob }>()
    const current = deferred<{ data: MigrationJob }>()
    vi.mocked(api.getMigrationJob).mockReturnValueOnce(old.promise as ReturnType<typeof api.getMigrationJob>).mockReturnValueOnce(current.promise as ReturnType<typeof api.getMigrationJob>)
    const a = vm.showJobDetail({ id: 1 })
    const b = vm.showJobDetail({ id: 2 })
    old.reject(new Error('old detail failure'))
    await a
    expect(vm.loading.detail).toBe(true)
    expect(vm.jobDetailError).toBe(false)
    current.resolve({ data: { id: 2 } })
    await b
    expect(vm.jobDetail?.id).toBe(2)
  })
  it('缓存离开使两类读失效，返回只补读所选历史页', async () => {
    const visible = ref(true)
    const parent = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(Page) : h('div') }) }, { global: globalOptions })
    wrappers.push(parent)
    await flushPromises()
    const vm = parent.findComponent(Page).vm as unknown as State
    vm.jobPage = 2
    const pending = deferred<ReturnType<typeof history>>()
    const detail = deferred<{ data: MigrationJob }>()
    vi.mocked(api.getMigrationJobs).mockReturnValueOnce(pending.promise as ReturnType<typeof api.getMigrationJobs>)
    vi.mocked(api.getMigrationJob).mockReturnValueOnce(detail.promise as ReturnType<typeof api.getMigrationJob>)
    const a = vm.loadJobs()
    const b = vm.showJobDetail({ id: 1 })
    visible.value = false
    await nextTick()
    pending.resolve(history(10))
    detail.resolve({ data: { id: 1 } })
    await Promise.all([a, b])
    expect(vm.jobs[0]?.id).toBe(1)
    expect(vm.jobDrawerVisible).toBe(false)
    expect(vm.jobDetail).toBeUndefined()
    visible.value = true
    await flushPromises()
    expect(api.getMigrationJobs).toHaveBeenLastCalledWith({ page: 2, size: 10 })
  })
  it.each([
    { autoRefresh: true, interrupted: false },
    { autoRefresh: true, interrupted: true },
    { autoRefresh: false, interrupted: false },
    { autoRefresh: false, interrupted: true },
  ])('真实轮询缓存恢复：自动刷新$autoRefresh，中断历史$interrupted', async ({ autoRefresh, interrupted }) => {
    pollingMode.real = true
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
    vi.mocked(api.getMigrationReadiness).mockResolvedValue({ data: { ready: false } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
    const visible = ref(true)
    const parent = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(Page) : h('div') }) }, { global: globalOptions })
    wrappers.push(parent)
    await flushPromises()
    const vm = parent.findComponent(Page).vm as unknown as State
    expect(vm.jobs[0]?.id).toBe(1)
    vm.autoRefresh = autoRefresh
    await nextTick()
    const pending = deferred<ReturnType<typeof history>>()
    let oldRead: Promise<void> | undefined
    if (interrupted) {
      vi.mocked(api.getMigrationJobs).mockReturnValueOnce(pending.promise as ReturnType<typeof api.getMigrationJobs>)
      oldRead = vm.loadJobs()
    }
    visible.value = false
    await nextTick()
    vi.mocked(api.getMigrationJobs).mockClear().mockResolvedValue(history(2) as Awaited<ReturnType<typeof api.getMigrationJobs>>)
    visible.value = true
    await flushPromises()
    const shouldRefresh = autoRefresh || interrupted
    expect(api.getMigrationJobs).toHaveBeenCalledTimes(shouldRefresh ? 1 : 0)
    expect(vm.jobs[0]?.id).toBe(shouldRefresh ? 2 : 1)
    if (interrupted) {
      pending.resolve(history(10))
      await oldRead
      expect(vm.jobs[0]?.id).toBe(2)
    }
  })
})

it('旧预检不能将已停止中的同一任务改回运行中', async () => {
  const { vm } = await setup()
  const result = deferred<Awaited<ReturnType<typeof api.getMigrationReadiness>>>()
  vi.mocked(api.getMigrationReadiness).mockReturnValueOnce(result.promise)
  const pending = vm.loadReadiness()
  vm.currentJob = { id: 99, status: 'cancelling' }
  result.resolve({ data: { ready: false, activeJob: { id: 99, status: 'running' } } } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
  await pending
  expect(vm.currentJob.status).toBe('cancelling')
})

it('整页刷新被替换后旧统计、文件夹及 finally 不影响新结果', async () => {
  const { vm } = await setup()
  const page = vm as State & { refreshAll: () => Promise<void>, stats: { totalCount: number }, folders: { folder: string }[], loading: { page: boolean } }
  const old = deferred<Awaited<ReturnType<typeof api.getMigrationStatistics>>>()
  const folders = deferred<Awaited<ReturnType<typeof api.getPendingFolders>>>()
  vi.mocked(api.getMigrationStatistics).mockReturnValueOnce(old.promise).mockResolvedValueOnce({ data: { totalCount: 2, migratedCount: 0, pendingCount: 2 } } as Awaited<ReturnType<typeof api.getMigrationStatistics>>)
  vi.mocked(api.getPendingFolders).mockReturnValueOnce(folders.promise).mockResolvedValueOnce({ data: [{ folder: 'new', cnt: 2 }] } as Awaited<ReturnType<typeof api.getPendingFolders>>)
  const a = page.refreshAll()
  await page.refreshAll()
  expect(page.loading.page).toBe(false)
  old.resolve({ data: { totalCount: 1, migratedCount: 0, pendingCount: 1 } } as Awaited<ReturnType<typeof api.getMigrationStatistics>>)
  folders.resolve({ data: [{ folder: 'old', cnt: 1 }] } as Awaited<ReturnType<typeof api.getPendingFolders>>)
  await a
  expect(page.stats.totalCount).toBe(2)
  expect(page.folders[0]?.folder).toBe('new')
})

it('日志失败清空旧选择，单独恢复不刷新任务、不自动重派写入', async () => {
  const { vm } = await setup()
  const page = vm as State & { logsFailed: boolean, selectedLogs: { scanId: number }[] }
  page.selectedLogs = [{ scanId: 1 }]
  page.logs = [{ scanId: 1 }]
  vi.mocked(api.getMigrationLogs).mockRejectedValueOnce(new Error('synthetic'))
  await page.loadLogs()
  expect(page.logs).toEqual([])
  expect(page.selectedLogs).toEqual([])
  expect(page.logsFailed).toBe(true)
  await page.loadLogs()
  expect(page.logsFailed).toBe(false)
  expect(api.getMigrationJobs).toHaveBeenCalledTimes(1)
  expect(api.createMigrationJob).not.toHaveBeenCalled()
  expect(api.retryMigrationScans).not.toHaveBeenCalled()
})

it('统计读取故障可单独恢复，保留独立的就绪度和历史页', async () => {
  vi.mocked(api.getMigrationStatistics).mockRejectedValueOnce(new Error('synthetic'))
  const { vm } = await setup()
  const page = vm as State & { statsFailed: boolean, loadStats: () => Promise<void>, lastUpdatedAt?: Date }
  expect(page.statsFailed).toBe(true)
  expect(page.lastUpdatedAt).toBeUndefined()
  expect(page.currentJob?.id).toBe(99)
  await page.loadStats()
  expect(page.statsFailed).toBe(false)
  expect(api.getMigrationReadiness).toHaveBeenCalledTimes(1)
  expect(api.getMigrationJobs).toHaveBeenCalledTimes(1)
  expect(api.createMigrationJob).not.toHaveBeenCalled()
})

it('空统计和缺失就绪结论均不能计作成功，真实零值允许恢复', async () => {
  vi.mocked(api.getMigrationStatistics).mockResolvedValueOnce({ data: {} } as Awaited<ReturnType<typeof api.getMigrationStatistics>>)
  vi.mocked(api.getMigrationReadiness).mockResolvedValueOnce({ data: {} } as Awaited<ReturnType<typeof api.getMigrationReadiness>>)
  const { vm } = await setup()
  const page = vm as State & { statsFailed: boolean, readiness?: { ready: boolean }, lastUpdatedAt?: Date, loadStats: () => Promise<void> }
  expect(page.lastUpdatedAt).toBeUndefined()
  expect(page.statsFailed).toBe(true)
  expect(page.readiness).toBeUndefined()
  await page.loadStats()
  expect(page.statsFailed).toBe(false)
  await page.loadReadiness()
  expect(page.readiness?.ready).toBe(false)
  expect(api.createMigrationJob).not.toHaveBeenCalled()
})
