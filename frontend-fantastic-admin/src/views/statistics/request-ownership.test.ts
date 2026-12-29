import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { exportStatisticsCsv, getStatisticsDateSummary, getStatisticsList, getStatisticsSummary, getTypeStatistics } from '@/api/modules/statistics'
import { clearListFilterCache } from '@/composables/useListFilterCache'
import ArchiveData from './ArchiveData.vue'
import Page from './index.vue'

const { store, message } = vi.hoisted(() => ({ store: { current: undefined as unknown as { sessionEpoch: number, isSessionVerified: boolean, sharedSessionIsCurrent: () => boolean, allowed: boolean } }, message: { error: vi.fn(), success: vi.fn() } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => store.current.allowed }) }))
vi.mock('element-plus', async importOriginal => ({ ...await importOriginal<typeof import('element-plus')>(), ElMessage: message }))
vi.mock('@/api/modules/statistics', () => ({ getStatisticsSummary: vi.fn(), getTypeStatistics: vi.fn(), getStatisticsDateSummary: vi.fn(), getStatisticsList: vi.fn(), exportStatisticsCsv: vi.fn() }))
vi.mock('@/components/charts', () => ({ MrrChartCard: {}, MrrDualAxisChart: {} }))

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((yes) => { resolve = yes })
  return { promise, resolve }
}
type Summary = Awaited<ReturnType<typeof getStatisticsSummary>>
type List = Awaited<ReturnType<typeof getStatisticsList>>
const summary = (n: number) => ({ data: { total: { totalRecords: n, totalPages: n }, byType: [] } }) as Summary
const list = (n: number) => ({ data: { list: [{ pages: n }], total: 1, page: 1, size: 100 } }) as List
interface State {
  loadTypes: () => Promise<void>
  archiveTypes: string[]
  typesFailed: boolean
  listError: string
  loadOverview: () => Promise<void>
  loadStatisticsList: () => Promise<void>
  currentPage: number
  pageSize: number
  handleListSizeChange: (size: number) => void
  handleListPageChange: (page: number) => void
  handleSortChange: (sort: { prop: string, order: string }) => void
  handleExportTable: () => Promise<void>
  summaryData: { total?: { totalRecords?: number } }
  statisticsListData: { list: { pages: number }[] }
  trendCategories: string[]
  trendBars: { data: (number | '-')[] }[]
  trendLines: { data: (number | '-')[] }[]
  overviewError: string
  overviewLoading: boolean
  listLoading: boolean
  exportLoading: boolean
  canExportList: boolean
  listSearchKeyword: string
}
const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup(component: typeof Page | typeof ArchiveData = ArchiveData) {
  const wrapper = shallowMount(component, { global: { stubs: { 'el-button': true, 'el-table': true, 'el-table-column': true, 'el-pagination': true, 'el-input': true, 'el-select': true, 'el-option': true, 'el-tag': true, 'el-date-picker': true, 'FaIcon': true, 'MrrMetricCard': true } } })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, vm: wrapper.vm as unknown as State }
}
beforeEach(() => {
  vi.clearAllMocks()
  const NativeURL = URL
  vi.stubGlobal('URL', class extends NativeURL {
    static createObjectURL = vi.fn(() => 'blob:synthetic')
    static revokeObjectURL = vi.fn()
  })
  clearListFilterCache()
  store.current = reactive({ sessionEpoch: 1, isSessionVerified: true, sharedSessionIsCurrent: () => true, allowed: true })
  vi.mocked(getTypeStatistics).mockReset().mockResolvedValue({ data: [] } as Awaited<ReturnType<typeof getTypeStatistics>>)
  vi.mocked(getStatisticsSummary).mockReset().mockResolvedValue(summary(1))
  vi.mocked(getStatisticsDateSummary).mockReset().mockResolvedValue({ data: [] } as Awaited<ReturnType<typeof getStatisticsDateSummary>>)
  vi.mocked(getStatisticsList).mockReset().mockResolvedValue(list(1))
  vi.mocked(exportStatisticsCsv).mockReset()
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()); vi.restoreAllMocks(); vi.unstubAllGlobals() })

describe('统计页请求归属', () => {
  it('类型筛选只请求分组，刷新列表只中止上一次列表查询', async () => {
    const rows = deferred<List>()
    vi.mocked(getStatisticsList).mockReturnValueOnce(rows.promise)
    const { vm } = await setup()
    expect(getStatisticsSummary).not.toHaveBeenCalled()
    expect(getTypeStatistics).toHaveBeenCalledOnce()
    await vm.loadStatisticsList()
    expect(vi.mocked(getStatisticsList).mock.calls[0][1]?.aborted).toBe(true)
    expect(vi.mocked(getStatisticsList).mock.calls[1][1]?.aborted).toBe(false)
    expect(vi.mocked(getTypeStatistics).mock.calls[0][0]?.aborted).toBe(false)
    rows.resolve(list(7))
    await flushPromises()
    expect(vm.statisticsListData.list).toEqual([{ pages: 1 }])
  })
  it('概览失败可单独重试，不触发病案列表请求', async () => {
    vi.mocked(getStatisticsDateSummary).mockRejectedValueOnce(new Error('synthetic'))
    const { vm } = await setup(Page)
    expect(vm.overviewError).toContain('synthetic')
    await vm.loadOverview()
    expect(vm.overviewError).toBe('')
    expect(getStatisticsList).not.toHaveBeenCalled()
  })
  it('总数或明细为空回包时允许重试，保留最后一组完整观察', async () => {
    const { vm: overview } = await setup(Page)
    vi.mocked(getStatisticsSummary).mockResolvedValueOnce({ data: null } as unknown as Summary)
    await overview.loadOverview()
    expect(overview.overviewError).toContain('未取得有效统计概览')
    expect(overview.summaryData.total?.totalRecords).toBe(1)
    await overview.loadOverview()
    expect(overview.overviewError).toBe('')
    const { vm } = await setup()
    vi.mocked(getStatisticsList).mockResolvedValueOnce({ data: null } as unknown as List)
    await vm.loadStatisticsList()
    expect(vm.listError).toContain('未取得有效病案列表')
    expect(vm.canExportList).toBe(false)
    await vm.loadStatisticsList()
    expect(vm.listError).toBe('')
    expect(vm.canExportList).toBe(true)
  })
  it('统计日跳过无效日期，页数和记录数缺测按各自序列留空，真实零值保留', async () => {
    vi.mocked(getStatisticsDateSummary).mockResolvedValueOnce({ data: [
      { date: '2026-02-29', recordCount: 6, totalPages: 5 },
      { date: '2026-04-10', recordCount: -1, totalPages: 0 },
      { date: '2026/04/01', recordCount: 0 },
      { date: ' null ', recordCount: 7, totalPages: 8 },
      { date: '2026-04-02', recordCount: 10, totalPages: 9 },
    ] } as Awaited<ReturnType<typeof getStatisticsDateSummary>>)
    const { vm } = await setup(Page)
    expect(vm.trendCategories).toEqual(['2026-04-01', '2026-04-02', '2026-04-10'])
    expect(vm.trendBars[0].data).toEqual(['-', 9, 0])
    expect(vm.trendLines[0].data).toEqual([0, 10, '-'])
  })
  it('旧概览不覆盖新概览且不提前结束加载', async () => {
    const { vm } = await setup(Page)
    expect(getStatisticsList).not.toHaveBeenCalled()
    const old = deferred<Summary>()
    const current = deferred<Summary>()
    vi.mocked(getStatisticsSummary).mockReturnValueOnce(old.promise).mockReturnValueOnce(current.promise)
    const a = vm.loadOverview()
    const b = vm.loadOverview()
    const previous = vi.mocked(getStatisticsSummary).mock.calls[1][0]
    expect(previous?.aborted).toBe(true)
    expect(vi.mocked(getStatisticsDateSummary).mock.calls[1][0]).toBe(previous)
    old.resolve(summary(2))
    await a
    expect(vm.overviewLoading).toBe(true)
    expect(vm.summaryData.total?.totalRecords).toBe(1)
    current.resolve(summary(3))
    await b
    expect(vm.summaryData.total?.totalRecords).toBe(3)
    expect(vm.overviewLoading).toBe(false)
  })
  it.each(['session', 'permission'])('撤销归属 %s 清除旧数据并拒绝迟到响应', async (kind) => {
    const { vm: overview } = await setup(Page)
    const { vm } = await setup()
    const old = deferred<Summary>()
    const rows = deferred<List>()
    vi.mocked(getStatisticsSummary).mockReturnValueOnce(old.promise)
    vi.mocked(getStatisticsList).mockReturnValueOnce(rows.promise)
    vm.listSearchKeyword = 'synthetic-private'
    const a = overview.loadOverview()
    const b = vm.loadStatisticsList()
    if (kind === 'session') { store.current.sessionEpoch++ }
    else { store.current.allowed = false }
    expect(vm.statisticsListData.list).toEqual([])
    expect(overview.summaryData.total?.totalRecords).toBeUndefined()
    expect(vm.listSearchKeyword).toBe('')
    old.resolve(summary(8)); rows.resolve(list(9))
    await Promise.all([a, b])
    expect(vm.statisticsListData.list).toEqual([])
    expect(overview.summaryData.total?.totalRecords).toBeUndefined()
    expect(vm.canExportList).toBe(false)
    expect(overview.overviewLoading || vm.listLoading).toBe(false)
  })
  it('重新授权启动新请求，旧响应仍然失效', async () => {
    const { vm: overview } = await setup(Page)
    const { vm } = await setup()
    const old = deferred<Summary>()
    const rows = deferred<List>()
    vi.mocked(getStatisticsSummary).mockReturnValueOnce(old.promise).mockResolvedValueOnce(summary(3))
    vi.mocked(getStatisticsList).mockReturnValueOnce(rows.promise).mockResolvedValueOnce(list(3))
    const a = overview.loadOverview()
    const b = vm.loadStatisticsList()
    store.current.allowed = false
    store.current.allowed = true
    await flushPromises()
    old.resolve(summary(8))
    rows.resolve(list(9))
    await Promise.all([a, b])
    expect(overview.summaryData.total?.totalRecords).toBe(3)
    expect(vm.statisticsListData.list).toEqual([{ pages: 3 }])
    expect(vm.canExportList).toBe(true)
  })
  it('离开再进入时恢复草稿，但只按最后提交的条件加载', async () => {
    const { vm, wrapper } = await setup()
    vm.listSearchKeyword = 'submitted'
    await vm.loadStatisticsList()
    vm.listSearchKeyword = 'draft'
    await flushPromises()
    wrapper.unmount()
    wrappers.splice(wrappers.indexOf(wrapper), 1)
    vi.mocked(getStatisticsList).mockClear()
    const next = await setup()
    expect(next.vm.listSearchKeyword).toBe('draft')
    expect(getStatisticsList).toHaveBeenCalledOnce()
    expect(getStatisticsList).toHaveBeenCalledWith(expect.objectContaining({ keyword: 'submitted' }), expect.any(AbortSignal))
    expect(next.vm.canExportList).toBe(false)
    store.current.allowed = false
    await flushPromises()
    store.current.allowed = true
    await flushPromises()
    expect(getStatisticsList).toHaveBeenLastCalledWith({ page: 1, size: 100, sortBy: 'date', sortOrder: 'desc' }, expect.any(AbortSignal))
  })
  it('调整每页条数和排序只重查已提交条件，保留草稿并拒绝按该草稿导出', async () => {
    const { vm } = await setup()
    vm.listSearchKeyword = ' applied '
    await vm.loadStatisticsList()
    vm.listSearchKeyword = 'not-submitted'
    vm.handleListSizeChange(20)
    await flushPromises()
    expect(getStatisticsList).toHaveBeenLastCalledWith({
      keyword: 'applied',
      page: 1,
      size: 20,
      sortBy: 'date',
      sortOrder: 'desc',
    }, expect.any(AbortSignal))
    expect(vm.canExportList).toBe(false)
    vm.handleListPageChange(3)
    await flushPromises()
    expect(getStatisticsList).toHaveBeenLastCalledWith({
      keyword: 'applied',
      page: 3,
      size: 20,
      sortBy: 'date',
      sortOrder: 'desc',
    }, expect.any(AbortSignal))
    vm.handleSortChange({ prop: 'pages', order: 'ascending' })
    await flushPromises()
    expect(getStatisticsList).toHaveBeenLastCalledWith({
      keyword: 'applied',
      page: 1,
      size: 20,
      sortBy: 'pages',
      sortOrder: 'asc',
    }, expect.any(AbortSignal))
    expect(vm.listSearchKeyword).toBe('not-submitted')
    await vm.handleExportTable()
    expect(exportStatisticsCsv).not.toHaveBeenCalled()
  })
  it.each(['list', 'export'])('统计列表 %s 被拒绝后清除旧数据和未提交草稿', async (action) => {
    const { vm } = await setup()
    const denied = { response: { status: 403 } }
    if (action === 'list') { vi.mocked(getStatisticsList).mockRejectedValueOnce(denied) }
    else { vi.mocked(exportStatisticsCsv).mockRejectedValueOnce(denied) }
    const task = action === 'list' ? vm.loadStatisticsList() : vm.handleExportTable()
    vm.listSearchKeyword = 'draft'
    await task
    expect(vm.listError).toContain('权限')
    expect(vm.listSearchKeyword).toBe('')
    expect(vm.statisticsListData.list).toEqual([])
    expect(vm.canExportList).toBe(false)
  })
  it('下载触发异常也会移除链接和释放临时URL', async () => {
    const { vm } = await setup()
    vi.mocked(exportStatisticsCsv).mockResolvedValueOnce({ data: new Blob(['synthetic']) } as Awaited<ReturnType<typeof exportStatisticsCsv>>)
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => { throw new Error('synthetic click failure') })
    await vm.handleExportTable()
    expect(document.querySelector('a[href="blob:synthetic"]')).toBeNull()
    expect(message.error).toHaveBeenCalledTimes(1)
    expect(vm.exportLoading).toBe(false)
    await vi.waitFor(() => expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:synthetic'))
  })
  it('导出期间更改筛选条件后，旧结果不会触发下载且可重新查询导出', async () => {
    const { vm } = await setup()
    vi.mocked(exportStatisticsCsv).mockResolvedValueOnce({ data: new Blob(['synthetic']) } as Awaited<ReturnType<typeof exportStatisticsCsv>>)
    const task = vm.handleExportTable()
    expect(exportStatisticsCsv).toHaveBeenCalledOnce()
    vm.listSearchKeyword = 'changed'
    await task
    expect(URL.createObjectURL).not.toHaveBeenCalled()
    expect(vm.exportLoading).toBe(false)
    expect(vm.canExportList).toBe(false)
    await vm.loadStatisticsList()
    expect(vm.canExportList).toBe(true)
  })
  it('当前授权下正常导出并释放临时URL', async () => {
    const { vm } = await setup()
    vi.mocked(exportStatisticsCsv).mockResolvedValueOnce({ data: new Blob(['synthetic']) } as Awaited<ReturnType<typeof exportStatisticsCsv>>)
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    await vm.handleExportTable()
    expect(click).toHaveBeenCalledTimes(1)
    expect(message.success).toHaveBeenCalledTimes(1)
    expect(vm.exportLoading).toBe(false)
    await vi.waitFor(() => expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:synthetic'))
  })
  it.each(['session', 'shared', 'permission', 'unmount'])('归属失效 %s 后禁止迟到CSV下载', async (kind) => {
    const { wrapper, vm } = await setup()
    const pending = deferred<Awaited<ReturnType<typeof exportStatisticsCsv>>>()
    vi.mocked(exportStatisticsCsv).mockReturnValueOnce(pending.promise)
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const task = vm.handleExportTable()
    expect(exportStatisticsCsv).toHaveBeenCalledTimes(1)
    if (kind === 'session') { store.current.sessionEpoch++ }
    else if (kind === 'permission') { store.current.allowed = false }
    else if (kind === 'shared') { store.current.sharedSessionIsCurrent = () => false }
    else { wrapper.unmount(); wrappers.splice(wrappers.indexOf(wrapper), 1) }
    pending.resolve({ data: new Blob(['synthetic']) } as Awaited<ReturnType<typeof exportStatisticsCsv>>)
    await task
    expect(URL.createObjectURL).not.toHaveBeenCalled()
    expect(click).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalled()
    expect(message.error).not.toHaveBeenCalled()
    expect(vm.exportLoading).toBe(false)
  })
})

it('概览部分失败立即取消同组在途请求，保留上次完整结果并允许重试', async () => {
  const { vm } = await setup(Page)
  const pending = deferred<Summary>()
  vi.mocked(getStatisticsSummary).mockReturnValueOnce(pending.promise)
  vi.mocked(getStatisticsDateSummary).mockRejectedValueOnce(new Error('synthetic-date'))
  await vm.loadOverview()
  const signal = vi.mocked(getStatisticsSummary).mock.lastCall?.[0]
  expect(signal?.aborted).toBe(true)
  expect(vm.overviewError).toContain('synthetic-date')
  expect(vm.overviewLoading).toBe(false)
  expect(vm.summaryData.total?.totalRecords).toBe(1)
  vi.mocked(getStatisticsSummary).mockResolvedValueOnce(summary(3))
  await vm.loadOverview()
  pending.resolve(summary(8))
  await flushPromises()
  expect(vm.summaryData.total?.totalRecords).toBe(3)
  expect(vm.overviewError).toBe('')
})

it('类型重试与明细请求独立，旧分组不能覆盖新结果或结束明细加载', async () => {
  const { vm } = await setup()
  type Types = Awaited<ReturnType<typeof getTypeStatistics>>
  const stale = deferred<Types>()
  const pending = deferred<List>()
  vi.mocked(getStatisticsList).mockReturnValueOnce(pending.promise)
  const rows = vm.loadStatisticsList()
  const signal = vi.mocked(getStatisticsList).mock.lastCall?.[1]
  vi.mocked(getTypeStatistics).mockReturnValueOnce(stale.promise).mockRejectedValueOnce(new Error('offline'))
  const old = vm.loadTypes()
  const previous = vi.mocked(getTypeStatistics).mock.lastCall?.[0]
  await vm.loadTypes()
  expect(previous?.aborted).toBe(true)
  expect(vm.typesFailed).toBe(true)
  vi.mocked(getTypeStatistics).mockResolvedValueOnce({ data: null } as unknown as Types)
  await vm.loadTypes()
  expect(vm.typesFailed).toBe(true)
  vi.mocked(getTypeStatistics).mockResolvedValueOnce({ data: [{ type: 'current' }] } as Types)
  await vm.loadTypes()
  stale.resolve({ data: [{ type: 'obsolete' }] } as Types)
  await old
  expect(vm.archiveTypes).toEqual(['current'])
  expect(vm.typesFailed).toBe(false)
  expect(getStatisticsList).toHaveBeenCalledTimes(2)
  expect(signal?.aborted).toBe(false)
  expect(vm.listLoading).toBe(true)
  pending.resolve(list(4))
  await rows
  expect(vm.statisticsListData.list).toEqual([{ pages: 4 }])
})

it('卸载同时取消分组与明细，迟到响应和排队重试不再生效', async () => {
  const { vm, wrapper } = await setup()
  const rows = deferred<List>()
  const types = deferred<Awaited<ReturnType<typeof getTypeStatistics>>>()
  vi.mocked(getStatisticsList).mockReturnValueOnce(rows.promise)
  vi.mocked(getTypeStatistics).mockReturnValueOnce(types.promise)
  const inflight = [vm.loadTypes(), vm.loadStatisticsList()]
  wrapper.unmount()
  wrappers.pop()
  expect(vi.mocked(getStatisticsList).mock.lastCall?.[1]?.aborted).toBe(true)
  expect(vi.mocked(getTypeStatistics).mock.lastCall?.[0]?.aborted).toBe(true)
  rows.resolve(list(8))
  types.resolve({ data: [] })
  await Promise.all(inflight)
  await Promise.all([vm.loadTypes(), vm.loadStatisticsList()])
  expect(getStatisticsList).toHaveBeenCalledTimes(2)
  expect(getTypeStatistics).toHaveBeenCalledTimes(2)
  expect(vm.statisticsListData.list).toEqual([{ pages: 1 }])
  expect(vm.listLoading).toBe(false)
})
