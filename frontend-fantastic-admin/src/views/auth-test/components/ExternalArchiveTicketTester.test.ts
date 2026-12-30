import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import TicketTester from './ExternalArchiveTicketTester.vue'

const send = vi.hoisted(() => vi.fn())
const sign = vi.hoisted(() => vi.fn())
const messages = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }))
vi.mock('@/api/modules/auth-test', () => ({ executeAuthTestRequest: send }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'session-fixture', sessionEpoch: 1 }) }))
vi.mock('@/utils/external-archive-signature', () => ({
  createRequestNonce: () => 'nonce-fixture',
  createExternalArchiveSignature: sign,
}))
vi.mock('element-plus', () => ({ ElMessage: messages }))
vi.mock('@/utils/copy-text', () => ({ copyText: vi.fn() }))

const client = { enabled: true, secretConfigured: true, allowedIps: [], requestIpAllowed: true, clientId: 'demo' }
const status = {
  enabled: true,
  requestIp: '127.0.0.1',
  ticketTtlSeconds: 60,
  sessionTtlSeconds: 120,
  timestampToleranceSeconds: 30,
  maxArchivesPerTicket: 10,
  clients: [client],
}
const snapshot = { status: 200, durationMs: 12, data: { data: status } }
interface State {
  form: {
    externalUserId: string
    clientId: string
    secret: string
    history: boolean
    allowDownload: boolean
    sjh: string
    bah: string
    bahsText: string
    sjhsText: string
    archivesText: string
  }
  integrationStatusError: string
  rawBody: string
  signature: string
  launchUrl: string
  failureAdvice: string
  loading: boolean
  readiness: { ready: boolean }
  checkStatus: () => Promise<void>
  syncRawBody: () => boolean
  signOnly: () => Promise<void>
  refreshTimestampAndNonce: () => void
  sendTicket: () => Promise<void>
}

let wrapper: ReturnType<typeof shallowMount>
let state: State
beforeEach(async () => {
  vi.resetAllMocks()
  send.mockResolvedValue(snapshot)
  sign.mockResolvedValue({ signature: 'stub-value', canonicalText: 'text', bodyHash: 'stub' })
  wrapper = shallowMount(TicketTester, {
    global: {
      stubs: {
        MrrSectionCard: { template: '<section><slot name="actions"/><slot/></section>' },
        ElButton: true,
        ElAlert: true,
        ElForm: true,
        ElFormItem: true,
        ElInput: true,
        ElTable: true,
        ElTableColumn: true,
        ElSelect: true,
        ElOption: true,
        ElSwitch: true,
      },
    },
  })
  state = wrapper.vm as unknown as State
  await flushPromises()
})
afterEach(() => wrapper.unmount())

it('selects a known client and never sends a ticket while configuration is unavailable', async () => {
  expect(state.form.clientId).toBe('demo')
  expect(state.readiness.ready).toBe(false)
  await state.sendTicket()
  expect(send).toHaveBeenCalledOnce()
  expect(sign).not.toHaveBeenCalled()
  expect(state.failureAdvice).not.toBe('')
})

it.each([[403, '权限'], [500, '重试'], [200, '不完整']] as const)('rejects an unsuccessful or incomplete status %s', async (code, expected) => {
  send.mockResolvedValueOnce({ status: code, data: {} })
  await state.checkStatus()
  expect(state.integrationStatusError).toContain(expected)
  expect(state.readiness.ready).toBe(false)
  await state.checkStatus()
  expect(state.integrationStatusError).toBe('')
})

it('rejects malformed input and normalizes lists and paired selectors without losing leading zeros', () => {
  expect(state.syncRawBody()).toBe(false)
  state.form.archivesText = 'A:01\nmissing'
  expect(state.syncRawBody()).toBe(false)
  expect(messages.error).toHaveBeenLastCalledWith(expect.stringContaining('第 2 行'))
  Object.assign(state.form, {
    externalUserId: ' operator ',
    bah: 'A',
    sjh: '01',
    bahsText: 'A，B',
    sjhsText: '01, 02',
    archivesText: 'A:01\nB：02',
  })
  expect(state.syncRawBody()).toBe(true)
  expect(JSON.parse(state.rawBody)).toEqual({
    externalUserId: 'operator',
    allowDownload: false,
    bah: 'A',
    sjh: '01',
    bahs: ['A', 'B'],
    sjhs: ['01', '02'],
    archives: [{ bah: 'A', sjh: '01' }, { bah: 'B', sjh: '02' }],
  })
})

it('limits history to read-only scope and invalidates stale request material when the selection changes', async () => {
  Object.assign(state.form, { allowDownload: true, bah: 'A', sjh: '123', secret: 'test-only-value' })
  await state.signOnly()
  expect(state.signature).toBe('stub-value')
  state.form.history = true
  expect(state.form.allowDownload).toBe(false)
  expect([state.rawBody, state.signature, state.launchUrl]).toEqual(['', '', ''])
  state.form.sjh = '0000'
  expect(state.syncRawBody()).toBe(false)
  state.form.sjh = '0001'
  expect(state.syncRawBody()).toBe(true)
  expect(JSON.parse(state.rawBody)).toEqual({
    externalUserId: state.form.externalUserId,
    scope: 'HISTORY',
    sjh: '0001',
    allowDownload: false,
  })
  state.form.externalUserId = 'next'
  expect(state.rawBody).toBe('')
})

it('sends the prepared body unchanged and keeps response contents out of displayed history', async () => {
  Object.assign(state.form, { bah: 'A', secret: 'test-only-value' })
  send.mockResolvedValueOnce({ status: 201, durationMs: 9, data: { data: { launchUrl: '/synthetic' } } })
  await state.sendTicket()
  expect(send.mock.calls.at(-1)![0]).toMatchObject({ method: 'POST', rawBody: sign.mock.calls[0][0].rawBody })
  expect(state.launchUrl).toBe('/synthetic')
  const entry = wrapper.emitted('record')!.at(-1)![0]
  expect(entry).toEqual({ method: 'POST', status: 201, durationMs: 9, name: '外部访问票据', path: '/api/v1/integration/archive/tickets' })
  state.refreshTimestampAndNonce()
  expect(state.signature).toBe('')
})

it('refreshes status after a service outage and recovers the loading indicator on transport failure', async () => {
  Object.assign(state.form, { bah: 'A', secret: 'test-only-value' })
  send.mockResolvedValueOnce({ status: 503, data: {} })
  await state.sendTicket()
  expect(send.mock.calls.map(([request]) => request.method)).toEqual(['GET', 'POST', 'GET'])
  expect(state.failureAdvice).not.toBe('')
  send.mockRejectedValueOnce(new Error('offline'))
  await state.sendTicket()
  expect(state.loading).toBe(false)
  expect(state.launchUrl).toBe('')
  expect(state.failureAdvice).toBe('offline')
})
