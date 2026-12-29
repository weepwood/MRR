import { shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import Page from './index.vue'

const { store, request, download, receipt, failure } = vi.hoisted(() => ({
  store: { current: { allowed: true, stats: true, sessionEpoch: 1, sharedSessionIsCurrent: () => true } },
  request: vi.fn(),
  download: vi.fn(),
  receipt: vi.fn(),
  failure: vi.fn(),
}))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: (permission: string) => permission === 'statistics:read' ? store.current.stats : store.current.allowed }) }))
vi.mock('vue-router', () => ({ useRoute: () => ({ query: { dataset: 'scan' } }), useRouter: () => ({ replace: vi.fn() }) }))
vi.mock('@/api/modules/data-exchange', () => ({ exportDataExchangeCsv: request }))
vi.mock('@/utils/file-download', async original => ({ ...await original<typeof import('@/utils/file-download')>(), downloadBlob: download }))
vi.mock('element-plus', async original => ({ ...await original<typeof import('element-plus')>(), ElMessage: { error: failure } }))
vi.mock('./scan-volume', () => ({ readScanVolume: receipt, readDatasetVolume: receipt }))
const wrappers: ReturnType<typeof shallowMount>[] = []

interface State {
  patientFilters: { keyword: string }
  statisticsFilters: { bah: string }
  statisticsDateRange: null
  archiveBoxFilters: { boxNo: string }
  scanFilters: { afterId?: number, folder?: string }
  archiveFilters: { keyword: string }
  volume?: { count: number, next?: number | string }
  exportDataset: (tab: string, next?: boolean) => Promise<void>
  exportScans: (next?: boolean) => Promise<void>
  activeTab: string
}
function mount() {
  const wrapper = shallowMount(Page, {
    global: { stubs: { MrrFilterBar: true, ElInput: true, ElButton: true, ElInputNumber: true, ElDatePicker: true, ElSelect: true, ElOption: true, ElSegmented: true } },
  })
  wrappers.push(wrapper)
  const vm = wrapper.vm as unknown as State
  vm.scanFilters.folder = 'fixture'
  vm.scanFilters.afterId = 9
  return { vm, wrapper }
}
beforeEach(() => {
  vi.resetAllMocks()
  store.current = reactive({ allowed: true, stats: true, sessionEpoch: 1, sharedSessionIsCurrent: () => true })
  request.mockResolvedValue({ data: new Blob(['fixture']), headers: {} })
  receipt.mockResolvedValue({ count: 100000, next: 409855 })
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()) })
it('续卷沿用筛选条件和服务器游标，失败可原位重试，末卷不再请求', async () => {
  const { vm } = mount()
  await vm.exportScans()
  expect(vm.volume?.next).toBe(409855)
  request.mockRejectedValueOnce(new Error('offline'))
  await vm.exportScans(true)
  expect(failure).toHaveBeenCalledOnce()
  expect(vm.volume?.next).toBe(409855)
  receipt.mockResolvedValueOnce({ count: 3 })
  await Promise.all([vm.exportScans(true), vm.exportScans(true)])
  await vm.exportScans(true)
  expect(request.mock.calls.map(call => call.slice(0, 2))).toEqual([9, 409855, 409855].map(afterId => ['scan', { folder: 'fixture', afterId }]))
  expect(download).toHaveBeenCalledTimes(2)
  expect(vm.volume?.next).toBeUndefined()
})
it.each(['filter', 'session', 'tab', 'permission', 'unmount'])('丢弃失效响应：%s', async (change) => {
  const { vm, wrapper } = mount()
  await vm.exportScans()
  const next = vm.exportScans(true)
  if (change === 'filter') { vm.scanFilters.folder = 'other'; vm.scanFilters.folder = 'fixture' }
  if (change === 'session') { store.current.sessionEpoch++ }
  if (change === 'tab') { vm.activeTab = 'patients' }
  if (change === 'permission') { store.current.allowed = false }
  if (change === 'unmount') { wrapper.unmount() }
  await next
  expect(download).toHaveBeenCalledOnce()
  expect(vm.volume).toBeUndefined()
})

it('主档续卷原样使用大整数游标，失败保留，筛选变化作废', async () => {
  const { vm } = mount()
  vm.activeTab = 'archives'
  vm.archiveFilters.keyword = 'fixture'
  const cursor = '9007199254740993'
  receipt.mockResolvedValueOnce({ count: 100000, next: cursor })
  await vm.exportDataset('archives')
  request.mockRejectedValueOnce(new Error('offline'))
  await vm.exportDataset('archives', true)
  expect(vm.volume?.next).toBe(cursor)
  const retry = vm.exportDataset('archives', true)
  vm.archiveFilters.keyword = 'changed'
  await retry
  await vm.exportDataset('archives', true)
  expect(request.mock.calls.map(call => call.slice(0, 2))).toEqual([
    ['archives', { keyword: 'fixture' }],
    ['archives', { keyword: 'fixture', afterId: cursor }],
    ['archives', { keyword: 'fixture', afterId: cursor }],
  ])
  expect(download).toHaveBeenCalledOnce()
  expect(vm.volume).toBeUndefined()
})

it('患者、统计和装箱导出清理首尾空格，保留字面符号、前导零和空日期', async () => {
  const { vm } = mount()
  vm.activeTab = 'patients'
  vm.patientFilters.keyword = ' A_% '
  await vm.exportDataset('patients')
  vm.activeTab = 'statistics'
  vm.statisticsFilters.bah = ' 00123 '
  vm.statisticsDateRange = null
  await vm.exportDataset('statistics')
  vm.activeTab = 'archive-boxes'
  vm.archiveBoxFilters.boxNo = ' Box_ '
  await vm.exportDataset('archive-boxes')
  expect(request.mock.calls.map(call => call.slice(0, 2))).toEqual([
    ['patients', { keyword: 'A_%' }],
    ['statistics', { bah: '00123' }],
    ['archive-boxes', { boxNo: 'Box_' }],
  ])
})

it('患者导出拒绝时清空敏感条件和游标，网络失败保留条件', async () => {
  const { vm } = mount()
  vm.activeTab = 'patients'
  vm.patientFilters.keyword = 'synthetic'
  request.mockRejectedValueOnce(new Error('offline'))
  await vm.exportDataset('patients')
  expect(vm.patientFilters.keyword).toBe('synthetic')
  request.mockRejectedValueOnce({ response: { status: 403 } })
  await vm.exportDataset('patients')
  expect(vm.patientFilters.keyword).toBe('')
  expect(vm.volume).toBeUndefined()
  expect(download).not.toHaveBeenCalled()
})

it('患者撤权立即取消并释放旧请求，恢复后不交付迟到文件', async () => {
  const { vm } = mount()
  vm.activeTab = 'patients'
  vm.patientFilters.keyword = 'synthetic'
  let finish!: () => void
  request.mockReturnValueOnce(new Promise((resolve) => { finish = () => resolve({ data: new Blob(), headers: {} }) }))
  const pending = vm.exportDataset('patients')
  const signal = request.mock.calls[0][2]
  store.current.allowed = false
  store.current.allowed = true
  expect(signal?.aborted).toBe(true)
  expect(vm.patientFilters.keyword).toBe('')
  await vm.exportDataset('patients')
  finish()
  await pending
  expect(request).toHaveBeenCalledTimes(2)
  expect(download).toHaveBeenCalledOnce()
})

it('共享账号切换后不交付正在核对的文件', async () => {
  const { vm } = mount()
  receipt.mockImplementationOnce(async () => {
    store.current.sharedSessionIsCurrent = () => false
    return { count: 1 }
  })
  await vm.exportScans()
  expect(download).not.toHaveBeenCalled()
})

it('撤销患者读取权限不影响仍获授权的统计导出', async () => {
  const { vm } = mount()
  vm.patientFilters.keyword = 'synthetic'
  vm.activeTab = 'statistics'
  vm.statisticsFilters.bah = '001'
  const pending = vm.exportDataset('statistics')
  store.current.allowed = false
  await pending
  expect(download).toHaveBeenCalledOnce()
  expect(vm.patientFilters.keyword).toBe('')
  expect(vm.statisticsFilters.bah).toBe('001')
  expect(vm.volume?.next).toBe(409855)
  store.current.stats = false
  expect(vm.volume).toBeUndefined()
  expect(vm.statisticsFilters.bah).toBe('')
  await vm.exportDataset('statistics')
  expect(request).toHaveBeenCalledOnce()
})

it.each(['epoch', 'unmount'])('会话变更或离页后取消请求，不显示迟到错误 %s', async (reason) => {
  const { vm, wrapper } = mount()
  request.mockRejectedValueOnce(new Error('late failure'))
  const pending = vm.exportScans()
  if (reason === 'epoch') { store.current.sessionEpoch++ }
  else { wrapper.unmount() }
  await pending
  expect(request.mock.calls[0][2].aborted).toBe(true)
  expect(failure).not.toHaveBeenCalled()
  expect(download).not.toHaveBeenCalled()
})
