import { beforeEach, expect, it, vi } from 'vitest'
import { deleteRequest, getRequest, postRequest } from '@/api'
import { deleteArchiveBoxRecord, getArchiveBoxGroups, getArchiveBoxRecords, getArchiveBoxSummary, lookupArchiveBoxes } from '../archive-boxes'
import { getMissingIdCardPatients, getPatientAnalyticsSummary, getPatientMultiRecordGroups, getPatients } from '../patients'

vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'synthetic-session', sessionEpoch: 1 }) }))
vi.mock('@/api', () => ({ deleteRequest: vi.fn(), getRequest: vi.fn(), postRequest: vi.fn(), default: {} }))

const origin = { authOriginToken: 'synthetic-session', authOriginEpoch: 1, authSessionToken: 'synthetic-session' }

beforeEach(() => { vi.clearAllMocks() })

it('五个分页入口将取消信号交给传输层，不混入查询参数或请求体', () => {
  const { signal } = new AbortController()
  const page = { page: 2, size: 20 }
  getPatients({ ...page, keyword: 'synthetic' }, signal)
  getMissingIdCardPatients(page, signal)
  getPatientMultiRecordGroups({ ...page, includeSuspected: false }, signal)
  getArchiveBoxRecords(page, signal)
  getArchiveBoxGroups(page, signal)

  expect(postRequest).toHaveBeenCalledExactlyOnceWith('/api/v1/patients/query', { page: 2, size: 20, keyword: 'synthetic' }, { signal, ...origin })
  expect(vi.mocked(getRequest).mock.calls).toEqual([
    ['/api/v1/patients/analytics/missing-idcard', { params: { page: 2, size: 20 }, signal }],
    ['/api/v1/patients/analytics/multi-record-groups', { params: { page: 2, size: 20, includeSuspected: false }, signal }],
    ['/api/v1/archive-box-records', { ...origin, params: { page: 2, size: 20 }, signal }],
    ['/api/v1/archive-box-records/boxes', { ...origin, params: { page: 2, size: 20 }, signal }],
  ])
  for (const [, config] of vi.mocked(getRequest).mock.calls) { expect(config?.signal).toBe(signal) }
  expect(vi.mocked(postRequest).mock.calls[0][2]?.signal).toBe(signal)
})

it('两类摘要将相同的取消信号传递给请求层', () => {
  const { signal } = new AbortController()
  getPatientAnalyticsSummary(2026, signal)
  getArchiveBoxSummary(signal)
  expect(vi.mocked(getRequest).mock.calls).toEqual([
    ['/api/v1/patients/analytics/summary', { params: { year: 2026 }, signal }],
    ['/api/v1/archive-box-records/summary', { ...origin, signal }],
  ])
  for (const [, config] of vi.mocked(getRequest).mock.calls) { expect(config?.signal).toBe(signal) }
})

it('批量查档、输出与删除绑定发起时的会话并保留版本和取消信号', () => {
  const { signal } = new AbortController()
  const items = [{ sjh: '001' }]
  lookupArchiveBoxes(items, false, signal)
  lookupArchiveBoxes(items, true, signal)
  deleteArchiveBoxRecord(1, 'v1')
  const config = { ...origin, signal, retry: false, skipGlobalError: true }
  expect(vi.mocked(postRequest).mock.calls).toEqual([
    ['/api/v1/archive-box-records/batch-lookup', { items }, config],
    ['/api/v1/archive-box-records/batch-lookup/export', { items }, config],
  ])
  expect(deleteRequest).toHaveBeenCalledExactlyOnceWith('/api/v1/archive-box-records/1', { ...origin, headers: { 'X-Record-Version': 'v1' } })
})
