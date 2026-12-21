import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ActionDialogCancelled } from '@/ui/components/ActionDialog'
import RepairOrderPanel from '../RepairOrderPanel.vue'

const api = vi.hoisted(() => ({
  listRepairOrders: vi.fn(),
  getRepairEvents: vi.fn(),
  proposeRepairOrder: vi.fn(),
  actOnRepairOrder: vi.fn(),
}))
const confirm = vi.hoisted(() => vi.fn())
vi.mock('@/api/modules/repair-orders', () => api)
vi.mock('@/ui/components/ActionDialog', async importOriginal => ({ ...await importOriginal<typeof import('@/ui/components/ActionDialog')>(), actionDialog: { confirm } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'synthetic' }) }))
const verified = { id: 1, issueId: 10, scanId: 4, targetArchiveId: 2, status: 'VERIFIED', proposedBy: 11, approvedBy: 12 }
const proposed = { ...verified, id: 2, issueId: 20, status: 'PROPOSED', proposedBy: 13, approvedBy: null, reopenedFrom: 1 }

function panel(issueId = 20) {
  return mount(RepairOrderPanel, {
    props: { issueId, deterministic: true },
    global: {
      stubs: {
        'MrrSectionCard': { template: '<section><slot name="actions" /><slot /></section>' },
        'AppEmpty': true,
        'AppError': true,
        'el-button': { template: '<button><slot /></button>' },
        'el-alert': true,
        'el-tag': true,
        'MrrStatusTag': { props: ['label'], template: '<span>{{ label }}</span>' },
        'el-table': true,
        'el-table-column': true,
        'el-timeline': true,
        'el-timeline-item': true,
        'CensusReviewDialog': { props: ['target', 'boundEventId', 'readOnly'], template: '<div data-origin-dialog>{{ target.job }} / {{ target.entity }} / {{ boundEventId }} / {{ readOnly }}</div>' },
      },
    },
  })
}

describe('修复工单异常重开', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    api.listRepairOrders.mockResolvedValue({ data: { enabled: true, actorId: 13, orders: [verified] } })
    api.getRepairEvents.mockResolvedValue({ data: [] })
    confirm.mockResolvedValue(undefined)
  })
  it('已执行工单显示待复验，复验后不再提示', async () => {
    const wrapper = panel(10)
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.select({ ...verified, status: 'APPLIED' })
    expect(wrapper.text()).toContain('待复验')
    await vm.select({ ...verified, id: 2 })
    expect(wrapper.text()).not.toContain('待复验')
    wrapper.unmount()
  })

  it.each(['append', 'change'])('撤权后清除工单详情和事件 %s', async (kind) => {
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 12, orders: [verified] } })
    const wrapper = panel(10)
    await flushPromises()
    const vm = wrapper.vm as any
    api.getRepairEvents.mockResolvedValueOnce({ data: [{ id: 1 }] })
    await vm.select(verified)
    expect(vm.selected.id).toBe(1)
    if (kind === 'append') {
      api.listRepairOrders.mockRejectedValueOnce({ response: { status: 403 } })
      await vm.load(true)
    }
    else {
      api.actOnRepairOrder.mockRejectedValueOnce({ code: 403 })
      await vm.change('compensate', verified)
      expect(api.actOnRepairOrder).toHaveBeenCalledWith(1, 'compensate')
    }
    expect(vm.orders).toEqual([])
    expect(vm.events).toEqual([])
    expect(vm.selected).toBeNull()
    expect(vm.enabled).toBe(false)
    expect(vm.failed).toBe(true)
    wrapper.unmount()
  })

  it('新异常明确确认后重新提议，仍等待新审批并显示前序', async () => {
    const wrapper = panel()
    await flushPromises()
    const button = wrapper.findAll('button').find(b => b.text() === '重新提交工单')!
    confirm.mockRejectedValueOnce(new ActionDialogCancelled('cancel'))
    await button.trigger('click')
    await flushPromises()
    expect(api.proposeRepairOrder).not.toHaveBeenCalled()
    api.proposeRepairOrder.mockResolvedValue({ data: proposed })
    api.listRepairOrders.mockResolvedValue({ data: { enabled: true, actorId: 13, orders: [proposed, { ...verified, status: 'SUPERSEDED' }] } })
    await button.trigger('click')
    await flushPromises()
    expect(api.proposeRepairOrder).toHaveBeenCalledExactlyOnceWith(20)
    expect(wrapper.text()).toContain('前序工单 #1')
    expect(wrapper.text()).not.toContain('重新提交工单')
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('切换异常后迟到的共享确认不提交旧工单', async () => {
    const wrapper = panel()
    await flushPromises()
    let resolve!: () => void
    confirm.mockImplementationOnce(() => new Promise<void>((r) => { resolve = r }))
    await wrapper.findAll('button').find(b => b.text() === '重新提交工单')!.trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalledTimes(1)
    await wrapper.setProps({ issueId: 21 })
    await flushPromises()
    resolve()
    await flushPromises()
    expect(api.proposeRepairOrder).not.toHaveBeenCalled()
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('装箱工单保留独立实体标识，不将同号影像当成目标', async () => {
    const wrapper = panel()
    await flushPromises()
    const box = { ...proposed, scanId: null, entityType: 'mr_archive_box_record', entityId: '9007199254740993' }
    api.proposeRepairOrder.mockResolvedValue({ data: box })
    api.listRepairOrders.mockResolvedValue({ data: { enabled: true, actorId: 13, orders: [box] } })
    await wrapper.findAll('button').find(b => b.text() === '重新提交工单')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('装箱 #9007199254740993')
    expect(wrapper.text()).not.toContain('影像 #')
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('患者工单按独立来源展示且不允许通用操作', async () => {
    const patient = { ...proposed, scanId: null, issueId: null, entityType: 'mr_patient', entityId: '7', status: 'APPROVED', proposedBy: 11, approvedBy: 13, reopenedFrom: null }
    api.listRepairOrders.mockResolvedValue({ data: { enabled: true, actorId: 13, orders: [patient] } })
    api.getRepairEvents.mockResolvedValue({ data: [{ id: 1, action: 'APPROVED', actorId: 13 }] })
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.select(patient)
    expect(wrapper.text()).toContain('患者住院记录 #7')
    expect(wrapper.text()).toContain('技术复核通过')
    expect(wrapper.text()).toContain('专用流程')
    for (const status of ['PROPOSED', 'APPROVED', 'APPLIED', 'VERIFIED']) {
      expect(vm.actions({ ...patient, status })).toEqual([])
    }
    expect(vm.actions({ ...patient, entityType: 'future_type' })).toEqual([])
    await vm.change('apply', patient)
    expect(confirm).not.toHaveBeenCalled()
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('普查工单保留精确来源引用并仅打开只读历史观测', async () => {
    const census = { ...verified, issueId: null, entityType: 'mr_scan', entityId: '4', censusJobId: '9007199254740993', censusReviewEventId: '9007199254740995' }
    api.listRepairOrders.mockResolvedValue({ data: { enabled: false, actorId: 13, orders: [census] } })
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.select(census)
    expect(wrapper.get('[aria-label="普查工单来源"]').text()).toContain('9007199254740995')
    await wrapper.findAll('button').find(b => b.text() === '查看历史观测')!.trigger('click')
    expect(wrapper.get('[data-origin-dialog]').text()).toBe('9007199254740993 / 4 / 9007199254740995 / true')
    expect(api.proposeRepairOrder).not.toHaveBeenCalled()
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    await vm.select(proposed)
    expect(wrapper.find('[data-origin-dialog]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('来源引用缺失、冲突或非影像记录不得定位历史观测', async () => {
    const census = { ...verified, issueId: null, entityType: 'mr_scan', entityId: '4', censusJobId: '9', censusReviewEventId: '10' }
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    for (const delta of [
      { censusReviewEventId: null },
      { censusJobId: '01' },
      { censusJobId: '9223372036854775808' },
      { censusReviewEventId: 9007199254740992 },
      { entityId: '5' },
      { entityType: 'mr_archive_box_record' },
      { issueId: 10 },
      { scanId: -1 },
    ]) {
      await vm.select({ ...census, ...delta, id: 99 })
      expect(wrapper.text()).toContain('来源引用不完整或不一致')
      expect(wrapper.text()).not.toContain('查看历史观测')
      await vm.select(proposed)
    }
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('审计读取独立，切换工单后迟到事件不得覆盖当前审计', async () => {
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    let resolve!: (value: unknown) => void
    api.getRepairEvents.mockImplementationOnce(() => new Promise((r) => { resolve = r }))
      .mockResolvedValueOnce({ data: [{ id: 2, action: 'APPROVED', actorId: 12 }] })
    void vm.select(verified)
    await flushPromises()
    expect(vm.busy).toBe(false)
    expect(vm.auditBusy).toBe(true)
    await vm.select(proposed)
    await flushPromises()
    resolve({ data: [{ id: 1, action: 'PROPOSED', actorId: 11 }] })
    await flushPromises()
    expect(vm.selected.id).toBe(2)
    expect(vm.events.map((event: any) => event.id)).toEqual([2])
    wrapper.unmount()
  })

  it('审计失败独立重试，不冒充空审计也不重新读取工单', async () => {
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    api.getRepairEvents.mockRejectedValueOnce(new Error('synthetic audit failure'))
    await vm.select(verified)
    await flushPromises()
    expect(wrapper.text()).toContain('审计记录读取失败')
    expect(vm.failed).toBe(false)
    expect(vm.auditFailed).toBe(true)
    api.getRepairEvents.mockResolvedValueOnce({ data: [{ id: 1, action: 'VERIFIED', actorId: 12 }] })
    await wrapper.findAll('button').find(b => b.text() === '重试审计')!.trigger('click')
    await flushPromises()
    expect(api.listRepairOrders).toHaveBeenCalledTimes(1)
    expect(vm.events).toHaveLength(1)
    expect(vm.auditFailed).toBe(false)
    wrapper.unmount()
  })

  it('审计按现有100条游标分页，追加失败保留旧事件', async () => {
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    api.getRepairEvents.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ id: i + 1, action: 'VERIFIED', actorId: 12 })) })
      .mockRejectedValueOnce(new Error('synthetic paging failure'))
      .mockResolvedValueOnce({ data: [{ id: 101, action: 'VERIFIED', actorId: 12 }] })
    await vm.select(verified)
    await flushPromises()
    const button = (label: string) => wrapper.findAll('button').find(b => b.text() === label)!
    await button('加载更多审计').trigger('click')
    await flushPromises()
    expect(vm.events).toHaveLength(100)
    await button('重试审计').trigger('click')
    await flushPromises()
    expect(api.getRepairEvents).toHaveBeenLastCalledWith(1, 100)
    expect(vm.events).toHaveLength(101)
    expect(vm.auditMore).toBe(false)
    wrapper.unmount()
  })

  it('当前审计拒绝访问时清空工单与事件并关闭写入', async () => {
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    api.getRepairEvents.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ id: i + 1 })) })
      .mockRejectedValueOnce({ code: 403 })
    await vm.select(verified)
    await wrapper.findAll('button').find(b => b.text() === '加载更多审计')!.trigger('click')
    await flushPromises()
    expect(vm.orders).toEqual([])
    expect(vm.events).toEqual([])
    expect(vm.selected).toBeNull()
    expect(vm.enabled).toBe(false)
    expect(vm.failed).toBe(true)
    wrapper.unmount()
  })

  it('同一旧异常不能重开已复验工单', async () => {
    const wrapper = panel(10)
    await flushPromises()
    expect(wrapper.text()).not.toContain('提交工单')
    wrapper.unmount()
  })
})
