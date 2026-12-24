import { flushPromises, shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import { getAccessLogPartitionStatus } from '@/api/modules/operations'
import DeliveryStatusCard from '../DeliveryStatusCard.vue'

vi.mock('@/api/modules/operations', () => ({ getAccessLogPartitionStatus: vi.fn() }))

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
