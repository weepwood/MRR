import type { PatientMultiRecordGroup, PatientRecord } from '@/api/modules/patients'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, reactive, watch } from 'vue'
import { getMissingIdCardPatients, getPatientAnalyticsSummary, getPatientMultiRecordGroups } from '@/api/modules/patients'
import AppError from '@/components/AppError/index.vue'
import Panel from './PatientAnalyticsPanel.vue'

const { store } = vi.hoisted(() => ({ store: { current: undefined as unknown as { sessionEpoch: number, isSessionVerified: boolean } } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => store.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => store.current.isSessionVerified }) }))
vi.mock('@/api/modules/patients', () => ({ getPatientAnalyticsSummary: vi.fn(), getMissingIdCardPatients: vi.fn(), getPatientMultiRecordGroups: vi.fn() }))
function deferred<T>() {
  let resolve!: (v: T) => void
  let reject!: (e: Error) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const summary = (n: number) => ({ data: { year: 2026, totalRecords: n, totalArchives: n, yearArchives: n, missingIdCardRecords: n, confirmedMultiRecordGroups: 0, suspectedMultiRecordGroups: 0, dateCounts: [], departmentCounts: [] } })
const missing = (id: number, page = 1) => ({ data: { list: [{ id }], total: 100, page, size: 10 } })
const multi = (name: string) => ({ data: { list: [{ matchType: 'IDCARD' as const, confidence: 'HIGH' as const, patientName: name, recordCount: 2, archiveCount: 2, archiveNumbers: [] }], total: 1, page: 1, size: 10 } })
interface State {
  summary?: { totalRecords: number }
  summaryLoading: boolean
  summaryError: string
  multiError: string
  missingRecords: PatientRecord[]
  missingLoading: boolean
  missingError: string
  missingRowOffset: number
  multiGroups: PatientMultiRecordGroup[]
  includeSuspected: boolean
  replacingGroups: boolean
  loadSummary: () => Promise<void>
  loadMissingRecords: () => Promise<void>
  loadMultiGroups: () => Promise<void>
  handleMissingPageChange: (p: number) => void
}
const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup() {
  const wrapper = shallowMount(Panel, { props: { heading: { title: '患者管理', description: '' } }, global: { directives: { loading: () => {} }, stubs: { 'el-alert': true, 'el-tabs': true, 'el-tab-pane': true, 'el-table': true, 'el-table-column': true, 'el-pagination': true, 'el-switch': true, 'el-tag': true, 'router-link': true, 'MrrPageHeader': { template: '<header><slot name="badge" /></header>' }, 'MrrSummaryDialog': { template: '<div><slot /></div>' }, 'MrrMetricCard': { template: '<article class="test-metric" />' } } } })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper.vm as unknown as State
}
beforeEach(() => {
  store.current = reactive({ sessionEpoch: 1, isSessionVerified: true })
  vi.mocked(getPatientAnalyticsSummary).mockReset().mockResolvedValue(summary(1))
  vi.mocked(getMissingIdCardPatients).mockReset().mockResolvedValue(missing(1))
  vi.mocked(getPatientMultiRecordGroups).mockReset().mockResolvedValue(multi('current'))
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()) })

describe('患者统计请求归属', () => {
  it('分组和缺失列表分别持有请求，卸载时同时终止', async () => {
    const vm = await setup()
    const a = deferred<ReturnType<typeof missing>>()
    const b = deferred<ReturnType<typeof multi>>()
    vi.mocked(getMissingIdCardPatients).mockReturnValueOnce(a.promise)
    vi.mocked(getPatientMultiRecordGroups).mockReturnValueOnce(b.promise)
    const requests = [vm.loadMissingRecords(), vm.loadMultiGroups()]
    const left = vi.mocked(getMissingIdCardPatients).mock.lastCall?.[1]
    const right = vi.mocked(getPatientMultiRecordGroups).mock.lastCall?.[1]
    expect(left?.aborted).toBe(false)
    expect(right?.aborted).toBe(false)
    expect(left).not.toBe(right)
    wrappers.pop()!.unmount()
    expect(left?.aborted).toBe(true)
    expect(right?.aborted).toBe(true)
    a.resolve(missing(9))
    b.resolve(multi('late'))
    await Promise.all(requests)
    expect(vm.missingRecords).toEqual([])
    expect(vm.multiGroups).toEqual([])
  })

  it('默认只取摘要，切换和刷新仅查询可见明细', async () => {
    await setup()
    const panel = wrappers.at(-1)!
    expect(getMissingIdCardPatients).not.toHaveBeenCalled()
    expect(getPatientMultiRecordGroups).not.toHaveBeenCalled()
    expect(panel.emitted('update:labels')?.at(-1)?.[0]).toEqual({
      missing: '身份证为空记录（1）',
      multi: '多病案号分组（0）',
    })
    await panel.setProps({ activeTab: 'multi' })
    await flushPromises()
    expect(getPatientMultiRecordGroups).toHaveBeenCalledTimes(1)
    expect(getMissingIdCardPatients).not.toHaveBeenCalled()
    await panel.setProps({ activeTab: 'missing', refreshKey: 1 })
    await flushPromises()
    expect(getMissingIdCardPatients).toHaveBeenCalledTimes(1)
    expect(getPatientMultiRecordGroups).toHaveBeenCalledTimes(1)
    expect(getPatientAnalyticsSummary).toHaveBeenCalledTimes(2)
  })

  it('摘要显示历史病案号计数，不冒充已确认的住院份数', async () => {
    await setup()
    const cards = wrappers.at(-1)!.findAll('.test-metric')
    expect(cards).toHaveLength(6)
    expect(cards[1]!.attributes('label')).toBe('历史不同病案号')
    expect(cards[2]!.attributes('label')).toContain('不同病案号')
    expect(cards[2]!.attributes('note')).toContain('非住院份数')
    expect(cards[2]!.attributes('note')).toContain('优先入院日期')
    expect(cards[3]!.attributes('label')).toBe('身份证号为空')
    expect(cards[4]!.attributes('label')).toBe('同证件多病案号组')
    expect(cards[5]!.attributes('label')).toBe('仅姓名相同的疑似组')
  })
  it('只凭BAH的统计列表不能将高位或无效编号作为精确档案入口', async () => {
    const vm = await setup() as State & { canOpenArchiveByBah: (bah: unknown) => boolean }
    for (const bah of ['9999999', '00000123']) {
      expect(vm.canOpenArchiveByBah(bah)).toBe(true)
    }
    for (const bah of ['10000000', '00010000000', '10000001', 'ABC', '0', '', null]) {
      expect(vm.canOpenArchiveByBah(bah)).toBe(false)
    }
  })
  it('摘要失败可单独重试，不重复加载可见明细', async () => {
    const vm = await setup()
    const panel = wrappers.at(-1)!
    await panel.setProps({ activeTab: 'missing' })
    await flushPromises()
    expect(getMissingIdCardPatients).toHaveBeenCalledTimes(1)
    vi.mocked(getPatientAnalyticsSummary).mockRejectedValueOnce(new Error('synthetic failure'))
    await vm.loadSummary()
    const retry = panel.getComponent(AppError)
    expect(retry.props('message')).toBe('synthetic failure')
    retry.vm.$emit('retry')
    await flushPromises()
    expect(vm.summary?.totalRecords).toBe(1)
    expect(panel.findComponent(AppError).exists()).toBe(false)
    expect(getMissingIdCardPatients).toHaveBeenCalledTimes(1)
    expect(getPatientMultiRecordGroups).not.toHaveBeenCalled()
  })
  it('概况和两组结果都将空回包视为读取失败，独立重试后能识别有效零值', async () => {
    vi.mocked(getPatientAnalyticsSummary).mockResolvedValueOnce({ data: null } as unknown as ReturnType<typeof summary>).mockResolvedValueOnce(summary(0))
    vi.mocked(getMissingIdCardPatients).mockResolvedValueOnce({ data: null } as unknown as ReturnType<typeof missing>)
    vi.mocked(getPatientMultiRecordGroups).mockResolvedValueOnce({ data: { ...multi('ignored').data, total: -1 } })
    const vm = await setup()
    const panel = wrappers.at(-1)!
    expect(vm.summaryError).toContain('未取得有效患者概况')
    expect(panel.findAll('.test-metric')).toHaveLength(0)
    await panel.setProps({ activeTab: 'missing' })
    await flushPromises()
    expect(vm.missingError).toContain('未取得有效')
    expect(panel.emitted('update:labels')?.at(-1)?.[0]).toMatchObject({ missing: '身份证为空记录（—）' })
    await vm.loadSummary()
    expect(vm.summary?.totalRecords).toBe(0)
    expect(getMissingIdCardPatients).toHaveBeenCalledOnce()
    await panel.setProps({ activeTab: 'multi' })
    await flushPromises()
    expect(vm.multiError).toContain('未取得有效')
    expect(panel.emitted('update:labels')?.at(-1)?.[0]).toMatchObject({ multi: '多病案号分组（—）' })
    await vm.loadMultiGroups()
    expect(vm.multiGroups[0]?.patientName).toBe('current')
    expect(vm.multiError).toBe('')
    expect(getPatientAnalyticsSummary).toHaveBeenCalledTimes(2)
  })
  it('摘要迟到结果不覆盖新刷新', async () => {
    const vm = await setup()
    const old = deferred<ReturnType<typeof summary>>()
    vi.mocked(getPatientAnalyticsSummary).mockReturnValueOnce(old.promise).mockResolvedValueOnce(summary(3))
    const a = vm.loadSummary()
    await vm.loadSummary()
    expect(vi.mocked(getPatientAnalyticsSummary).mock.calls[1][1]?.aborted).toBe(true)
    old.resolve(summary(2))
    await a
    expect(vm.summary?.totalRecords).toBe(3)
  })
  it('缺失证号旧分页不覆盖新页及行号', async () => {
    const vm = await setup()
    const old = deferred<ReturnType<typeof missing>>()
    vi.mocked(getMissingIdCardPatients).mockReturnValueOnce(old.promise).mockResolvedValueOnce(missing(3, 3))
    const a = vm.loadMissingRecords()
    vm.handleMissingPageChange(3)
    await flushPromises()
    old.resolve(missing(2))
    await a
    expect(vm.missingRecords).toEqual([{ id: 3 }])
    expect(vm.missingRowOffset).toBe(20)
  })
  it('切换疑似范围时直到新列表写入前都不能重新展示旧分组', async () => {
    const vm = await setup()
    await vm.loadMultiGroups()
    const request = deferred<ReturnType<typeof multi>>()
    vi.mocked(getPatientMultiRecordGroups).mockReturnValueOnce(request.promise)
    vm.includeSuspected = false
    await nextTick()
    expect(vm.replacingGroups).toBe(true)
    const revealed: string[] = []
    const stop = watch(() => vm.replacingGroups, (hidden) => {
      if (!hidden) { revealed.push(vm.multiGroups[0]?.patientName ?? '') }
    }, { flush: 'sync' })
    try {
      request.resolve(multi('filtered'))
      await flushPromises()
      expect(revealed).toEqual(['filtered'])
      expect(vm.replacingGroups).toBe(false)
    }
    finally { stop() }
  })
  it('切换疑似分组过滤后不接受旧结果', async () => {
    const vm = await setup()
    const old = deferred<ReturnType<typeof multi>>()
    vi.mocked(getPatientMultiRecordGroups).mockReturnValueOnce(old.promise).mockResolvedValueOnce(multi('filtered'))
    const a = vm.loadMultiGroups()
    vm.includeSuspected = false
    await nextTick()
    await flushPromises()
    old.resolve(multi('stale'))
    await a
    expect(vm.multiGroups[0]?.patientName).toBe('filtered')
  })
  it('会话失效清空摘要与两组列表并忽略迟到响应', async () => {
    const vm = await setup()
    const a = deferred<ReturnType<typeof summary>>()
    const b = deferred<ReturnType<typeof missing>>()
    const c = deferred<ReturnType<typeof multi>>()
    vi.mocked(getPatientAnalyticsSummary).mockReturnValueOnce(a.promise)
    vi.mocked(getMissingIdCardPatients).mockReturnValueOnce(b.promise)
    vi.mocked(getPatientMultiRecordGroups).mockReturnValueOnce(c.promise)
    const tasks = [vm.loadSummary(), vm.loadMissingRecords(), vm.loadMultiGroups()]
    store.current.sessionEpoch++
    store.current.isSessionVerified = false
    await nextTick()
    a.resolve(summary(9)); b.resolve(missing(9)); c.resolve(multi('stale'))
    await Promise.all(tasks)
    expect(vm.summary).toBeUndefined()
    expect(vm.missingRecords).toEqual([])
    expect(vm.multiGroups).toEqual([])
  })
  it('当前分页失败有明确错误状态，重试后恢复列表', async () => {
    const vm = await setup()
    vi.mocked(getMissingIdCardPatients).mockRejectedValueOnce(new Error('synthetic error'))
    await vm.loadMissingRecords()
    expect(vm.missingRecords).toEqual([])
    expect(vm.missingError).toBe('synthetic error')
    expect(vm.missingLoading).toBe(false)
    vi.mocked(getMissingIdCardPatients).mockResolvedValueOnce(missing(4))
    await vm.loadMissingRecords()
    expect(vm.missingError).toBe('')
    expect(vm.missingRecords).toEqual([{ id: 4 }])
  })
})
