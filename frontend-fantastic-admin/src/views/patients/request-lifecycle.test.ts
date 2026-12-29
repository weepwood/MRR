import type { PatientRecord } from '@/api/modules/patients'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive, ref } from 'vue'
import { getPatients } from '@/api/modules/patients'
import { clearListFilterCache, restoreListFilterCache } from '@/composables/useListFilterCache'
import { loadEffectiveSystemSettings } from '@/utils/system-settings'
import Page from './index.vue'

const { store } = vi.hoisted(() => ({ store: { current: undefined as unknown as { sessionEpoch: number, isSessionVerified: boolean } } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/api/modules/patients', () => ({ getPatients: vi.fn() }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => store.current.isSessionVerified }) }))
vi.mock('@/composables/useTableActionLayout', () => ({ useTableActionLayout: () => ({ maxInlineActions: ref(1), actionColumnWidth: ref(120) }) }))
vi.mock('@/utils/system-settings', () => ({ loadEffectiveSystemSettings: vi.fn().mockResolvedValue({ settings: { patientIdCardRevealEnabled: false, patientIdCardCopyEnabled: false } }), SYSTEM_SETTINGS_UPDATED_EVENT: 'synthetic-settings', SYSTEM_SETTINGS_STORAGE_KEY: 'synthetic-settings-storage', readLocalSystemSettings: vi.fn(() => null) }))

type Response = Awaited<ReturnType<typeof getPatients>>
function response(id: number, page = 1): Response {
  return { data: { list: [{ id }], total: 100, page, size: 20 } }
}
function deferred<T>() {
  let resolve!: (v: T) => void
  let reject!: (e: Error) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
interface State {
  maskIdCard: (value?: string) => string
  handleEdit: (row: PatientRecord) => void
  editDialogVisible: boolean
  editingPatient?: PatientRecord
  readDenied: boolean
  tableData: PatientRecord[]
  loading: boolean
  error: string
  loadedRowOffset: number
  page: number
  patientIdCardRevealEnabled: boolean
  patientIdCardCopyEnabled: boolean
  loadIdCardSettings: () => Promise<void>
  loadData: () => Promise<void>
  keywordDraft: string
  handleSearch: () => Promise<void>
  retryList: () => Promise<void>
  resetFilters: () => Promise<void>
  handleSizeChange: (size: number) => Promise<void>
  handlePageChange: (p: number) => Promise<void>
}
const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup() {
  const wrapper = shallowMount(Page, { global: { stubs: { 'el-button': true, 'el-table': true, 'el-table-column': true, 'el-pagination': true, 'el-input': true, 'el-segmented': true, 'router-link': true, 'FaIcon': true } } })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, vm: wrapper.vm as unknown as State }
}
beforeEach(() => {
  clearListFilterCache()
  store.current = reactive({ sessionEpoch: 1, isSessionVerified: true, sharedSessionIsCurrent: () => true })
  vi.mocked(loadEffectiveSystemSettings).mockResolvedValue({ settings: { patientIdCardRevealEnabled: false, patientIdCardCopyEnabled: false } } as Awaited<ReturnType<typeof loadEffectiveSystemSettings>>)
  vi.mocked(getPatients).mockReset().mockResolvedValue(response(1))
})
afterEach(() => {
  wrappers.splice(0).forEach(w => w.unmount())
  clearListFilterCache()
})

describe('患者列表请求归属', () => {
  it('翻页、调页长与失败重试保留上次查询，草稿只在主动提交后生效', async () => {
    const { vm } = await setup()
    vm.keywordDraft = '  SUBMITTED '
    await vm.handleSearch()
    expect(getPatients).toHaveBeenLastCalledWith({ page: 1, size: 20, keyword: 'SUBMITTED' }, expect.any(AbortSignal))
    vm.keywordDraft = 'DRAFT'
    await vm.handlePageChange(2)
    expect(getPatients).toHaveBeenLastCalledWith({ page: 2, size: 20, keyword: 'SUBMITTED' }, expect.any(AbortSignal))
    vi.mocked(getPatients).mockRejectedValueOnce(new Error('offline'))
    await vm.handleSizeChange(10)
    expect(vm.error).toContain('offline')
    await vm.retryList()
    expect(vm.error).toBe('')
    expect(getPatients).toHaveBeenLastCalledWith({ page: 1, size: 10, keyword: 'SUBMITTED' }, expect.any(AbortSignal))
    expect(vm.keywordDraft).toBe('DRAFT')
    await vm.resetFilters()
    expect(vm.keywordDraft).toBe('')
    expect(getPatients).toHaveBeenLastCalledWith({ page: 1, size: 10 }, expect.any(AbortSignal))
  })
  it('同一会话恢复草稿但按已提交条件查询，读权限失效后两者一起清空', async () => {
    const { vm, wrapper } = await setup()
    vm.keywordDraft = 'SUBMITTED'
    await vm.handleSearch()
    vm.keywordDraft = 'DRAFT'
    await flushPromises()
    wrapper.unmount()
    wrappers.splice(wrappers.indexOf(wrapper), 1)
    vi.mocked(getPatients).mockClear()
    const next = await setup()
    expect(next.vm.keywordDraft).toBe('DRAFT')
    expect(getPatients).toHaveBeenCalledExactlyOnceWith({ page: 1, size: 20, keyword: 'SUBMITTED' }, expect.any(AbortSignal))
    store.current.isSessionVerified = false
    await flushPromises()
    expect(next.vm.keywordDraft).toBe('')
    expect(restoreListFilterCache('patients')).toBeUndefined()
    expect(getPatients).toHaveBeenCalledOnce()
    store.current.isSessionVerified = true
    await flushPromises()
    expect(getPatients).toHaveBeenLastCalledWith({ page: 1, size: 20 }, expect.any(AbortSignal))
  })
  it('无有效分页结果时提供重试，不能用空态冒充查询成功', async () => {
    vi.mocked(getPatients).mockResolvedValueOnce({ data: null } as unknown as Response)
    const { vm } = await setup()
    expect(vm.error).toContain('未取得有效患者列表')
    await vm.retryList()
    expect(vm.error).toBe('')
    expect(vm.tableData).toEqual([{ id: 1 }])
  })
  it('迟到旧页不会覆盖新页及行号', async () => {
    const { vm } = await setup()
    const old = deferred<Response>()
    vi.mocked(getPatients).mockReturnValueOnce(old.promise).mockResolvedValueOnce(response(3, 3))
    const first = vm.loadData()
    const signal = vi.mocked(getPatients).mock.lastCall?.[1]
    vm.handlePageChange(3)
    expect(signal?.aborted).toBe(true)
    await flushPromises()
    old.resolve(response(2))
    await first
    expect(vm.tableData).toEqual([{ id: 3 }])
    expect(vm.loadedRowOffset).toBe(40)
  })
  it('旧失败不清空结果或结束当前加载', async () => {
    const { vm } = await setup()
    const old = deferred<Response>()
    const current = deferred<Response>()
    vi.mocked(getPatients).mockReturnValueOnce(old.promise).mockReturnValueOnce(current.promise)
    const a = vm.loadData()
    const b = vm.loadData()
    old.reject(new Error('synthetic old error'))
    await a
    expect(vm.loading).toBe(true)
    expect(vm.error).toBe('')
    expect(vm.tableData).toEqual([{ id: 1 }])
    current.resolve(response(2))
    await b
    expect(vm.tableData).toEqual([{ id: 2 }])
    expect(vm.loading).toBe(false)
  })
  it('会话失效清空旧列表并拒绝迟到响应', async () => {
    const { vm } = await setup()
    const pending = deferred<Response>()
    vi.mocked(getPatients).mockReturnValueOnce(pending.promise)
    const task = vm.loadData()
    const signal = vi.mocked(getPatients).mock.lastCall?.[1]
    store.current.sessionEpoch++
    expect(signal?.aborted).toBe(true)
    store.current.isSessionVerified = false
    await flushPromises()
    pending.resolve(response(9))
    await task
    expect(vm.tableData).toEqual([])
    expect(vm.loading).toBe(false)
  })
  it('较新设置事件关闭显示及复制后，迟到页面请求不能重新启用', async () => {
    const { vm } = await setup()
    const pending = deferred<Awaited<ReturnType<typeof loadEffectiveSystemSettings>>>()
    vi.mocked(loadEffectiveSystemSettings).mockReturnValueOnce(pending.promise)
    const task = vm.loadIdCardSettings()
    window.dispatchEvent(new CustomEvent('synthetic-settings', { detail: { patientIdCardRevealEnabled: false, patientIdCardCopyEnabled: false } }))
    pending.resolve({ settings: { patientIdCardRevealEnabled: true, patientIdCardCopyEnabled: true } } as Awaited<ReturnType<typeof loadEffectiveSystemSettings>>)
    await task
    expect(vm.patientIdCardRevealEnabled).toBe(false)
    expect(vm.patientIdCardCopyEnabled).toBe(false)
  })
  it('退出会话后清除显示及复制开关且忽略后续设置事件', async () => {
    const { vm } = await setup()
    const enabled = { patientIdCardRevealEnabled: true, patientIdCardCopyEnabled: true }
    window.dispatchEvent(new CustomEvent('synthetic-settings', { detail: enabled }))
    expect(vm.patientIdCardCopyEnabled).toBe(true)
    store.current.isSessionVerified = false
    expect(vm.patientIdCardRevealEnabled).toBe(false)
    expect(vm.patientIdCardCopyEnabled).toBe(false)
    window.dispatchEvent(new CustomEvent('synthetic-settings', { detail: enabled }))
    expect(vm.patientIdCardCopyEnabled).toBe(false)
  })
  it('异常短证件号始终掩码，正常证件格式保持原有展示', async () => {
    const { vm } = await setup()
    expect(vm.maskIdCard('1234567')).toBe('*******')
    expect(vm.maskIdCard('1')).toBe('*')
    expect(vm.maskIdCard('110101199001011111')).toBe('110***********1111')
    expect(vm.maskIdCard('')).toBe('—')
  })
  it('拒绝读取立即清空关键字、编辑草稿及展示开关，恢复不复用旧草稿', async () => {
    const { vm } = await setup()
    vm.keywordDraft = 'synthetic'
    vm.handleEdit(vm.tableData[0])
    expect(vm.editDialogVisible).toBe(true)
    window.dispatchEvent(new CustomEvent('synthetic-settings', { detail: { patientIdCardRevealEnabled: true, patientIdCardCopyEnabled: true } }))
    vi.mocked(getPatients).mockRejectedValueOnce({ response: { status: 403 } })
    await vm.handleSearch()
    expect(vm.readDenied).toBe(true)
    expect(vm.editingPatient).toBeUndefined()
    expect(vm.editDialogVisible).toBe(false)
    expect(vm.patientIdCardRevealEnabled).toBe(false)
    expect(vm.keywordDraft).toBe('')
    expect(vm.tableData).toEqual([])
    await vm.retryList()
    expect(vm.readDenied).toBe(false)
    expect(vm.tableData[0].id).toBe(1)
  })
  it('结果更新后旧行不能再打开编辑', async () => {
    const { vm } = await setup()
    const old = vm.tableData[0]
    vi.mocked(getPatients).mockResolvedValueOnce(response(2))
    await vm.loadData()
    vm.handleEdit(old)
    expect(vm.editDialogVisible).toBe(false)
  })
})
