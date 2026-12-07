import { beforeEach, describe, expect, it, vi } from 'vitest'
import { runLogRetentionCleanup } from '../logs'

const http = vi.hoisted(() => ({ postRequest: vi.fn() }))
vi.mock('../../index', () => ({ ...http, default: {} }))

beforeEach(() => vi.resetAllMocks())

describe('log retention cleanup transport', () => {
  it('preserves skipped results and does not turn an unknown count into confirmed zero', async () => {
    const payload = { code: 200, data: { skipped: true, success: false, deleted: 0, remainingOlderThanCutoff: 0, remainingCountKnown: false } }
    http.postRequest.mockResolvedValueOnce(payload)
    expect(await runLogRetentionCleanup()).toBe(payload)
    expect(http.postRequest).toHaveBeenCalledExactlyOnceWith('/api/v1/logs/retention/cleanup', null, { params: undefined, retry: false })
  })

  it('passes the exact cutoff and explicitly disables automatic replay', async () => {
    const params = { cutoff: '2026-01-01T00:00:00' }
    const payload = { code: 200, data: { success: false, deleted: 100, batches: 1, deletionOutcomeUncertain: true, remainingCountKnown: false, remainingOlderThanCutoff: 0 } }
    http.postRequest.mockResolvedValueOnce(payload)
    expect(await runLogRetentionCleanup(params)).toBe(payload)
    expect(http.postRequest).toHaveBeenCalledExactlyOnceWith('/api/v1/logs/retention/cleanup', null, { params, retry: false })
  })
})
