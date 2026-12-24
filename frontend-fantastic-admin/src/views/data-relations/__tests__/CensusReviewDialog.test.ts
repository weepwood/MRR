import { flushPromises, shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import CensusReviewDialog from '../components/CensusReviewDialog.vue'

const api = vi.hoisted(() => ({ getCensusReview: vi.fn(), decideCensusReview: vi.fn() }))
vi.mock('@/api/modules/census', () => api)
vi.mock('@/utils/session', () => ({ hasPermission: () => true }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'synthetic', sessionEpoch: 1 }) }))

it('普查来源更换后丢弃旧请求，使用新记录版本提交复核', async () => {
  let finish!: (value: unknown) => void
  const response = (revision: number) => ({ data: { revision, events: [], writable: true, reviewable: true, status: 'OPEN' } })
  api.getCensusReview.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve })).mockResolvedValue(response(7))
  api.decideCensusReview.mockResolvedValue({ data: { revision: 8 } })
  const target = { kind: 'SCAN' as const, job: '1', entity: '2' }
  const wrapper = shallowMount(CensusReviewDialog, { props: { target } })
  try {
    const next = { ...target, entity: '3' }
    await wrapper.setProps({ target: next })
    await flushPromises()
    expect(api.getCensusReview.mock.calls[0][2].aborted).toBe(true)
    finish(response(2))
    await flushPromises()
    await (wrapper.vm as unknown as { decide: (action: string) => Promise<void> }).decide('CONFIRM')
    expect(api.decideCensusReview).toHaveBeenCalledExactlyOnceWith(next, 7, 'CONFIRM')
    expect(api.getCensusReview).toHaveBeenCalledTimes(3)
  }
  finally { wrapper.unmount() }
})
