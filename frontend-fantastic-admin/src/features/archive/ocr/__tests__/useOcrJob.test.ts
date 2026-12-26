import { flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { effectScope } from 'vue'

const getJob = vi.hoisted(() => vi.fn())
vi.mock('@/api/modules/ocr', () => ({ getOcrJob: getJob }))

describe('oCR task polling', () => {
  afterEach(() => { vi.useRealTimers(); vi.clearAllMocks() })

  it('临时失败继续查询，访问拒绝清空进度并停止重试', async () => {
    const { useOcrJob } = await import('../useOcrJob')
    vi.useFakeTimers()
    getJob.mockResolvedValueOnce({ data: { id: 'job', archiveId: 1, status: 'RUNNING' } })
      .mockRejectedValueOnce(new Error('offline'))
      .mockRejectedValueOnce({ response: { status: 403 } })
    const scope = effectScope()
    try {
      const poll = scope.run(() => useOcrJob())!
      poll.follow('job', 1)
      await flushPromises()
      await vi.advanceTimersByTimeAsync(3000)
      expect(poll.tracking.value).toBe(true)
      expect(poll.job.value?.id).toBe('job')
      await vi.advanceTimersByTimeAsync(3000)
      expect(poll.job.value).toBeNull()
      expect(poll.tracking.value).toBe(false)
      await vi.advanceTimersByTimeAsync(12000)
      expect(getJob).toHaveBeenCalledTimes(3)
    }
    finally { scope.stop() }
  })

  it('未知任务状态不能持续轮询或被当成正常终态', async () => {
    const { useOcrJob } = await import('../useOcrJob')
    getJob.mockResolvedValueOnce({ data: { id: 'job', archiveId: 1, status: 'UNKNOWN' } })
    const scope = effectScope()
    try {
      const poll = scope.run(() => useOcrJob())!
      poll.follow('job', 1)
      await flushPromises()
      expect(poll.job.value).toBeNull()
      expect(poll.tracking.value).toBe(false)
      expect(poll.error.value).toContain('状态')
    }
    finally { scope.stop() }
  })

  it('rejects wrong job or archive and stops polling until explicit refresh', async () => {
    const { useOcrJob } = await import('../useOcrJob')
    vi.useFakeTimers()
    getJob.mockResolvedValueOnce({ data: { id: 'other', archiveId: 1, status: 'RUNNING' } })
      .mockResolvedValueOnce({ data: { id: 'current', archiveId: 2, status: 'RUNNING' } })
      .mockResolvedValueOnce({ data: { id: 'current', archiveId: 1, status: 'SUCCESS' } })
    const scope = effectScope()
    const poll = scope.run(() => useOcrJob())!
    poll.follow('current', 1)
    expect(poll.tracking.value).toBe(true)
    await flushPromises()
    expect(poll.job.value).toBeNull()
    expect(poll.tracking.value).toBe(false)
    expect(poll.error.value).toContain('任务身份不一致')
    await vi.advanceTimersByTimeAsync(10000)
    expect(getJob).toHaveBeenCalledTimes(1)
    poll.follow('current', 1)
    await flushPromises()
    expect(poll.job.value).toBeNull()
    poll.follow('current', 1)
    await flushPromises()
    expect(poll.job.value?.archiveId).toBe(1)
    expect(poll.tracking.value).toBe(false)
    scope.stop()
  })

  it('aborts reads on page visibility change and disposal without accepting stale jobs', async () => {
    const { useOcrJob } = await import('../useOcrJob')
    let hidden = false
    const original = Object.getOwnPropertyDescriptor(document, 'hidden')
    Object.defineProperty(document, 'hidden', { configurable: true, get: () => hidden })
    let resolveOld!: (value: unknown) => void
    getJob.mockReturnValueOnce(new Promise((resolve) => { resolveOld = resolve }))
    getJob.mockReturnValueOnce(new Promise(() => {}))
    const scope = effectScope()
    try {
      const poll = scope.run(() => useOcrJob())!
      poll.follow('current', 1)
      const old = getJob.mock.lastCall?.[1] as AbortSignal
      hidden = true
      document.dispatchEvent(new Event('visibilitychange'))
      expect(old.aborted).toBe(true)
      hidden = false
      document.dispatchEvent(new Event('visibilitychange'))
      const current = getJob.mock.lastCall?.[1] as AbortSignal
      expect(current).not.toBe(old)
      resolveOld({ data: { id: 'current', archiveId: 1, status: 'SUCCESS' } })
      await flushPromises()
      expect(poll.job.value).toBeNull()
      scope.stop()
      expect(current.aborted).toBe(true)
    }
    finally {
      scope.stop()
      if (original) { Object.defineProperty(document, 'hidden', original) }
      else { Reflect.deleteProperty(document, 'hidden') }
    }
  })

  it('stops requesting when finished and discards an obsolete response', async () => {
    const { useOcrJob } = await import('../useOcrJob')
    vi.useFakeTimers()
    let resolveOld: (value: unknown) => void = () => {}
    getJob.mockReturnValueOnce(new Promise((resolve) => { resolveOld = resolve }))
    getJob.mockResolvedValue({ data: { id: 'new', status: 'SUCCESS' } })
    const scope = effectScope()
    const poll = scope.run(() => useOcrJob())!
    poll.follow('old')
    const signal = getJob.mock.lastCall?.[1] as AbortSignal
    poll.follow('new')
    expect(signal.aborted).toBe(true)
    await flushPromises()
    resolveOld({ data: { id: 'old', status: 'RUNNING' } })
    await flushPromises()
    await vi.advanceTimersByTimeAsync(10000)
    expect(poll.job.value?.id).toBe('new')
    expect(getJob).toHaveBeenCalledTimes(2)
    scope.stop()
  })

  it('恢复可见后同任务迟到拒绝仍须停止轮询', async () => {
    const { useOcrJob } = await import('../useOcrJob')
    let reject!: (cause: unknown) => void
    getJob.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
      .mockResolvedValueOnce({ data: { id: 'job', archiveId: 1, status: 'RUNNING' } })
    const scope = effectScope()
    const denied = vi.fn()
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    try {
      const poll = scope.run(() => useOcrJob(denied))!
      poll.follow('job', 1)
      hidden.mockReturnValue(true)
      document.dispatchEvent(new Event('visibilitychange'))
      hidden.mockReturnValue(false)
      document.dispatchEvent(new Event('visibilitychange'))
      await flushPromises()
      expect(poll.tracking.value).toBe(true)
      reject({ code: 403 })
      await flushPromises()
      expect(denied).toHaveBeenCalledOnce()
      expect(poll.job.value).toBeNull()
      expect(poll.tracking.value).toBe(false)
    }
    finally { scope.stop(); hidden.mockRestore() }
  })
})
