import type { ArchiveBoxRecord } from '@/api/modules/archive-boxes'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive, ref } from 'vue'
import { createArchiveBoxRecord, deleteArchiveBoxRecord, getArchiveBoxGroups, getArchiveBoxRecord, getArchiveBoxRecords, getArchiveBoxSummary, updateArchiveBoxRecord } from '@/api/modules/archive-boxes'
import Page from './index.vue'

const { store, confirm, success } = vi.hoisted(() => ({
  store: { current: undefined as unknown as { sessionEpoch: number, isSessionVerified: boolean, sharedSessionIsCurrent: () => boolean, canEdit: boolean } },
  confirm: vi.fn(),
  success: vi.fn(),
}))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: (permission: string) => store.current.isSessionVerified && (permission !== 'record:edit' || store.current.canEdit) }) }))
vi.mock('@/api/modules/archive-boxes', () => ({
  createArchiveBoxRecord: vi.fn(),
  deleteArchiveBoxRecord: vi.fn(),
  getArchiveBoxGroups: vi.fn(),
  getArchiveBoxRecord: vi.fn(),
  getArchiveBoxRecords: vi.fn(),
  getArchiveBoxSummary: vi.fn(),
  updateArchiveBoxRecord: vi.fn(),
}))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm } }))
vi.mock('element-plus', () => ({ ElMessage: { success, warning: vi.fn() } }))
vi.mock('@/composables/useTableActionLayout', () => ({ useTableActionLayout: () => ({ maxInlineActions: ref(1), actionColumnWidth: ref(120) }) }))

function deferred<T>() {
  let resolve!: (v: T) => void
  let reject!: (error: Error) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const record = (id: number): ArchiveBoxRecord => ({ id, editVersion: 'a'.repeat(64), bah: `synthetic-${id}`, boxNo: 'BOX-SYNTHETIC', status: 'NORMAL' })
const result = (id: number, page = 1, size = 20) => ({ data: { list: [record(id)], page, size, total: 300 } })
const groups = { data: { list: [{ boxNo: 'BOX-SYNTHETIC', recordCount: 1, abnormalCount: 0 }], page: 1, size: 100, total: 1 } }
interface State {
  form: ArchiveBoxRecord
  records: ArchiveBoxRecord[]
  summary?: { totalRecords: number }
  summaryError: string
  loadSummary: () => Promise<void>
  openCreate: () => void
  recordRowOffset: number
  page: number
  changeRecordSize: (size: number) => Promise<void>
  loading: boolean
  error: string
  dialogVisible: boolean
  submitting: boolean
  loadRecords: (options?: { reuseSubmitted?: boolean }) => Promise<void>
  handleSearch: () => Promise<void>
  resetFilters: () => Promise<void>
  handleViewChange: (v: string) => void
  filters: { keyword: string, bah: string, sjh: string, status: string, boxNo: string }
  boxKeyword: string
  boxPage: number
  batchOpen: boolean
  sourceBox: string
  openBox: (boxNo: string) => Promise<void>
  returnToBoxes: () => Promise<void>
  returnToRecords: () => Promise<void>
  size: number
  openEdit: (row: ArchiveBoxRecord) => Promise<void>
  submitForm: () => Promise<void>
  removeRecord: (row: ArchiveBoxRecord) => Promise<void>
}
const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup() {
  const wrapper = shallowMount(Page, { global: { stubs: { 'el-button': true, 'MrrDialog': true, 'el-form': true, 'el-form-item': true, 'el-table': true, 'el-table-column': true, 'el-pagination': true, 'el-segmented': true, 'el-input': true, 'el-select': true, 'el-option': true, 'el-tag': true, 'FaIcon': true, 'MrrMetricCard': true } } })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper.vm as unknown as State
}
beforeEach(() => {
  store.current = reactive({ sessionEpoch: 1, isSessionVerified: true, sharedSessionIsCurrent: () => true, canEdit: true })
  confirm.mockReset().mockResolvedValue(undefined)
  success.mockReset()
  vi.mocked(getArchiveBoxRecord).mockReset().mockImplementation(async id => ({ data: record(id) }))
  vi.mocked(getArchiveBoxRecords).mockReset().mockResolvedValue(result(1))
  vi.mocked(getArchiveBoxGroups).mockReset().mockResolvedValue(groups)
  vi.mocked(getArchiveBoxSummary).mockReset().mockResolvedValue({ data: { totalRecords: 1, totalBoxes: 1, missingCount: 0, abnormalCount: 0 } })
  vi.mocked(updateArchiveBoxRecord).mockReset().mockResolvedValue({ data: record(1) })
  vi.mocked(createArchiveBoxRecord).mockReset().mockResolvedValue({ data: record(2) })
  vi.mocked(deleteArchiveBoxRecord).mockReset().mockResolvedValue({ data: 'ok' })
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()) })

describe('装箱操作归属', () => {
  it('从明细查箱只查目标箱号，返回恢复原页和输入草稿，不提交草稿', async () => {
    const vm = await setup()
    Object.assign(vm.filters, { bah: 'prior', sjh: 'prior-shelf', status: 'NORMAL', keyword: 'first' })
    vm.size = 50
    vm.page = 3
    await vm.loadRecords()
    vm.filters.keyword = 'draft'
    await vm.openBox('BOX-SYNTHETIC')
    expect(getArchiveBoxRecords).toHaveBeenLastCalledWith({
      page: 1,
      size: 50,
      boxNo: 'BOX-SYNTHETIC',
      sortBy: 'updatedAt',
      sortOrder: 'desc',
    }, expect.any(AbortSignal))
    await vm.changeRecordSize(10)
    await vm.openBox('BOX-SYNTHETIC')
    await vm.returnToRecords()
    expect(getArchiveBoxRecords).toHaveBeenLastCalledWith({
      page: 3,
      size: 50,
      bah: 'prior',
      sjh: 'prior-shelf',
      status: 'NORMAL',
      keyword: 'first',
      sortBy: 'updatedAt',
      sortOrder: 'desc',
    }, expect.any(AbortSignal))
    expect(vm.page).toBe(3)
    expect(vm.size).toBe(50)
    expect(vm.filters).toEqual({ bah: 'prior', sjh: 'prior-shelf', boxNo: '', status: 'NORMAL', keyword: 'draft' })
    vi.mocked(getArchiveBoxRecords).mockClear()
    await vm.returnToRecords()
    expect(getArchiveBoxRecords).not.toHaveBeenCalled()
  })
  it('返回原查询失败，重试仍沿用已提交的条件', async () => {
    const vm = await setup()
    vm.filters.bah = 'prior'
    await vm.handleSearch()
    vm.filters.bah = 'draft'
    await vm.openBox('BOX-SYNTHETIC')
    vi.mocked(getArchiveBoxRecords).mockRejectedValueOnce(new Error('synthetic failure'))
    await vm.returnToRecords()
    expect(vm.error).toBe('synthetic failure')
    await vm.loadRecords({ reuseSubmitted: true })
    expect(getArchiveBoxRecords).toHaveBeenLastCalledWith(expect.objectContaining({ bah: 'prior' }), expect.any(AbortSignal))
    expect(vm.filters.bah).toBe('draft')
  })
  it.each(['handleSearch', 'resetFilters'] as const)('主动查询或重置后清除旧的返回位置 %s', async (action) => {
    const vm = await setup()
    await vm.openBox('BOX-SYNTHETIC')
    await vm[action]()
    vi.mocked(getArchiveBoxRecords).mockClear()
    await vm.returnToRecords()
    expect(getArchiveBoxRecords).not.toHaveBeenCalled()
  })
  it('换账号或失去读取权限时关闭批量查档窗口', async () => {
    const vm = await setup()
    vm.batchOpen = true
    store.current.sessionEpoch++
    expect(vm.batchOpen).toBe(false)
    vm.batchOpen = true
    store.current.isSessionVerified = false
    expect(vm.batchOpen).toBe(false)
  })
  it('变更账号或撤销读取权限后不能返回旧明细', async () => {
    const vm = await setup()
    for (const revoke of [false, true]) {
      vm.filters.bah = 'prior'
      await vm.loadRecords()
      await vm.openBox('BOX-SYNTHETIC')
      if (revoke) { store.current.isSessionVerified = false }
      else { store.current.sessionEpoch++ }
      await flushPromises()
      vi.mocked(getArchiveBoxRecords).mockClear()
      await vm.returnToRecords()
      expect(getArchiveBoxRecords).not.toHaveBeenCalled()
      expect(vm.filters.bah).toBe('')
    }
  })
  it('按箱号查询只提交目标箱号，返回时沿用箱号视图的独立分页与条件', async () => {
    const vm = await setup()
    Object.assign(vm.filters, { keyword: 'prior', sjh: 'old', bah: 'demo', status: 'MISSING', boxNo: 'other' })
    vm.page = 5
    vm.boxKeyword = 'SYN'
    vm.boxPage = 2
    vm.handleViewChange('boxes')
    await flushPromises()
    vm.boxKeyword = 'unsubmitted'
    await vm.openBox('BOX-SYNTHETIC')
    expect(getArchiveBoxRecords).toHaveBeenCalledTimes(2)
    expect(getArchiveBoxRecords).toHaveBeenLastCalledWith({
      page: 1,
      size: 20,
      sortBy: 'updatedAt',
      sortOrder: 'desc',
      boxNo: 'BOX-SYNTHETIC',
    }, expect.any(AbortSignal))
    expect(vm.filters).toEqual({ keyword: '', sjh: '', bah: '', status: '', boxNo: 'BOX-SYNTHETIC' })
    expect(vm.sourceBox).toBe('BOX-SYNTHETIC')
    await vm.returnToBoxes()
    expect(vm.boxKeyword).toBe('unsubmitted')
    expect(getArchiveBoxGroups).toHaveBeenCalledTimes(2)
    expect(getArchiveBoxGroups).toHaveBeenLastCalledWith({ page: 2, size: 100, keyword: 'SYN' }, expect.any(AbortSignal))
    expect(vm.sourceBox).toBe('')
  })
  it('切换会话后清除箱号返回位置，已失去权限时不能重新查箱', async () => {
    const vm = await setup()
    vm.handleViewChange('boxes')
    await flushPromises()
    await vm.openBox('BOX-SYNTHETIC')
    store.current.isSessionVerified = false
    await flushPromises()
    expect(vm.sourceBox).toBe('')
    expect(vm.filters.boxNo).toBe('')
    vi.mocked(getArchiveBoxRecords).mockClear()
    vi.mocked(getArchiveBoxGroups).mockClear()
    await vm.openBox('BOX-SYNTHETIC')
    await vm.returnToBoxes()
    expect(getArchiveBoxRecords).not.toHaveBeenCalled()
    expect(getArchiveBoxGroups).not.toHaveBeenCalled()
  })
  it('首屏按 20 条请求，切换到 100 条后重置页码', async () => {
    const vm = await setup()
    expect(getArchiveBoxRecords).toHaveBeenCalledWith(expect.objectContaining({ page: 1, size: 20 }), expect.any(AbortSignal))
    vm.page = 3
    vi.mocked(getArchiveBoxRecords).mockResolvedValueOnce(result(1, 1, 100))
    await vm.changeRecordSize(100)
    expect(getArchiveBoxRecords).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, size: 100 }), expect.any(AbortSignal))
  })
  it('旧页结果不得覆盖新页及序号', async () => {
    const vm = await setup()
    const old = deferred<ReturnType<typeof result>>()
    vi.mocked(getArchiveBoxRecords).mockReturnValueOnce(old.promise).mockResolvedValueOnce(result(3, 3))
    const a = vm.loadRecords()
    const signal = vi.mocked(getArchiveBoxRecords).mock.lastCall?.[1]
    vm.page = 3
    await vm.loadRecords()
    expect(signal?.aborted).toBe(true)
    old.resolve(result(2))
    await a
    expect(vm.records).toEqual([record(3)])
    expect(vm.recordRowOffset).toBe(40)
  })
  it('箱号分组在卸载时中止，迟到异常不进入错误态', async () => {
    const vm = await setup()
    const task = deferred<typeof groups>()
    vi.mocked(getArchiveBoxGroups).mockReturnValueOnce(task.promise)
    vm.handleViewChange('boxes')
    await flushPromises()
    const signal = vi.mocked(getArchiveBoxGroups).mock.lastCall?.[1]
    expect(signal?.aborted).toBe(false)
    wrappers.pop()!.unmount()
    expect(signal?.aborted).toBe(true)
    task.reject(new Error('late'))
    await flushPromises()
    expect(vm.error).toBe('')
  })

  it('旧明细错误不影响当前箱号视图', async () => {
    const vm = await setup()
    const old = deferred<ReturnType<typeof result>>()
    const pending = deferred<typeof groups>()
    vi.mocked(getArchiveBoxRecords).mockReturnValueOnce(old.promise)
    vi.mocked(getArchiveBoxGroups).mockReturnValueOnce(pending.promise)
    const a = vm.loadRecords()
    vm.handleViewChange('boxes')
    old.reject(new Error('synthetic old error'))
    await a
    expect(vm.loading).toBe(true)
    expect(vm.error).toBe('')
    pending.resolve(groups)
    await flushPromises()
    expect(vm.loading).toBe(false)
    expect(vm.error).toBe('')
  })
  it('提交使用详情原值核对并发变更，冲突后保留草稿且新增不携带旧快照', async () => {
    const vm = await setup()
    const original = { boxNo: 'DETAIL', expectedBoxNo: 'NEXT', status: 'MISPLACED' as const, remark: ' original ' }
    vi.mocked(getArchiveBoxRecord).mockResolvedValueOnce({ data: { ...record(1), ...original } })
    await vm.openEdit(record(1))
    vm.form.boxNo = 'REVIEWED'
    vm.form.remark = 'draft'
    vi.mocked(updateArchiveBoxRecord).mockRejectedValueOnce(Object.assign(new Error('conflict'), { code: 409 }))
    await vm.submitForm()
    expect(updateArchiveBoxRecord).toHaveBeenCalledWith(1, expect.objectContaining({
      originalCodes: { bah: 'synthetic-1' },
      originalDetails: original,
      boxNo: 'REVIEWED',
      remark: 'draft',
    }))
    expect(vm.dialogVisible).toBe(true)
    expect(vm.form.remark).toBe('draft')
    expect(success).not.toHaveBeenCalled()
    vm.dialogVisible = false
    vm.openCreate()
    Object.assign(vm.form, { bah: 'synthetic-2', boxNo: 'NEW' })
    await vm.submitForm()
    expect(createArchiveBoxRecord).toHaveBeenCalledTimes(1)
    expect(vi.mocked(createArchiveBoxRecord).mock.calls[0]![0]).not.toHaveProperty('originalDetails')
  })
  it('保存回执指向其他记录时不关闭编辑窗口或报告成功', async () => {
    const vm = await setup()
    await vm.openEdit(record(1))
    vi.mocked(updateArchiveBoxRecord).mockResolvedValueOnce({ data: record(2) })
    await vm.submitForm()
    expect(success).not.toHaveBeenCalled()
    expect(vm.dialogVisible).toBe(true)
    expect(vm.submitting).toBe(false)
  })
  it('统计提示不进入装箱编辑请求', async () => {
    const vm = await setup()
    vi.mocked(getArchiveBoxRecord).mockResolvedValueOnce({ data: { ...record(1), bah: undefined, sjh: '7674' } })
    await vm.openEdit({ ...record(1), bah: '00007674', sjh: '7674', suggestedBah: '00007674' })
    await vm.submitForm()
    expect(updateArchiveBoxRecord).toHaveBeenCalledWith(1, expect.objectContaining({ bah: undefined, sjh: '7674' }))
  })
  it('旧详情迟到和加载失败都不能回填编辑框', async () => {
    const vm = await setup()
    const old = deferred<Awaited<ReturnType<typeof getArchiveBoxRecord>>>()
    vi.mocked(getArchiveBoxRecord).mockReturnValueOnce(old.promise).mockRejectedValueOnce(new Error('synthetic'))
    const task = vm.openEdit(record(1))
    await vm.openEdit(record(2))
    old.resolve({ data: record(1) })
    await task
    expect(vm.dialogVisible).toBe(false)
    await vm.submitForm()
    expect(updateArchiveBoxRecord).not.toHaveBeenCalled()
  })
  it('重复保存只写入一次', async () => {
    const vm = await setup()
    const pending = deferred<Awaited<ReturnType<typeof updateArchiveBoxRecord>>>()
    vi.mocked(updateArchiveBoxRecord).mockReturnValue(pending.promise)
    await vm.openEdit(record(1))
    const a = vm.submitForm()
    const b = vm.submitForm()
    pending.resolve({ data: record(1) })
    await Promise.all([a, b])
    expect(updateArchiveBoxRecord).toHaveBeenCalledTimes(1)
  })
  it('其他标签页已切换账号但本页尚未收到事件时停止删除', async () => {
    const vm = await setup()
    const pending = deferred<void>()
    confirm.mockReturnValueOnce(pending.promise)
    const task = vm.removeRecord(record(1))
    expect(confirm).toHaveBeenCalledOnce()
    store.current.sharedSessionIsCurrent = () => false
    pending.resolve()
    await task
    expect(deleteArchiveBoxRecord).not.toHaveBeenCalled()
  })
  it('会话变化后旧删除确认不得发起删除', async () => {
    const vm = await setup()
    const pending = deferred<void>()
    confirm.mockReturnValueOnce(pending.promise)
    const task = vm.removeRecord(record(1))
    store.current.sessionEpoch++
    pending.resolve()
    await task
    expect(deleteArchiveBoxRecord).not.toHaveBeenCalled()
  })
  it('旧保存响应不关闭新会话编辑弹窗', async () => {
    const vm = await setup()
    const pending = deferred<Awaited<ReturnType<typeof updateArchiveBoxRecord>>>()
    vi.mocked(updateArchiveBoxRecord).mockReturnValueOnce(pending.promise)
    await vm.openEdit(record(1))
    const task = vm.submitForm()
    store.current.sessionEpoch++
    await flushPromises()
    await vm.openEdit(record(2))
    pending.resolve({ data: record(1) })
    await task
    expect(vm.dialogVisible).toBe(true)
    expect(success).not.toHaveBeenCalled()
  })
  it('删除确认期间重复操作只删除一次，取消不写入', async () => {
    const vm = await setup()
    const pending = deferred<void>()
    confirm.mockReturnValueOnce(pending.promise)
    const a = vm.removeRecord(record(1))
    const b = vm.removeRecord(record(1))
    pending.resolve()
    await Promise.all([a, b])
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(deleteArchiveBoxRecord).toHaveBeenCalledTimes(1)
    expect(deleteArchiveBoxRecord).toHaveBeenCalledWith(1, 'a'.repeat(64))
    confirm.mockRejectedValueOnce(new Error('synthetic cancel'))
    await vm.removeRecord(record(1))
    expect(deleteArchiveBoxRecord).toHaveBeenCalledTimes(1)
  })
  it('缺少版本的旧列表不发送删除，重新查询后再确认', async () => {
    const vm = await setup()
    await vm.removeRecord({ ...record(1), editVersion: undefined })
    expect(confirm).not.toHaveBeenCalled()
    expect(deleteArchiveBoxRecord).not.toHaveBeenCalled()
    expect(getArchiveBoxRecords).toHaveBeenCalledTimes(2)
  })
  it('删除冲突后重新查询，不自动替用户确认新版本', async () => {
    const vm = await setup()
    vi.mocked(deleteArchiveBoxRecord).mockRejectedValueOnce({ response: { status: 409 } })
    const original = record(1)
    const pending = deferred<void>()
    confirm.mockReturnValueOnce(pending.promise)
    const removal = vm.removeRecord(original)
    original.editVersion = 'b'.repeat(64)
    pending.resolve()
    await removal
    expect(deleteArchiveBoxRecord).toHaveBeenCalledExactlyOnceWith(1, 'a'.repeat(64))
    expect(getArchiveBoxRecords).toHaveBeenCalledTimes(2)
    expect(success).not.toHaveBeenCalled()
  })
  it('确认期间列表刷新或切换视图，不删除旧对象', async () => {
    const vm = await setup()
    const first = deferred<void>()
    confirm.mockReturnValueOnce(first.promise)
    const a = vm.removeRecord(record(1))
    await vm.loadRecords()
    first.resolve()
    await a
    expect(deleteArchiveBoxRecord).not.toHaveBeenCalled()
    const second = deferred<void>()
    confirm.mockReturnValueOnce(second.promise)
    const b = vm.removeRecord(record(1))
    vm.handleViewChange('boxes')
    vm.handleViewChange('records')
    await flushPromises()
    second.resolve()
    await b
    expect(deleteArchiveBoxRecord).not.toHaveBeenCalled()
  })
  it('编辑权限失效后关闭表单，不能保存或确认旧删除', async () => {
    const vm = await setup()
    await vm.openEdit(record(1))
    store.current.canEdit = false
    await vm.submitForm()
    expect(vm.dialogVisible).toBe(false)
    expect(updateArchiveBoxRecord).not.toHaveBeenCalled()
    vm.openCreate()
    expect(vm.dialogVisible).toBe(false)
    store.current.canEdit = true
    const pending = deferred<void>()
    confirm.mockReturnValueOnce(pending.promise)
    const task = vm.removeRecord(record(1))
    store.current.canEdit = false
    pending.resolve()
    await task
    expect(deleteArchiveBoxRecord).not.toHaveBeenCalled()
  })
  it('写入失败后保留表单可重试，正常保存关闭', async () => {
    const vm = await setup()
    await vm.openEdit(record(1))
    vi.mocked(updateArchiveBoxRecord).mockRejectedValueOnce(new Error('synthetic failure'))
    await vm.submitForm()
    expect(vm.dialogVisible).toBe(true)
    expect(vm.submitting).toBe(false)
    expect(success).not.toHaveBeenCalled()
    await vm.submitForm()
    expect(updateArchiveBoxRecord).toHaveBeenLastCalledWith(1, expect.objectContaining({ bah: 'synthetic-1', boxNo: 'BOX-SYNTHETIC' }))
    expect(vm.dialogVisible).toBe(false)
    expect(success).toHaveBeenCalledTimes(1)
  })
  it('旧摘要及旧列表在会话失效后不恢复，当前摘要失败可重试', async () => {
    const vm = await setup()
    vi.mocked(getArchiveBoxSummary).mockRejectedValueOnce(new Error('synthetic summary failure'))
    await vm.loadSummary()
    expect(vm.summary).toBeUndefined()
    expect(vm.summaryError).toBe('synthetic summary failure')
    await vm.loadSummary()
    expect(getArchiveBoxRecords).toHaveBeenCalledTimes(1)
    expect(getArchiveBoxGroups).not.toHaveBeenCalled()
    expect(vm.summaryError).toBe('')
    expect(vm.summary?.totalRecords).toBe(1)
    const a = deferred<Awaited<ReturnType<typeof getArchiveBoxSummary>>>()
    const b = deferred<ReturnType<typeof result>>()
    vi.mocked(getArchiveBoxSummary).mockReturnValueOnce(a.promise)
    vi.mocked(getArchiveBoxRecords).mockReturnValueOnce(b.promise)
    const tasks = [vm.loadSummary(), vm.loadRecords()]
    store.current.sessionEpoch++
    store.current.isSessionVerified = false
    expect(vi.mocked(getArchiveBoxSummary).mock.lastCall?.[0]?.aborted).toBe(true)
    a.resolve({ data: { totalRecords: 9, totalBoxes: 9, missingCount: 9, abnormalCount: 9 } })
    b.resolve(result(9))
    await Promise.all(tasks)
    expect(vm.summary).toBeUndefined()
    expect(vm.records).toEqual([])
    expect(vm.loading).toBe(false)
  })
})
