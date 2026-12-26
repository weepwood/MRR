import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { getAccessLogPartitionStatus } from '@/api/modules/operations'
import DeliveryStatusCard from '../DeliveryStatusCard.vue'

vi.mock('@/api/modules/operations', () => ({ getAccessLogPartitionStatus: vi.fn() }))

afterEach(() => {
  vi.mocked(getAccessLogPartitionStatus).mockReset()
})

it('普通刷新失败保留快照，权限被撤销后清除快照和时间', async () => {
  vi.mocked(getAccessLogPartitionStatus).mockResolvedValueOnce({ phase: 'READY', rowsCopied: 100 }).mockRejectedValueOnce(new Error('offline')).mockRejectedValueOnce({ response: { status: 403 } })
  const wrapper = shallowMount(DeliveryStatusCard, {
    props: { modeStale: false },
    global: { renderStubDefaultSlot: true, stubs: { 'el-descriptions': true, 'el-descriptions-item': true, 'el-alert': true, 'el-button': true, 'AppLoading': true } },
  })
  await flushPromises()
  const vm = wrapper.vm as unknown as { refresh: () => Promise<void>, partition?: unknown, fetchedAt: string }
  await vm.refresh()
  expect(vm.partition).toBeDefined()
  await vm.refresh()
  expect(vm.partition).toBeUndefined()
  expect(vm.fetchedAt).toBe('')
  wrapper.unmount()
})

it('卸载后不恢复上一次会话的分区容量快照', async () => {
  let release!: () => void
  vi.mocked(getAccessLogPartitionStatus).mockReturnValueOnce(new Promise((done) => {
    release = () => done({ phase: 'READY', rowsCopied: 500 })
  }))
  const wrapper = shallowMount(DeliveryStatusCard, { props: { modeStale: false } })
  const vm = wrapper.vm as unknown as { partition?: unknown, fetchedAt: string }
  wrapper.unmount()
  release()
  await flushPromises()
  expect(vm.partition).toBeUndefined()
  expect(vm.fetchedAt).toBe('')
})

it('总占用含两份表，索引不重复计算，缺失值与零分开', async () => {
  const snapshot = { phase: 'READY' as const, totalBytes: 3145728, partitionBytes: 2097152, ordinaryBytes: 1048576, indexBytes: 0 }
  vi.mocked(getAccessLogPartitionStatus).mockResolvedValueOnce(snapshot).mockResolvedValueOnce({ phase: 'READY' })
  const wrapper = shallowMount(DeliveryStatusCard, {
    props: { modeStale: false },
    global: { renderStubDefaultSlot: true, stubs: { 'el-alert': true, 'el-button': true, 'AppLoading': true } },
  })
  await flushPromises()
  expect(wrapper.text()).toContain('3 MiB')
  expect(wrapper.text()).toContain('2 MiB')
  expect(wrapper.text()).toContain('1 MiB')
  expect(wrapper.text()).toContain('0 B')
  await (wrapper.vm as unknown as { refresh: () => Promise<void> }).refresh()
  expect(wrapper.text()).not.toContain('MiB')
  expect(wrapper.text()).not.toContain('0 B')
  wrapper.unmount()
})

it('关闭自动清理不等于保全，策略未知和容量矛盾均不可显示为已确认', async () => {
  const snapshot = { phase: 'READY' as const, retentionEnabled: false, retentionDays: 90, partitionBytes: 100, ordinaryBytes: 200, totalBytes: 100, indexBytes: 400 }
  vi.mocked(getAccessLogPartitionStatus).mockResolvedValueOnce(snapshot).mockResolvedValueOnce({ phase: 'READY' })
  const wrapper = shallowMount(DeliveryStatusCard, { props: { modeStale: false }, global: { renderStubDefaultSlot: true } })
  await flushPromises()
  expect(wrapper.text()).toContain('90 天')
  expect(wrapper.text()).toContain('手动清理')
  expect(wrapper.text()).toContain('工单')
  expect(wrapper.text()).not.toContain('100 B')
  await (wrapper.vm as any).refresh()
  expect(wrapper.text()).not.toContain('90 天')
  expect(wrapper.text()).toContain('留存策略未确认')
  wrapper.unmount()
})

it('首轮尚未固定复制目标时允许展示可核对的来源跨度', async () => {
  vi.mocked(getAccessLogPartitionStatus).mockResolvedValueOnce({
    phase: 'COPYING',
    copyTargetId: null,
    copyCursorId: 0,
    sourceMaxId: 32,
    copyLag: 32,
  })
  const wrapper = shallowMount(DeliveryStatusCard, { props: { modeStale: false }, global: { renderStubDefaultSlot: true } })
  await flushPromises()
  expect(wrapper.text()).toContain('复制中')
  expect(wrapper.findAll('dd').some(cell => cell.text() === '32')).toBe(true)
  wrapper.unmount()
})

it.each([
  { phase: 'COPYING' as const, copyLag: 0 },
  { phase: 'READY' as const, copyLag: 0 },
  { phase: 'READY' as const, copyCursorId: 0, sourceMaxId: 0, copyLag: 0 },
  { phase: 'READY' as const, copyTargetId: 80, copyCursorId: 70, sourceMaxId: 70, copyLag: 0 },
  { phase: 'COPYING' as const, copyTargetId: 80, copyCursorId: 70, sourceMaxId: 100, copyLag: 0 },
  { phase: 'COPYING' as const, copyTargetId: 90, copyCursorId: Number.MAX_SAFE_INTEGER + 1, sourceMaxId: 100, copyLag: 0 },
])('复制进度不可信时不呈现已追平，并支持刷新恢复 %#', async (snapshot) => {
  vi.mocked(getAccessLogPartitionStatus).mockResolvedValueOnce(snapshot).mockResolvedValueOnce({
    phase: 'READY',
    copyCursorId: 80,
    copyTargetId: 80,
    sourceMaxId: 90,
    copyLag: 10,
  })
  const wrapper = shallowMount(DeliveryStatusCard, { props: { modeStale: false }, global: { renderStubDefaultSlot: true } })
  await flushPromises()
  expect(wrapper.text()).toContain('复制进度待核对')
  expect(wrapper.text()).not.toContain('等待切换')
  expect(wrapper.findAll('dd').some(cell => cell.text() === '0')).toBe(false)
  await (wrapper.vm as any).refresh()
  expect(wrapper.text()).toContain('等待切换')
  expect(wrapper.text()).not.toContain('复制进度待核对')
  expect(wrapper.findAll('dd').some(cell => cell.text() === '10')).toBe(true)
  wrapper.unmount()
})
