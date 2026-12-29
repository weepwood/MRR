import { shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import { lookupArchiveBoxes } from '@/api/modules/archive-boxes'
import { downloadBlob } from '@/utils/file-download'
import ArchiveBoxBatchLookup from './ArchiveBoxBatchLookup.vue'

const session = vi.hoisted(() => ({ sessionEpoch: 1, isSessionVerified: true, sharedSessionIsCurrent: () => true }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session }))
vi.mock('@/api/modules/archive-boxes', () => ({ lookupArchiveBoxes: vi.fn() }))
vi.mock('@/utils/file-download', () => ({ createCsvBlob: vi.fn(), downloadBlob: vi.fn() }))

it.each([true, false])('清单复核返回时共享会话仍然有效才可下载 %s', async (current) => {
  vi.clearAllMocks()
  session.sharedSessionIsCurrent = () => true
  vi.mocked(lookupArchiveBoxes).mockResolvedValue({ data: [{ sjh: '001', status: 'NORMAL', boxNo: 'B1' }] } as Awaited<ReturnType<typeof lookupArchiveBoxes>>)
  const wrapper = shallowMount(ArchiveBoxBatchLookup, { props: { modelValue: true }, global: { stubs: { MrrDialog: true, ElInput: true, ElButton: true } } })
  const vm = wrapper.vm as unknown as { text: string, submit: (action: 'lookup' | 'csv') => Promise<void> }
  vm.text = '001'
  await vm.submit('lookup')
  const pending = vm.submit('csv')
  expect(lookupArchiveBoxes).toHaveBeenCalledTimes(2)
  session.sharedSessionIsCurrent = () => current
  await pending
  expect(downloadBlob).toHaveBeenCalledTimes(current ? 1 : 0)
  wrapper.unmount()
})
