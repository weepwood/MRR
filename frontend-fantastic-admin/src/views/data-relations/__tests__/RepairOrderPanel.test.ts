import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { ActionDialogCancelled } from '@/ui/components/ActionDialog'
import RepairOrderPanel from '../RepairOrderPanel.vue'

const api = vi.hoisted(() => ({
  listRepairOrders: vi.fn(),
  getRepairOrder: vi.fn(),
  getRepairEvents: vi.fn(),
  proposeRepairOrder: vi.fn(),
  actOnRepairOrder: vi.fn(),
}))
const confirm = vi.hoisted(() => vi.fn())
vi.mock('@/api/modules/repair-orders', () => api)
vi.mock('@/ui/components/ActionDialog', async importOriginal => ({ ...await importOriginal<typeof import('@/ui/components/ActionDialog')>(), actionDialog: { confirm } }))
const session = reactive({ token: 'synthetic', sessionEpoch: 1, isSessionVerified: true, permissions: ['system:manage', 'record:manage'] })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session }))
beforeEach(() => {
  session.permissions = ['system:manage', 'record:manage']
  session.isSessionVerified = true
  session.sessionEpoch = 1
})
const verified = { id: 1, issueId: 10, scanId: 4, targetArchiveId: 2, status: 'VERIFIED', proposedBy: 11, approvedBy: 12 }
const verifiedEvent = { id: 1, orderId: 1, action: 'VERIFIED', actorId: 12, beforeArchiveId: 2, afterArchiveId: 2, createdAt: '2026-12-25T09:00:00Z' }
const proposed = { ...verified, id: 2, issueId: 20, status: 'PROPOSED', proposedBy: 13, approvedBy: null, reopenedFrom: 1 }

const history = [
  { ...verifiedEvent, id: 1, action: 'PROPOSED', actorId: 11, beforeArchiveId: null, afterArchiveId: null },
  { ...verifiedEvent, id: 2, action: 'APPROVED', beforeArchiveId: null, afterArchiveId: null },
  { ...verifiedEvent, id: 3, action: 'APPLIED', beforeArchiveId: null },
  { ...verifiedEvent, id: 4 },
]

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
  it.each(['system:manage', 'record:manage', 'epoch', 'unverified'])('共享确认期间撤权或会话失效不提交 %s', async (kind) => {
    const wrapper = panel()
    try {
      await flushPromises()
      let release!: () => void
      confirm.mockImplementationOnce(() => new Promise<void>((resolve) => { release = resolve }))
      await wrapper.findAll('button').find(button => button.text() === '重新提交工单')!.trigger('click')
      expect(confirm).toHaveBeenCalledOnce()
      if (kind === 'epoch') { session.sessionEpoch++ }
      else if (kind === 'unverified') { session.isSessionVerified = false }
      else { session.permissions = [kind] }
      release()
      await flushPromises()
      expect(api.proposeRepairOrder).not.toHaveBeenCalled()
      if (kind !== 'epoch') {
        expect(wrapper.text()).not.toContain('重新提交工单')
        expect(api.listRepairOrders).toHaveBeenCalledOnce()
      }
    }
    finally { wrapper.unmount() }
  })

  it('确认时唯一候选资格失效不再提交', async () => {
    const wrapper = panel()
    try {
      await flushPromises()
      confirm.mockImplementationOnce(async () => { await wrapper.setProps({ deterministic: false }) })
      await wrapper.findAll('button').find(button => button.text() === '重新提交工单')!.trigger('click')
      await flushPromises()
      expect(api.proposeRepairOrder).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it('操作回执错单或状态不符不跳转到另一工单', async () => {
    const wrapper = panel()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as { change: (kind: string) => Promise<void>, failed: boolean }
      api.proposeRepairOrder.mockResolvedValueOnce({ data: { ...proposed, id: 1, status: 'APPROVED' } })
      await vm.change('propose')
      expect(vm.failed).toBe(true)
      expect(api.getRepairEvents).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it.each(['CENSUS_DISABLED', 'APPROVAL_EXPIRED'])('禁止继续执行时保留原审批人的取消操作 %s', async (reason) => {
    const row = { ...verified, status: 'APPROVED' }
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 12, orders: [row], transitionBlocks: { 1: reason } } })
    const wrapper = panel()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as { actions: (item: typeof row) => string[] }
      expect(vm.actions(row)).toEqual(['cancel'])
    }
    finally { wrapper.unmount() }
  })

  it('换页时服务端操作者变化清空旧列表和审计', async () => {
    const wrapper = panel()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as { select: (row: typeof verified) => Promise<void>, load: (append: boolean) => Promise<void>, orders: unknown[], selected: unknown }
      await vm.select(verified)
      api.listRepairOrders.mockResolvedValueOnce({ data: { actorId: 14, enabled: true, orders: [] } })
      await vm.load(true)
      expect(vm.selected).toBeNull()
      expect(vm.orders).toEqual([])
    }
    finally { wrapper.unmount() }
  })

  it.each(['detail', 'write'])('同会话切换异常后，旧 %s 的拒绝仍清除当前工单', async (kind) => {
    const wrapper = panel()
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      let reject!: (error: unknown) => void
      const request = kind === 'detail' ? api.getRepairOrder : api.proposeRepairOrder
      request.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
      const pending = kind === 'detail' ? vm.load(false, 2) : vm.change('propose')
      await flushPromises()
      expect(request).toHaveBeenCalledOnce()
      await wrapper.setProps({ issueId: 21 })
      await flushPromises()
      expect(vm.orders).toEqual([verified])
      reject({ code: 403 })
      await pending
      expect(vm.failed).toBe(true)
      expect(vm.orders).toEqual([])
      expect(vm.enabled).toBe(false)
      expect(vm.busy).toBe(false)
    }
    finally { wrapper.unmount() }
  })

  it('旧会话的异步详情被拒不清空新会话的列表', async () => {
    const wrapper = panel()
    try {
      await flushPromises()
      let reject!: (error: unknown) => void
      api.getRepairOrder.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
      const vm = wrapper.vm as unknown as { load: (append: boolean, id: number) => Promise<void>, orders: unknown[], failed: boolean }
      const prior = vm.load(false, 2)
      await flushPromises()
      api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 14, orders: [proposed] } })
      session.sessionEpoch++
      await flushPromises()
      reject({ response: { status: 403 } })
      await prior
      expect(vm.failed).toBe(false)
      expect(vm.orders).toEqual([proposed])
      expect(api.getRepairEvents).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it.each([
    { approvedBy: verified.proposedBy },
    { approvedBy: null },
    { proposedBy: Number.MAX_SAFE_INTEGER + 1 },
    { status: 'UNKNOWN' },
    { targetArchiveId: 99 },
  ])('工单列表的责任人、状态和目标范围须可信 %o', async (patch) => {
    api.listRepairOrders.mockResolvedValue({ data: { enabled: true, actorId: 12, orders: [{ ...verified, ...patch }] } })
    const wrapper = panel()
    await wrapper.setProps({ archiveId: 2 })
    await flushPromises()
    const vm = wrapper.vm as any
    expect(vm.failed).toBe(true)
    expect(vm.orders).toEqual([])
    expect(vm.enabled).toBe(false)
    wrapper.unmount()
  })

  it('重复游标拒绝写入且不混入列表', async () => {
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 13, orders: [proposed, proposed] } })
    const wrapper = panel()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as { failed: boolean, enabled: boolean, orders: unknown[] }
      expect(vm.failed).toBe(true)
      expect(vm.enabled).toBe(false)
      expect(vm.orders).toEqual([])
    }
    finally { wrapper.unmount() }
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
    api.getRepairEvents.mockResolvedValueOnce({ data: history })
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
    api.getRepairEvents.mockResolvedValue({ data: [{ ...verifiedEvent, orderId: 2, action: 'APPROVED', actorId: 13, beforeArchiveId: null, afterArchiveId: null }] })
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

  it.each([true, false])('切换工单后的迟到拒绝只清理原会话，换号 %s', async (changed) => {
    const wrapper = panel()
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      let reject!: (error: unknown) => void
      api.getRepairEvents.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
        .mockResolvedValueOnce({ data: [{ ...verifiedEvent, id: 2, orderId: proposed.id, action: 'PROPOSED', actorId: proposed.proposedBy, beforeArchiveId: null, afterArchiveId: null }] })
      const pending = vm.select(verified)
      if (changed) {
        api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 14, orders: [proposed] } })
        session.sessionEpoch++
        await flushPromises()
      }
      await vm.select(proposed)
      expect(vm.events).toHaveLength(1)
      reject({ response: { status: 403 } })
      await pending
      expect(vm.failed).toBe(!changed)
      expect(vm.enabled).toBe(changed)
      expect(vm.events).toHaveLength(changed ? 1 : 0)
      expect(vm.orders).toEqual(changed ? [proposed] : [])
      expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it('审计读取独立，切换工单后迟到事件不得覆盖当前审计', async () => {
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    let resolve!: (value: unknown) => void
    api.getRepairEvents.mockImplementationOnce(() => new Promise((r) => { resolve = r }))
      .mockResolvedValueOnce({ data: [{ ...verifiedEvent, id: 2, orderId: 2, action: 'APPROVED', beforeArchiveId: null, afterArchiveId: null }] })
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

  it.each([{ orderId: 2 }, { actorId: 0 }, { afterArchiveId: 9 }, { action: 'UNKNOWN' }])('不接收无法归属的事务证据 %o', async (patch) => {
    const wrapper = panel()
    await flushPromises()
    const vm = wrapper.vm as any
    api.getRepairEvents.mockResolvedValueOnce({ data: [{ id: 1, action: 'VERIFIED', actorId: 12, orderId: 1, beforeArchiveId: 2, afterArchiveId: 2, createdAt: '2026-12-25T09:00:00Z', ...patch }] })
    await vm.select(verified)
    expect(vm.auditFailed).toBe(true)
    expect(vm.events).toEqual([])
    wrapper.unmount()
  })

  it.each([
    { data: [] },
    { data: history.slice(1) },
    { data: history.map(item => item.id === 2 ? { ...item, actorId: 99 } : item) },
    { data: [...history, { ...verifiedEvent, id: 5 }] },
  ])('末态相同也须核对审批、缺失或重复事件 %#', async ({ data }) => {
    const wrapper = panel()
    await flushPromises()
    api.getRepairEvents.mockResolvedValueOnce({ data })
    const vm = wrapper.vm as any
    await vm.select(verified)
    expect(wrapper.text()).toContain('审计证据不完整或冲突')
    await vm.change('propose')
    expect(api.proposeRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('审批历史缺失时原审批人只能取消，不能执行', async () => {
    const row = { ...verified, status: 'APPROVED' }
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 12, orders: [row] } })
    const wrapper = panel(10)
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.select(row)
    expect(vm.actions(row)).toEqual(['cancel'])
    await vm.change('apply', row)
    expect(api.actOnRepairOrder).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('回执中的复验人和事件不符时保留请求号并提示核对', async () => {
    const row = { ...verified, status: 'APPLIED' }
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 13, orders: [row] } })
    api.actOnRepairOrder.mockResolvedValueOnce({ data: verified, meta: { requestId: '0123456789abcdef' } })
    api.getRepairEvents.mockResolvedValueOnce({ data: history })
    const wrapper = panel(10)
    await flushPromises()
    await (wrapper.vm as any).change('verify', row)
    await flushPromises()
    expect(wrapper.text()).toContain('0123456789abcdef')
    expect(wrapper.text()).toContain('审计证据不完整或冲突')
    wrapper.unmount()
  })

  it('审批回执必须属于当前操作者', async () => {
    const row = { ...proposed, proposedBy: 11 }
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 13, orders: [row] } })
    const wrapper = panel()
    await flushPromises()
    api.actOnRepairOrder.mockResolvedValueOnce({ data: { ...row, status: 'APPROVED', approvedBy: 99 } })
    const vm = wrapper.vm as any
    await vm.change('approve', row)
    expect(vm.failed).toBe(true)
    expect(api.listRepairOrders).toHaveBeenCalledOnce()
    wrapper.unmount()
  })

  it('完整事件末态与列表不符时明确提示刷新', async () => {
    const wrapper = panel()
    await flushPromises()
    api.getRepairEvents.mockResolvedValueOnce({ data: [{ id: 1, orderId: 1, actorId: 12, action: 'APPLIED', beforeArchiveId: null, afterArchiveId: 2, createdAt: '2026-12-25T09:00:00Z' }] })
    await (wrapper.vm as any).select(verified)
    expect(wrapper.text()).toContain('工单状态与最后事件不一致')
    wrapper.unmount()
  })

  it.each([false, true])('写入完成但刷新失败时区分网络错误和撤权 %s', async (denied) => {
    const wrapper = panel()
    await flushPromises()
    api.proposeRepairOrder.mockResolvedValueOnce({ data: proposed, meta: { requestId: '0123456789abcdef' } })
    api.listRepairOrders.mockRejectedValueOnce(denied ? { code: 403 } : new Error('synthetic'))
    await (wrapper.vm as any).change('propose')
    expect(wrapper.text().includes('0123456789abcdef')).toBe(!denied)
    expect(api.proposeRepairOrder).toHaveBeenCalledOnce()
    session.sessionEpoch++
    await flushPromises()
    expect(wrapper.text()).not.toContain('0123456789abcdef')
    wrapper.unmount()
  })

  it('同号但目标变化的回执不读取审计', async () => {
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 13, orders: [proposed] } })
    const wrapper = panel()
    await flushPromises()
    api.actOnRepairOrder.mockResolvedValueOnce({ data: { ...proposed, status: 'CANCELLED', targetArchiveId: 99 } })
    const vm = wrapper.vm as any
    await vm.change('cancel', proposed)
    expect(vm.failed).toBe(true)
    expect(api.getRepairEvents).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('不展示非服务端格式的请求号或读请求号', async () => {
    const wrapper = panel()
    await flushPromises()
    api.proposeRepairOrder.mockResolvedValueOnce({ data: proposed, meta: { requestId: 'synthetic-sensitive' } })
    api.listRepairOrders.mockResolvedValueOnce({ data: { enabled: true, actorId: 13, orders: [proposed] }, meta: { requestId: 'abcdef0123456789' } })
    await (wrapper.vm as any).change('propose')
    await flushPromises()
    expect(wrapper.text()).toContain('请求号 未取得')
    expect(wrapper.text()).not.toMatch(/synthetic-sensitive|abcdef0123456789/)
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
    api.getRepairEvents.mockResolvedValueOnce({ data: [verifiedEvent] })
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
    api.getRepairEvents.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ ...verifiedEvent, id: i + 1 })) })
      .mockRejectedValueOnce(new Error('synthetic paging failure'))
      .mockResolvedValueOnce({ data: [{ ...verifiedEvent, id: 101 }] })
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
    api.getRepairEvents.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ ...verifiedEvent, id: i + 1 })) })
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

it('对第二页工单操作成功后仍可核实该单最新状态和事件', async () => {
  vi.resetAllMocks()
  const latest = Array.from({ length: 50 }, (_, i) => ({ ...verified, id: 52 - i }))
  const result = (orders: unknown[]) => ({ data: { actorId: 13, enabled: true, orders } })
  api.listRepairOrders.mockResolvedValueOnce(result(latest)).mockResolvedValueOnce(result([proposed])).mockResolvedValue(result(latest))
  api.getRepairEvents.mockResolvedValue({ data: [] })
  confirm.mockResolvedValue(undefined)
  api.actOnRepairOrder.mockResolvedValue({ data: { ...proposed, status: 'CANCELLED' } })
  api.getRepairOrder.mockResolvedValue({ data: { ...proposed, status: 'CANCELLED' } })
  const wrapper = panel()
  try {
    const vm = wrapper.vm as unknown as {
      load: (append: boolean) => Promise<void>
      change: (action: string, row: typeof proposed) => Promise<void>
      orders: (typeof proposed)[]
      selected: typeof proposed | null
    }
    await flushPromises()
    await vm.load(true)
    expect(vm.orders).toHaveLength(51)
    await vm.change('cancel', vm.orders[50])
    expect(api.actOnRepairOrder).toHaveBeenCalledWith(2, 'cancel')
    expect(api.getRepairOrder).toHaveBeenCalledWith(2)
    expect(vm.selected?.id).toBe(2)
    expect(vm.selected?.status).toBe('CANCELLED')
    expect(api.getRepairEvents).toHaveBeenCalledWith(2, 0)
  }
  finally { wrapper.unmount() }
})
