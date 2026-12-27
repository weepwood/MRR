import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import Page from './index.vue'

const { store, confirm, list, listJobs, act, inspectBatch, preview, rollback } = vi.hoisted(() => ({
  store: { current: { allowed: true, readClassification: true, sessionEpoch: 1 } },
  confirm: vi.fn(),
  list: vi.fn(),
  listJobs: vi.fn(),
  act: vi.fn(),
  inspectBatch: vi.fn(),
  preview: vi.fn(),
  rollback: vi.fn(),
}))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('@/utils/session', () => ({ hasPermission: (key: string) => store.current.allowed && (key !== 'classification:read' || store.current.readClassification) }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm } }))
vi.mock('@/api/modules/ocr-batches', () => ({ previewOcrBatch: inspectBatch, listOcrBatches: list, listOcrBatchJobs: listJobs, actOnOcrBatch: act, previewOcrRollback: preview, rollbackOcrBatchPage: rollback }))
vi.mock('@/features/archive/ocr/ClassificationReview.vue', () => ({ default: {} }))
vi.mock('@/composables/useTableActionLayout', () => ({ useTableActionLayout: () => ({ maxInlineActions: 1, actionColumnWidth: 120 }) }))
vi.mock('element-plus', async original => ({ ...await original<typeof import('element-plus')>(), ElMessage: { error: vi.fn() } }))
const wrappers: ReturnType<typeof shallowMount>[] = []
interface State {
  children: (id: string, move?: 'next' | 'previous') => Promise<void>
  selectedJob: string
  batchEnd: boolean
  batchCursors: string[]
  jobEnd: boolean
  previousPage: () => Promise<void>
  batchActions: (row: typeof running) => { key: string, visible?: boolean }[]
  childJobs: string[]
  inspect: () => Promise<void>
  validPreview: boolean
  autoAvailable: boolean
  form: { upperId: number, autoApply: boolean, idempotencyKey: string }
  nextPage: () => Promise<void>
  reload: () => Promise<void>
  action: (id: string, value: string) => Promise<void>
  batches: { id: string, status: string }[]
  loading: boolean
  loadError: string
  inspectRollback: (id: string) => Promise<void>
  skipRollbackPage: () => Promise<void>
  rollbackPage: () => Promise<void>
  rollbackRows: { auditId: number }[]
  rollbackAfter: number
  rollbackMessage: string
}
const running = { id: 'a', status: 'RUNNING' }
async function setup() {
  const wrapper = shallowMount(Page, { global: {
    directives: { loading: () => {} },
    stubs: Object.fromEntries('FaIcon ElButton ElAlert ElTable ElTableColumn ElCheckbox ElInputNumber ElForm ElFormItem ElSelect ElOption'.split(' ').map(name => [name, true])),
  } })
  wrappers.push(wrapper)
  await flushPromises()
  expect(list).toHaveBeenCalledOnce()
  return { wrapper, vm: wrapper.vm as unknown as State }
}
beforeEach(() => {
  vi.resetAllMocks()
  store.current = reactive({ allowed: true, readClassification: true, sessionEpoch: 1 })
  list.mockResolvedValue({ data: [{ ...running }] })
  preview.mockResolvedValue({ data: [{ auditId: 8, scanId: 901, newType: 5, typeVersion: 3, eligible: true }] })
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()) })
it('翻页优先，迟到失败不能覆盖新页或解除新页忙态', async () => {
  const { vm } = await setup()
  let reject!: () => void
  let release!: () => void
  list.mockReturnValueOnce(new Promise((_, no) => { reject = () => no(new Error('old')) }))
    .mockReturnValueOnce(new Promise((yes) => { release = () => yes({ data: [{ id: 'b', status: 'PAUSED' }] }) }))
  const old = vm.reload()
  const current = vm.nextPage()
  expect(list).toHaveBeenLastCalledWith('a')
  reject()
  await old
  expect(vm.loading).toBe(true)
  expect(vm.loadError).toBe('')
  release()
  await current
  expect(vm.batches[0].id).toBe('b')
})
it.each(['unmount', 'session', 'permission', 'state'])('取消前重新验证 %s', async (change) => {
  const { vm, wrapper } = await setup()
  let release!: () => void
  confirm.mockReturnValueOnce(new Promise<void>((resolve) => { release = resolve }))
  const task = vm.action('a', 'cancel')
  expect(confirm).toHaveBeenCalledOnce()
  if (change === 'unmount') { wrapper.unmount() }
  if (change === 'session') { store.current.sessionEpoch++ }
  if (change === 'permission') { store.current.allowed = false; store.current.allowed = true }
  if (change === 'state') { vm.batches[0].status = 'COMPLETED' }
  release()
  await task
  expect(act).not.toHaveBeenCalled()
})
it('整页后的空响应保留批次和审核选择，轮询仍以原页游标刷新', async () => {
  const page = Array.from({ length: 20 }, (_, i) => ({ id: `batch-${i + 1}`, status: 'SUCCESS' }))
  list.mockResolvedValueOnce({ data: page })
  const { vm } = await setup()
  listJobs.mockResolvedValueOnce({ data: ['job-1', 'job-2'] })
  await vm.children('batch-1')
  vm.selectedJob = 'job-2'
  list.mockResolvedValueOnce({ data: [] })
  await vm.nextPage()
  expect(list).toHaveBeenLastCalledWith('batch-20')
  expect(vm.batches).toEqual(page)
  expect(vm.batchEnd).toBe(true)
  expect(vm.selectedJob).toBe('job-2')
  list.mockResolvedValueOnce({ data: page })
  await vm.reload()
  expect(list).toHaveBeenLastCalledWith('')
  expect(vm.batchEnd).toBe(true)
  store.current.sessionEpoch++
  await flushPromises()
  expect(vm.selectedJob).toBe('')
  expect(vm.batchCursors).toEqual([])
})

it('翻页失败保留原页，成功后收起旧批次的明细，上一页按历史游标返回', async () => {
  const { vm } = await setup()
  listJobs.mockResolvedValueOnce({ data: ['job-a'] })
  await vm.children('a')
  list.mockRejectedValueOnce(new Error('offline'))
  await vm.nextPage()
  expect(vm.loadError).toContain('批次读取失败')
  expect(vm.selectedJob).toBe('job-a')
  expect(vm.batches[0].id).toBe('a')
  list.mockResolvedValueOnce({ data: [{ id: 'b', status: 'SUCCESS' }] })
  await vm.nextPage()
  expect(list).toHaveBeenLastCalledWith('a')
  expect(vm.selectedJob).toBe('')
  expect(vm.childJobs).toEqual([])
  expect(vm.batchCursors).toEqual(['a'])
  await vm.previousPage()
  expect(list).toHaveBeenLastCalledWith('')
  expect(vm.batches[0].id).toBe('a')
  expect(vm.batchCursors).toEqual([])
})

it('病案任务的空尾页保留所选项，切换批次时重新判断末页', async () => {
  list.mockResolvedValueOnce({ data: [running, { ...running, id: 'b' }] })
  const { vm } = await setup()
  const jobs = Array.from({ length: 50 }, (_, i) => `job-${i + 1}`)
  listJobs.mockResolvedValueOnce({ data: jobs }).mockResolvedValueOnce({ data: [] })
  await vm.children('a')
  vm.selectedJob = 'job-16'
  await vm.children('a', 'next')
  expect(listJobs).toHaveBeenLastCalledWith('a', 'job-50')
  expect(vm.selectedJob).toBe('job-16')
  expect(vm.childJobs).toEqual(jobs)
  expect(vm.jobEnd).toBe(true)
  listJobs.mockResolvedValueOnce({ data: [] })
  await vm.children('b')
  expect(listJobs).toHaveBeenLastCalledWith('b', '')
  expect(vm.selectedJob).toBe('')
  expect(vm.childJobs).toEqual([])
})

it('子任务下一页失败不推进游标，返回上一页后按原批次加载', async () => {
  const { vm } = await setup()
  const jobs = Array.from({ length: 50 }, (_, i) => `job-${i + 1}`)
  listJobs.mockResolvedValueOnce({ data: jobs }).mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce({ data: ['job-51'] }).mockResolvedValueOnce({ data: jobs })
  await vm.children('a')
  await vm.children('a', 'next')
  expect(vm.selectedJob).toBe('job-1')
  await vm.children('a', 'next')
  expect(vm.selectedJob).toBe('job-51')
  await vm.children('a', 'previous')
  expect(listJobs.mock.calls).toEqual([['a', ''], ['a', 'job-50'], ['a', 'job-50'], ['a', '']])
  expect(vm.selectedJob).toBe('job-1')
})

it('有效取消只发一次', async () => {
  const { vm } = await setup()
  await Promise.all([vm.action('a', 'cancel'), vm.action('a', 'cancel')])
  expect(confirm).toHaveBeenCalledOnce()
  expect(act).toHaveBeenCalledExactlyOnceWith('a', 'cancel')
})
it('跳页读取失败后不将旧行配给新游标', async () => {
  const { vm } = await setup()
  await vm.inspectRollback('a')
  preview.mockRejectedValueOnce(new Error('read failed'))
  await vm.skipRollbackPage()
  expect(vm.rollbackAfter).toBe(0)
  expect(vm.rollbackRows[0].auditId).toBe(8)
})
it('撤销成功但新预览失败不能沿用旧行继续写入', async () => {
  const { vm } = await setup()
  await vm.inspectRollback('a')
  rollback.mockResolvedValueOnce({ data: { reverted: 1, skipped: 0, nextAfterAuditId: 8 } })
  preview.mockRejectedValueOnce(new Error('read failed'))
  await vm.rollbackPage()
  expect(vm.rollbackRows).toEqual([])
  await vm.rollbackPage()
  expect(rollback).toHaveBeenCalledOnce()
})
it('轮询不能打断手动翻页，旧成功不改写新页', async () => {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
  try {
    const { vm } = await setup()
    let releaseOld!: () => void
    let releaseNew!: () => void
    list.mockReturnValueOnce(new Promise((yes) => { releaseOld = () => yes({ data: [{ id: 'stale' }] }) }))
      .mockReturnValueOnce(new Promise((yes) => { releaseNew = () => yes({ data: [{ id: 'next' }] }) }))
    await vi.advanceTimersByTimeAsync(3000)
    expect(list).toHaveBeenCalledTimes(2)
    const pending = vm.nextPage()
    expect(list).toHaveBeenCalledTimes(3)
    await vi.advanceTimersByTimeAsync(3000)
    expect(list).toHaveBeenCalledTimes(3)
    releaseNew()
    await pending
    releaseOld()
    await flushPromises()
    expect(vm.batches[0].id).toBe('next')
  }
  finally { vi.useRealTimers() }
})

it('回退提交绑定展示的整页，不能只提交游标或只传可回退行', async () => {
  const { vm } = await setup()
  const rows = [
    { auditId: 4, scanId: 901, newType: 5, typeVersion: 3, eligible: false },
    { auditId: 7, scanId: 902, newType: 8, typeVersion: 2, eligible: true },
  ]
  preview.mockResolvedValueOnce({ data: rows })
  await vm.inspectRollback('a')
  rollback.mockRejectedValueOnce(new Error('stale preview'))
  await vm.rollbackPage()
  expect(rollback).toHaveBeenCalledExactlyOnceWith('a', 0, rows)
  expect(vm.rollbackRows).toEqual([])
})

it('复验失败时撤销旧预览，保留幂等键，缺少凭据时不能自动分类', async () => {
  const { vm } = await setup()
  const data = { upperId: 10, truncated: false, readiness: 'READY', autoAvailable: true, autoTypes: [3], policyChecksum: 'a'.repeat(64), eligibleInLimit: 1 }
  inspectBatch.mockResolvedValue({ data })
  await vm.inspect()
  expect(vm.autoAvailable).toBe(true)
  vm.form.autoApply = true
  await flushPromises()
  await vm.inspect()
  expect(vm.validPreview).toBeTruthy()
  const key = vm.form.idempotencyKey
  inspectBatch.mockRejectedValueOnce(new Error('failed'))
  await vm.inspect()
  expect(vm.validPreview).toBeFalsy()
  expect(vm.form.idempotencyKey).toBe(key)
  for (const invalid of [{ autoTypes: [] }, { autoTypes: [16] }, { policyChecksum: '' }, { autoAvailable: false }]) {
    inspectBatch.mockResolvedValueOnce({ data: { ...data, ...invalid } })
    await vm.inspect()
    expect(vm.validPreview).toBeFalsy()
    expect(vm.autoAvailable).toBe(false)
  }
})

it('轮询被拒立即清除批次和回退预览，旧确认不能提交', async () => {
  const { vm } = await setup()
  await vm.inspectRollback('a')
  expect(vm.rollbackRows).toHaveLength(1)
  let release!: () => void
  confirm.mockReturnValueOnce(new Promise<void>((done) => { release = done }))
  const pending = vm.action('a', 'cancel')
  list.mockRejectedValueOnce({ response: { status: 403 } })
  await vm.reload()
  release()
  await pending
  expect(vm.batches).toEqual([])
  expect(vm.rollbackRows).toEqual([])
  expect(vm.loadError).toContain('权限')
  expect(act).not.toHaveBeenCalled()
  await vm.reload()
  expect(vm.batches).toHaveLength(1)
})

it('操作被拒清空已有批次，普通网络失败保留快照', async () => {
  const { vm } = await setup()
  list.mockRejectedValueOnce(new Error('offline'))
  await vm.reload()
  expect(vm.batches).toHaveLength(1)
  await vm.reload()
  act.mockRejectedValueOnce({ code: 401 })
  await vm.action('a', 'pause')
  expect(vm.batches).toEqual([])
  expect(vm.loadError).toContain('权限')
})

it('旧会话未结束的预览不阻塞新会话，也不释放新请求的忙态', async () => {
  const { vm } = await setup()
  let oldDone!: () => void
  let newDone!: () => void
  inspectBatch.mockReturnValueOnce(new Promise((done) => { oldDone = () => done({ data: null }) }))
    .mockReturnValueOnce(new Promise((done) => { newDone = () => done({ data: null }) }))
  const old = vm.inspect()
  store.current.sessionEpoch++
  const fresh = vm.inspect()
  oldDone()
  await old
  expect(inspectBatch).toHaveBeenCalledTimes(2)
  await vm.inspect()
  expect(inspectBatch).toHaveBeenCalledTimes(2)
  newDone()
  await fresh
})

it('仅持批次操作权限时不提供分类审核入口，也不读取子任务', async () => {
  store.current.readClassification = false
  const { vm } = await setup()
  expect(vm.batchActions(running).find(item => item.key === 'children')?.visible).toBe(false)
  await vm.children('a')
  expect(listJobs).not.toHaveBeenCalled()
})

it('分类权限撤销后迟到的子任务不能恢复明细', async () => {
  const { vm } = await setup()
  let finish!: (value: unknown) => void
  listJobs.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
  const pending = vm.children('a')
  store.current.readClassification = false
  finish({ data: ['synthetic-job'] })
  await pending
  expect(vm.childJobs).toEqual([])
})

it.each([[0, 1], [11, 1], [10, -1], [10, 1.5], [10, 11]])('预览上界 %i 或候选页数 %i 与请求范围不符时禁止提交', async (upperId, eligibleInLimit) => {
  const { vm } = await setup()
  vm.form.upperId = 10
  inspectBatch.mockResolvedValue({ data: { upperId, eligibleInLimit, truncated: false, readiness: 'READY', autoAvailable: false } })
  await vm.inspect()
  expect(vm.validPreview).toBeFalsy()
})

it.each([
  { reverted: 1, skipped: 0, nextAfterAuditId: 9 },
  { reverted: 1, skipped: 1, nextAfterAuditId: 8 },
  { reverted: 2, skipped: -1, nextAfterAuditId: 8 },
])('回退回执异常时保留核对提示并停止翻页 %j', async (data) => {
  const { vm } = await setup()
  await vm.inspectRollback('a')
  rollback.mockResolvedValueOnce({ data })
  await vm.rollbackPage()
  expect(vm.rollbackMessage).toContain('不要直接重试')
  expect(preview).toHaveBeenCalledOnce()
  expect(vm.rollbackRows).toEqual([])
})

it('拒绝重复审计号的回退预览', async () => {
  const { vm } = await setup()
  const row = { auditId: 7, scanId: 902, newType: 8, typeVersion: 2, eligible: true }
  preview.mockResolvedValueOnce({ data: [row, row] })
  await vm.inspectRollback('a')
  expect(vm.rollbackRows).toEqual([])
  await vm.rollbackPage()
  expect(rollback).not.toHaveBeenCalled()
})

it('回退成功后拒绝未越过原游标的下一页', async () => {
  const { vm } = await setup()
  await vm.inspectRollback('a')
  rollback.mockResolvedValueOnce({ data: { reverted: 1, skipped: 0, nextAfterAuditId: 8 } })
  await vm.rollbackPage()
  expect(vm.rollbackMessage).toContain('已回退 1 页')
  expect(vm.rollbackRows).toEqual([])
  await vm.rollbackPage()
  expect(rollback).toHaveBeenCalledOnce()
})

it.each([false, true])('迟到的批次拒绝仅清理原会话，切换账号 %s', async (changed) => {
  const { vm } = await setup()
  await vm.inspectRollback('a')
  let reject!: () => void
  const denied = Object.assign(new Error('拒绝访问'), { response: { status: 403 } })
  list.mockReturnValueOnce(new Promise((_, no) => { reject = () => no(denied) }))
  const old = vm.reload()
  list.mockResolvedValueOnce({ data: [{ id: 'b', status: 'PAUSED' }] })
  if (changed) {
    store.current.sessionEpoch++
    await flushPromises()
  }
  else { await vm.nextPage() }
  expect(vm.batches[0].id).toBe('b')
  reject()
  await old
  expect(vm.batches.map(row => row.id)).toEqual(changed ? ['b'] : [])
  expect(vm.rollbackRows).toEqual([])
  expect(Boolean(vm.loadError)).toBe(!changed)
})
