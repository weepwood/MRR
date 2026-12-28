import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import Panel from './components/DatasetImportPanel.vue'

const { store, confirm, upload, success } = vi.hoisted(() => ({
  store: { current: { allowed: true, sessionEpoch: 1 } },
  confirm: vi.fn(),
  upload: vi.fn(),
  success: vi.fn(),
}))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => store.current.allowed }) }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm } }))
vi.mock('@/api/modules/data-exchange', () => ({ importDataExchangeFile: upload, downloadDataExchangeTemplate: vi.fn() }))
vi.mock('element-plus', async original => ({ ...await original<typeof import('element-plus')>(), ElMessage: { success, warning: vi.fn() } }))
const wrappers: ReturnType<typeof shallowMount>[] = []
interface State {
  selectedFile: File
  validateFile: () => Promise<void>
  commitImport: () => Promise<void>
  canCommit: boolean
  fileIssue: string
}
const valid = { dataset: 'MR_PATIENT', dryRun: true, canImport: true, errorRows: 0, validRows: 1, insertedRows: 0, updatedRows: 0, duplicateRows: 0, errors: [] }
function setup() {
  const wrapper = shallowMount(Panel, {
    props: { dataset: 'patients', active: true, title: '患者', fields: [], description: '', maxFileSize: '1 MB' },
    global: { stubs: { ElButton: true, ElIcon: true, ElUpload: true, ElTable: true, ElTableColumn: true, ElAlert: true, ElTag: true } },
  })
  wrappers.push(wrapper)
  const vm = wrapper.vm as unknown as State
  vm.selectedFile = new File(['a'], 'synthetic.csv')
  return { wrapper, vm }
}
beforeEach(() => {
  vi.resetAllMocks()
  store.current = reactive({ allowed: true, sessionEpoch: 1 })
  upload.mockImplementation(async (_dataset, _file, dryRun) => ({ data: { ...valid, dryRun } }))
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()) })
it.each(['unmount', 'tab', 'permission', 'session', 'file'])('确认后拦截失效上下文 %s', async (change) => {
  const { wrapper, vm } = setup()
  await vm.validateFile()
  let release!: () => void
  confirm.mockReturnValueOnce(new Promise<void>((resolve) => { release = resolve }))
  const pending = vm.commitImport()
  expect(confirm).toHaveBeenCalledOnce()
  if (change === 'unmount') { wrapper.unmount() }
  if (change === 'tab') { await wrapper.setProps({ active: false }); await wrapper.setProps({ active: true }) }
  if (change === 'permission') { store.current.allowed = false; store.current.allowed = true }
  if (change === 'session') { store.current.sessionEpoch++ }
  if (change === 'file') { vm.selectedFile = new File(['b'], 'synthetic.csv') }
  release()
  await pending
  expect(upload).toHaveBeenCalledTimes(1)
})
it('确认互斥，只写入已校验的原文件一次', async () => {
  const { vm, wrapper } = setup()
  await vm.validateFile()
  const file = vm.selectedFile
  await Promise.all([vm.commitImport(), vm.commitImport()])
  expect(confirm).toHaveBeenCalledOnce()
  expect(confirm.mock.calls[0][0]).toContain('有效唯一行 1 条')
  expect(confirm.mock.calls[0][0]).not.toContain('预计新增')
  expect(upload).toHaveBeenCalledTimes(2)
  expect(upload.mock.calls[1][1]).toBe(file)
  expect(upload.mock.calls[1][2]).toBe(false)
  expect(wrapper.emitted('imported')).toHaveLength(1)
  expect(vm.canCommit).toBe(false)
})
it('重新校验断网不能沿用上次通过结果', async () => {
  const failure = new Error('offline')
  const { vm, wrapper } = setup()
  await vm.validateFile()
  expect(vm.canCommit).toBe(true)
  upload.mockRejectedValueOnce(failure)
  const check = vm.validateFile()
  expect(vm.canCommit).toBe(false)
  await expect(check).rejects.toBe(failure)
  expect(vm.canCommit).toBe(false)
  await vm.commitImport()
  expect(confirm).not.toHaveBeenCalled()
  expect(upload.mock.calls.map(call => call[2])).toEqual([true, true])
  expect(wrapper.emitted('imported')).toBeUndefined()
})
const problem = '第 2 行第 1 列长数字可能已丢失精度，请核对原始资料并重新录为文本'
function rejectedFile() {
  return Object.assign(new Error(problem), { code: 400, name: 'BusinessRequestError' })
}

it.each(['校验', '正式导入'])('%s被文件级错误拒绝时保留修正提示，旧校验不可再用', async (step) => {
  const { vm, wrapper } = setup()
  await vm.validateFile()
  expect(vm.canCommit).toBe(true)
  upload.mockRejectedValueOnce(rejectedFile())
  await (step === '校验' ? vm.validateFile() : vm.commitImport())
  expect(vm.fileIssue).toBe(problem)
  expect(vm.canCommit).toBe(false)
  await vm.commitImport()
  expect(confirm).toHaveBeenCalledTimes(step === '校验' ? 0 : 1)
  expect(upload.mock.calls.map(call => call[2])).toEqual([true, step === '校验'])
  expect(wrapper.emitted('imported')).toBeUndefined()
  await vm.validateFile()
  expect(vm.fileIssue).toBe('')
  expect(vm.canCommit).toBe(true)
})

it.each(['file', 'tab', 'permission', 'session'])('%s 变化清除文件提示，迟到的拒绝不能重新显示', async (change) => {
  const { vm, wrapper } = setup()
  const invalidate = async () => {
    if (change === 'file') { vm.selectedFile = new File(['b'], 'new.csv') }
    if (change === 'tab') { await wrapper.setProps({ active: false }); await wrapper.setProps({ active: true }) }
    if (change === 'permission') { store.current.allowed = false; store.current.allowed = true }
    if (change === 'session') { store.current.sessionEpoch++ }
  }
  upload.mockRejectedValueOnce(rejectedFile())
  await vm.validateFile()
  expect(vm.fileIssue).toBe(problem)
  await invalidate()
  expect(vm.fileIssue).toBe('')
  vm.selectedFile = new File(['c'], 'synthetic.csv')
  const late = Promise.withResolvers<never>()
  upload.mockReturnValueOnce(late.promise)
  const request = vm.validateFile()
  await invalidate()
  late.reject(rejectedFile())
  await request
  expect(vm.fileIssue).toBe('')
  expect(vm.canCommit).toBe(false)
  expect(upload).toHaveBeenCalledTimes(2)
  expect(success).not.toHaveBeenCalled()
})

it('切页后迟到的校验不能放行或提示', async () => {
  const { wrapper, vm } = setup()
  let release!: () => void
  upload.mockReturnValueOnce(new Promise((resolve) => { release = () => resolve({ data: valid }) }))
  const request = vm.validateFile()
  await wrapper.setProps({ active: false })
  release()
  await request
  await flushPromises()
  expect(vm.canCommit).toBe(false)
  expect(success).not.toHaveBeenCalled()
})
it('跨数据集回执不能作为当前校验凭证', async () => {
  const { vm } = setup()
  upload.mockResolvedValueOnce({ data: { ...valid, dataset: 'MR_SCAN' } })
  await vm.validateFile()
  await vm.commitImport()
  expect(vm.canCommit).toBe(false)
  expect(confirm).not.toHaveBeenCalled()
})
it('统计匹配包含未变化行，不宣称等量写入', async () => {
  const { wrapper, vm } = setup()
  await wrapper.setProps({ dataset: 'statistics' })
  upload.mockImplementation(async (_dataset, _file, dryRun) => ({ data: { ...valid, dataset: 'MR_STATISTICS', updatedRows: 1, dryRun } }))
  await vm.validateFile()
  await vm.commitImport()
  expect(confirm.mock.calls[0][0]).toContain('匹配已有（含未变化） 1 条')
  expect(success).toHaveBeenLastCalledWith(expect.stringContaining('匹配已有（含未变化） 1 条'))
})
it('统计校验、确认及完成分别使用对应回执的匹配数和变化数', async () => {
  const { wrapper, vm } = setup()
  await wrapper.setProps({ dataset: 'statistics' })
  upload.mockImplementation(async (_dataset, _file, dryRun) => ({
    data: { ...valid, dataset: 'MR_STATISTICS', updatedRows: 1, matchedRows: 1, changedRows: dryRun ? 1 : 0, dryRun },
  }))
  await vm.validateFile()
  await vm.commitImport()
  expect(confirm.mock.calls[0][0]).toContain('匹配已有 1 条，其中预计变化 1 条')
  expect(success).toHaveBeenLastCalledWith(expect.stringContaining('匹配已有 1 条，其中实际变化 0 条'))
})
it('正式导入回执不明，原校验不得复用', async () => {
  const { vm, wrapper } = setup()
  await vm.validateFile()
  const failure = new Error('lost response')
  upload.mockRejectedValueOnce(failure)
  await expect(vm.commitImport()).rejects.toBe(failure)
  expect(vm.canCommit).toBe(false)
  await vm.commitImport()
  expect(upload).toHaveBeenCalledTimes(2)
  expect(wrapper.emitted('imported')).toBeUndefined()
})
