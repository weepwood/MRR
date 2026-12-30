import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import CensusWorkbench from './CensusWorkbench.vue'

const api = vi.hoisted(() => ({
  advanceCensusJob: vi.fn(),
  createCensusJob: vi.fn(),
  getCensusIssues: vi.fn(),
  getCensusMatrix: vi.fn(),
  getCensusSummary: vi.fn(),
  listCensusJobs: vi.fn(),
  transitionCensusJob: vi.fn(),
}))
const user = reactive({ token: 'synthetic', sessionEpoch: 1 })
const nonce = vi.hoisted(() => vi.fn())
vi.mock('@/api/modules/census', () => api)
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))
vi.mock('@/utils/session', () => ({ hasPermission: () => true }))
vi.mock('@/utils/external-archive-signature', () => ({ createRequestNonce: nonce }))
const job = { id: '7', status: 'READY', processed: 10, total: 20, revision: '1' }
const head = { ...job, revision: '2', processed: 12 }
const empty = { data: { rows: [], nextCursor: null } }
interface State {
  current?: typeof job
  selected?: typeof job
  jobs: typeof job[]
  rows: unknown[]
  from: string
  to: string
  commandError: string
  kind: string
  automatic: boolean
  progress: number
  denied: boolean
  detailError: boolean
  listError: boolean
  createOpen: boolean
  loadDetail: (page?: number) => Promise<void>
  loadJobs: (page?: number) => Promise<void>
  refresh: () => void
  create: () => Promise<void>
  openCreate: () => void
  command: (action: string) => Promise<void>
}
let wrapper: ReturnType<typeof shallowMount>
let state: State
async function render(active = true) {
  wrapper = shallowMount(CensusWorkbench, {
    props: { active },
    global: {
      stubs: {
        MrrSectionCard: { template: '<section><slot name="actions" /><slot /></section>' },
        MrrMetricCard: true,
        ElButton: true,
        ElSegmented: true,
        ElAlert: true,
        ElTable: true,
        ElTableColumn: true,
        ElInput: true,
        ElSelect: true,
        ElOption: true,
        ElProgress: true,
        ElCheckbox: true,
      },
    },
  })
  state = wrapper.vm as unknown as State
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  nonce.mockReturnValueOnce('one').mockReturnValue('two')
  api.listCensusJobs.mockResolvedValue({ data: { rows: [job], nextCursor: 'jobs' } })
  api.getCensusSummary.mockResolvedValue({ data: { job: head, categories: [] } })
  api.getCensusMatrix.mockResolvedValue({ data: { rows: [{ id: '1' }], nextCursor: 'rows' } })
  api.getCensusIssues.mockResolvedValue(empty)
})
afterEach(() => wrapper.unmount())

it('fetches only when active and uses independent opaque cursors for jobs and rows', async () => {
  await render(false)
  expect(api.listCensusJobs).not.toHaveBeenCalled()
  await wrapper.setProps({ active: true })
  await flushPromises()
  expect(state.selected).toMatchObject(head)
  expect(state.progress).toBe(60)
  await state.loadDetail(2)
  expect(api.getCensusMatrix.mock.calls[1].slice(0, 3)).toEqual(['7', 'ALL', 'rows'])
  api.listCensusJobs.mockResolvedValueOnce(empty)
  await state.loadJobs(2)
  expect(api.listCensusJobs.mock.calls[1][1]).toBe('jobs')
  expect(state.selected).toBeUndefined()
  expect(state.rows).toEqual([])
})

it('honors an access denial even if a transport failure arrives first', async () => {
  api.getCensusMatrix.mockRejectedValueOnce(new Error('offline'))
  api.getCensusSummary.mockRejectedValueOnce({ response: { data: { code: 403 } } })
  await render()
  expect(state.denied).toBe(true)
  expect(state.jobs).toEqual([])
  await state.loadJobs()
  expect(api.listCensusJobs).toHaveBeenCalledTimes(1)
  state.refresh()
  await flushPromises()
  expect(state.selected).toMatchObject(head)
  expect(state.denied).toBe(false)
})

it('discards stale details when the page deactivates and clears draft parameters on account change', async () => {
  let resolve!: (value: unknown) => void
  api.getCensusMatrix.mockImplementationOnce(() => new Promise((done) => { resolve = done }))
  await render()
  state.from = '345'
  state.to = '567'
  state.automatic = true
  await wrapper.setProps({ active: false })
  expect(api.getCensusMatrix.mock.calls[0][3].aborted).toBe(true)
  resolve({ data: { rows: [{ id: 'late' }] } })
  await flushPromises()
  expect(state.rows).toEqual([])
  user.sessionEpoch++
  expect([state.from, state.to, state.automatic]).toEqual(['', '', false])
})

it('rejects invalid ranges and preserves exact 64-bit boundaries and retry identity', async () => {
  await render()
  state.openCreate()
  for (const [from, to] of [['0', '1'], ['2', '1'], ['1', '100001'], ['2', '9223372036854775808']]) {
    state.from = from
    state.to = to
    await state.create()
    expect(state.commandError).toContain('区间')
  }
  expect(api.createCensusJob).not.toHaveBeenCalled()
  state.from = '9223372036854675808'
  state.to = '9223372036854775807'
  api.createCensusJob.mockRejectedValueOnce(new Error('offline')).mockResolvedValue({ data: job })
  await state.create()
  expect(state.createOpen).toBe(true)
  await state.create()
  expect(state.createOpen).toBe(false)
  expect(api.createCensusJob.mock.calls[0]).toEqual(['SHELF', {
    from: state.from,
    to: state.to,
    automatic: false,
    creationKey: 'one',
  }])
  expect(api.createCensusJob.mock.calls[1]).toEqual(api.createCensusJob.mock.calls[0])
  await state.create()
  expect(api.createCensusJob.mock.calls[2][1].creationKey).toBe('two')
})

it('uses the latest revision, refreshes after a failed command and clears state on rejection', async () => {
  await render()
  api.advanceCensusJob.mockRejectedValueOnce(new Error('network'))
  await state.command('ADVANCE')
  expect(api.advanceCensusJob).toHaveBeenCalledWith('SHELF', '7', '2')
  expect(api.listCensusJobs).toHaveBeenCalledTimes(2)
  api.transitionCensusJob.mockRejectedValueOnce({ code: 'FORBIDDEN' })
  await state.command('PAUSE')
  expect(api.transitionCensusJob).toHaveBeenCalledWith('SHELF', '7', 'PAUSE', '2')
  expect(state.denied).toBe(true)
  expect(state.current).toBeUndefined()
})

it('rejects inconsistent summaries, missing pages and responses from the previous census mode', async () => {
  api.getCensusSummary.mockResolvedValueOnce({ data: { job: { ...head, id: '8' }, categories: [] } })
  await render()
  expect(state.detailError).toBe(true)
  expect(state.rows).toEqual([])
  api.listCensusJobs.mockResolvedValueOnce({})
  await state.loadJobs()
  expect(state.listError).toBe(true)
  state.kind = 'SCAN'
  await flushPromises()
  expect(api.getCensusIssues).toHaveBeenCalledOnce()
  expect(state.listError).toBe(false)
})
