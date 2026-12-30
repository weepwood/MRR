import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, reactive, ref } from 'vue'
import { setArchiveAccessMode } from '@/utils/archive-access-mode'
import { ArchiveFileRecoveryError } from '../../utils/resumable-export-download'
import { useArchiveExportJob } from '../useArchiveExportJob'
import { useArchiveSelectedZip } from '../useArchiveSelectedZip'

const user = reactive({ token: 'synthetic', sessionEpoch: 1, isSessionVerified: true, profile: { roleCode: 'OPERATOR' }, permissions: ['record:read', 'record:download', 'record:pdf:export'], sharedSessionIsCurrent: () => true, refreshOutputPermissions: async () => true })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))
const api = vi.hoisted(() => ({
  createArchiveExportJob: vi.fn(),
  getArchiveExportJob: vi.fn(),
  cancelArchiveExportJob: vi.fn(),
  downloadArchiveExportJob: vi.fn(),
}))

const message = vi.hoisted(() => ({
  error: vi.fn(),
  info: vi.fn(),
  warning: vi.fn(),
  success: vi.fn(),
}))

const exportDownload = vi.hoisted(() => ({
  downloadExportJobToBrowser: vi.fn(),
  downloadExportJobWithResume: vi.fn(),
}))

vi.mock('@/api/modules/archive-export', () => api)
vi.mock('element-plus', () => ({ ElMessage: message }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => true }) }))
vi.mock('../../utils/resumable-export-download', async importOriginal => ({
  ...await importOriginal<typeof import('../../utils/resumable-export-download')>(),
  ...exportDownload,
}))

function job(id: string, status: 'PENDING' | 'PROCESSING' | 'SUCCESS' | 'CANCELLED', format: 'PDF' | 'ZIP' = 'PDF') {
  return {
    id,
    format,
    scope: 'SELECTED_IMAGES' as const,
    status,
    plannedCount: format === 'ZIP' ? 1 : 2,
    processedCount: status === 'SUCCESS' || status === 'CANCELLED' ? 2 : 0,
    failedCount: 0,
    estimatedBytes: 1024,
    outputBytes: status === 'SUCCESS' ? 900 : 0,
    cancelRequested: status === 'CANCELLED',
  }
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((done) => {
    resolve = done
  })
  return { promise, resolve }
}

beforeEach(() => {
  user.token = 'synthetic'
  user.sessionEpoch = 1
  user.permissions = ['record:read', 'record:download', 'record:pdf:export']
  user.sharedSessionIsCurrent = () => true
})

describe('useArchiveExportJob', () => {
  it('选择变化后取消迟到创建的选中ZIP，不恢复旧任务或启动下载', async () => {
    const pending = deferred<{ data: ReturnType<typeof job> }>()
    api.createArchiveExportJob.mockReturnValue(pending.promise)
    api.cancelArchiveExportJob.mockResolvedValue({ data: job('old-selection', 'CANCELLED') })
    const selection = ref([{ id: 1, bah: '123' }])
    const scope = effectScope()
    const task = scope.run(() => useArchiveSelectedZip(selection))!
    const creating = task.start()
    selection.value = [{ id: 2, bah: '123' }]
    pending.resolve({ data: job('old-selection', 'PENDING', 'ZIP') })
    await creating
    expect(task.job.value).toBeNull()
    expect(api.cancelArchiveExportJob).toHaveBeenCalledWith('old-selection')
    expect(api.getArchiveExportJob).not.toHaveBeenCalled()
    expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
    scope.stop()
  })
  beforeEach(() => {
    vi.useFakeTimers()
    vi.resetAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('回执丢失后手动重试沿用同一键，找回任务只交付一次，明确重建换键', async () => {
    const task = useArchiveExportJob()
    const input = { format: 'PDF' as const, bah: '0012', sjh: '19', ids: [1, 2] }
    api.createArchiveExportJob
      .mockRejectedValueOnce(new Error('response lost'))
      .mockRejectedValueOnce({ response: { status: 504 } })
      .mockResolvedValueOnce({ data: job('found', 'PENDING') })
      .mockResolvedValueOnce({ data: job('new', 'PENDING') })
    api.getArchiveExportJob.mockResolvedValue({ data: job('found', 'SUCCESS') })

    await expect(task.start(input)).rejects.toThrow('response lost')
    await vi.advanceTimersByTimeAsync(10000)
    expect(api.createArchiveExportJob).toHaveBeenCalledTimes(1)
    await expect(task.start(input)).rejects.toMatchObject({ response: { status: 504 } })
    const retry = task.start({ ...input, ids: ['1', '2'] })
    expect(await task.start(input)).toBeNull()
    await retry
    const key = api.createArchiveExportJob.mock.calls[0][0].idempotencyKey
    expect(key).toMatch(/^pdf:.+/)
    expect(api.createArchiveExportJob.mock.calls.map(([r]) => r.idempotencyKey)).toEqual([key, key, key])
    await vi.advanceTimersByTimeAsync(10000)
    expect(api.getArchiveExportJob).toHaveBeenCalledExactlyOnceWith('found')
    expect(exportDownload.downloadExportJobToBrowser).toHaveBeenCalledTimes(1)
    await task.start(input)
    expect(api.createArchiveExportJob.mock.calls[3][0].idempotencyKey).not.toBe(key)
    expect(task.job.value?.id).toBe('new')
  })

  it('创建缺少编号时停止轮询且不取消，原键找回已完成任务后仅手动下载', async () => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    const input = { format: 'PDF' as const, ids: [1, 2] }
    api.createArchiveExportJob.mockResolvedValueOnce({ data: { ...job('current', 'PROCESSING'), id: undefined } })
      .mockResolvedValueOnce({ data: job('found', 'SUCCESS') })
    try {
      await expect(task.start(input)).rejects.toThrow('导出任务编号')
      expect(task.job.value).toBeNull()
      expect(task.creating.value).toBe(false)
      await vi.advanceTimersByTimeAsync(500)
      expect(api.getArchiveExportJob).not.toHaveBeenCalled()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
      await task.start(input)
      expect(api.createArchiveExportJob.mock.calls[1][0]).toEqual(api.createArchiveExportJob.mock.calls[0][0])
      expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
      await task.download()
      expect(exportDownload.downloadExportJobWithResume).toHaveBeenCalledTimes(1)
    }
    finally { scope.stop() }
  })

  it('确认前更换病案、住院号、格式、范围、顺序或选页均不沿用原键，显式键优先', async () => {
    const task = useArchiveExportJob()
    const request = { format: 'ZIP' as const, bah: '0012', sjh: '34', ids: [1, 2] }
    api.createArchiveExportJob.mockRejectedValue({ code: 503 })
    const variants = [
      { bah: '12' },
      { sjh: '35' },
      { format: 'PDF' as const },
      { ids: [] },
      { ids: [2, 1] },
      { ids: [1, 3] },
      { idempotencyKey: 'caller-key' },
    ]
    for (const change of variants) {
      await expect(task.start(request)).rejects.toMatchObject({ code: 503 })
      await expect(task.start({ ...request, ...change })).rejects.toMatchObject({ code: 503 })
    }
    const keys = api.createArchiveExportJob.mock.calls.map(([r]) => r.idempotencyKey)
    expect(new Set(keys).size).toBe(keys.length)
    expect(keys.at(-1)).toBe('caller-key')
  })

  it.each(['discard', 'dismiss', 'denied', 'conflict', 'invalid'])('创建结果未知后 %s 清除重试凭据', async (reset) => {
    const task = useArchiveExportJob()
    const input = { format: 'ZIP' as const, bah: '0012', ids: [1] }
    api.createArchiveExportJob.mockRejectedValueOnce({ code: 503 })
    await expect(task.start(input)).rejects.toMatchObject({ code: 503 })
    if (reset === 'discard') { await task.discard() }
    else if (reset === 'dismiss') { task.dismiss() }
    else {
      const error = reset === 'denied' ? { code: 403 } : reset === 'conflict' ? { response: { status: 409 } } : { code: 400 }
      api.createArchiveExportJob.mockRejectedValueOnce(error)
      await expect(task.start(input)).rejects.toBe(error)
      expect(api.createArchiveExportJob.mock.calls[1][0]).toEqual(api.createArchiveExportJob.mock.calls[0][0])
    }
    api.createArchiveExportJob.mockResolvedValueOnce({ data: job('fresh', 'SUCCESS', 'ZIP') })
    await task.start(input)
    const keys = api.createArchiveExportJob.mock.calls.map(([r]) => r.idempotencyKey)
    expect(keys.at(-1)).not.toBe(keys[0])
  })

  it.each([408, 429, 502, 503, 504, 'ERR_NETWORK', 'ECONNABORTED', 'ETIMEDOUT'])('暂时中断 %s 只重查原任务，重复点击不重复创建或读取', async (reason) => {
    const task = useArchiveExportJob('PDF')
    const polling = deferred<{ data: ReturnType<typeof job> }>()
    api.createArchiveExportJob.mockResolvedValueOnce({ data: job('resume', 'PENDING') })
    api.getArchiveExportJob.mockRejectedValueOnce(typeof reason === 'number'
      ? { isAxiosError: true, response: { status: reason } }
      : { isAxiosError: true, code: reason })
      .mockReturnValueOnce(polling.promise)
    await task.start({ format: 'PDF', ids: [1, 2] })
    await vi.advanceTimersByTimeAsync(10000)
    expect(task.pollIssue.value).toEqual({ id: 'resume', retryable: true })
    expect(api.getArchiveExportJob).toHaveBeenCalledTimes(1)
    await task.retryStatus('other')
    expect(api.getArchiveExportJob).toHaveBeenCalledTimes(1)
    const retry = task.retryStatus('resume')
    await task.retryStatus('resume')
    expect(api.getArchiveExportJob.mock.calls).toEqual([['resume'], ['resume']])
    expect(api.createArchiveExportJob).toHaveBeenCalledOnce()
    polling.resolve({ data: job('resume', 'SUCCESS') })
    await retry
    await task.retryStatus('resume')
    expect(task.job.value?.status).toBe('SUCCESS')
    expect(task.pollIssue.value).toBeNull()
    expect(exportDownload.downloadExportJobToBrowser).toHaveBeenCalledTimes(1)
    expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
  })

  it.each(['cancel', 'dismiss', 'discard', 'dispose'])('手动恢复在途时 %s 不恢复旧任务或自动交付', async (action) => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    const polling = deferred<{ data: ReturnType<typeof job> }>()
    api.createArchiveExportJob.mockResolvedValueOnce({ data: job('resume', 'PENDING') })
    api.getArchiveExportJob.mockRejectedValueOnce({ isAxiosError: true, code: 'ERR_NETWORK' }).mockReturnValueOnce(polling.promise)
    api.cancelArchiveExportJob.mockResolvedValue({ data: job('resume', 'CANCELLED') })
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      await vi.advanceTimersByTimeAsync(500)
      const retry = task.retryStatus('resume')
      if (action === 'cancel') { await task.cancel('resume') }
      if (action === 'dismiss') { task.dismiss() }
      if (action === 'discard') { await task.discard() }
      if (action === 'dispose') { scope.stop() }
      polling.resolve({ data: job('resume', 'SUCCESS') })
      await retry
      await task.retryStatus('resume')
      expect(task.pollIssue.value).toBeNull()
      expect(task.job.value?.status).not.toBe('SUCCESS')
      expect(api.getArchiveExportJob).toHaveBeenCalledTimes(2)
      expect(api.cancelArchiveExportJob).toHaveBeenCalledTimes(['cancel', 'discard'].includes(action) ? 1 : 0)
      expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it.each([
    { isAxiosError: true, response: { status: 400 } },
    { isAxiosError: true, response: { status: 404 } },
    { isAxiosError: true, response: { status: 410 } },
    { isAxiosError: true, code: 'ERR_CANCELED' },
    new Error('非网络错误'),
  ])('不可恢复的状态错误不提供重试 %#', async (error) => {
    const task = useArchiveExportJob('PDF')
    api.createArchiveExportJob.mockResolvedValueOnce({ data: job('known', 'PROCESSING') })
    api.getArchiveExportJob.mockRejectedValueOnce(error)
    await task.start({ format: 'PDF', ids: [1, 2] })
    await vi.advanceTimersByTimeAsync(500)
    await task.retryStatus('known')
    expect(task.pollIssue.value?.retryable).not.toBe(true)
    expect(api.getArchiveExportJob).toHaveBeenCalledOnce()
    expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
  })

  it('重复创建、恢复失败再恢复、撤权依次处理，不允许重新找回已撤销任务', async () => {
    const task = useArchiveExportJob('PDF')
    const request = { format: 'PDF' as const, ids: [1, 2] }
    const offline = { isAxiosError: true, code: 'ERR_NETWORK' }
    api.createArchiveExportJob.mockResolvedValueOnce({ data: job('known', 'PENDING') })
    api.getArchiveExportJob.mockRejectedValueOnce(offline).mockRejectedValueOnce(offline).mockRejectedValueOnce({ response: { status: 403 } })
    await Promise.all([task.start(request), task.start(request)])
    expect(await task.start(request)).toBeNull()
    await vi.advanceTimersByTimeAsync(500)
    expect(await task.start(request)).toBeNull()
    expect(api.createArchiveExportJob).toHaveBeenCalledOnce()
    await task.retryStatus('known')
    expect(task.pollIssue.value).toEqual({ id: 'known', retryable: true })
    await task.retryStatus('known')
    expect(task.job.value).toBeNull()
    expect(task.pollIssue.value).toBeNull()
    await task.retryStatus('known')
    expect(api.getArchiveExportJob).toHaveBeenCalledTimes(3)
    expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
  })

  it('离开内部模式后迟到的 ZIP 创建回执不得轮询或跨会话取消', async () => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('ZIP'))!
    const creation = deferred<unknown>()
    api.createArchiveExportJob.mockReturnValueOnce(creation.promise)
    try {
      const pending = task.start({ format: 'ZIP', ids: [1] })
      setArchiveAccessMode('external-ticket')
      setArchiveAccessMode('internal')
      creation.resolve({ data: job('old', 'PROCESSING', 'ZIP') })
      await pending
      await vi.advanceTimersByTimeAsync(1000)
      expect(task.job.value).toBeNull()
      expect(api.getArchiveExportJob).not.toHaveBeenCalled()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
    }
    finally {
      scope.stop()
      setArchiveAccessMode('internal')
    }
  })

  it.each(['poll', 'cancel'])('整档 %s 回执的页数改变时保留原计划且不下载', async (phase) => {
    const initial = { ...job('whole', 'PENDING', 'ZIP'), scope: 'WHOLE_ARCHIVE', plannedCount: 1000 }
    api.createArchiveExportJob.mockResolvedValueOnce({ data: initial })
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('ZIP'))!
    try {
      await task.start({ format: 'ZIP', bah: '123' })
      if (phase === 'poll') {
        api.getArchiveExportJob.mockResolvedValueOnce({ data: { ...initial, status: 'SUCCESS', plannedCount: 1, processedCount: 1, outputBytes: 900 } })
        await vi.advanceTimersByTimeAsync(500)
        expect(task.pollIssue.value).toEqual({ id: 'whole', retryable: false })
      }
      else {
        api.cancelArchiveExportJob.mockResolvedValueOnce({ data: { ...initial, status: 'CANCELLED', plannedCount: 1, cancelRequested: true } })
        await task.cancel()
        expect(task.cancelling.value).toBe(false)
      }
      expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
      expect(task.job.value).toMatchObject({ status: 'PENDING', plannedCount: 1000 })
    }
    finally { scope.stop() }
  })

  it.each([true, false])('手动续传恢复失败时提示检查文件，按撤权状态清理任务 %s', async (denied) => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      api.createArchiveExportJob.mockResolvedValueOnce({ data: job('manual', 'SUCCESS') })
      await task.start({ format: 'PDF', ids: [1, 2] })
      exportDownload.downloadExportJobWithResume.mockRejectedValueOnce(new ArchiveFileRecoveryError(denied))
      await task.download()
      expect(task.job.value === null).toBe(denied)
      expect(task.downloading.value).toBe(false)
      expect(message.error).toHaveBeenCalledWith(expect.stringContaining('原文件恢复失败'))
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it.each(['auto', 'manual'])('下载 %s 遇来源冲突时撤下旧任务且不重建', async (phase) => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    const conflict = { response: { status: 409 } }
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    api.getArchiveExportJob.mockResolvedValue({ data: job('current', 'SUCCESS') })
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      if (phase === 'auto') { exportDownload.downloadExportJobToBrowser.mockRejectedValueOnce(conflict) }
      await vi.advanceTimersByTimeAsync(500)
      if (phase === 'manual') {
        exportDownload.downloadExportJobWithResume.mockRejectedValueOnce(conflict)
        await task.download()
      }
      expect(task.job.value).toBeNull()
      expect(message.warning).toHaveBeenCalledWith(expect.stringContaining('核实后重新导出'))
      expect(api.createArchiveExportJob).toHaveBeenCalledOnce()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it.each(['poll', 'cancel', 'auto', 'manual'])('导出 %s 被拒后撤下任务，不重试或跨会话取消', async (phase) => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    const denied = { response: { status: 403 } }
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    api.getArchiveExportJob.mockResolvedValue({ data: job('current', 'SUCCESS') })
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      if (phase === 'poll') { api.getArchiveExportJob.mockRejectedValueOnce(denied) }
      if (phase === 'auto') { exportDownload.downloadExportJobToBrowser.mockRejectedValueOnce(denied) }
      if (phase === 'cancel') {
        api.cancelArchiveExportJob.mockRejectedValueOnce(denied)
        await expect(task.cancel()).rejects.toBe(denied)
      }
      await vi.advanceTimersByTimeAsync(500)
      if (phase === 'manual') {
        exportDownload.downloadExportJobWithResume.mockRejectedValueOnce(denied)
        await task.download()
      }
      expect(task.job.value).toBeNull()
      expect(task.cancelling.value || task.downloading.value).toBe(false)
      await vi.advanceTimersByTimeAsync(5000)
      expect(api.getArchiveExportJob).toHaveBeenCalledTimes(phase === 'cancel' ? 0 : 1)
      expect(api.cancelArchiveExportJob).toHaveBeenCalledTimes(phase === 'cancel' ? 1 : 0)
    }
    finally { scope.stop() }
  })

  it.each([{ format: 'ZIP' }, { scope: 'WHOLE_ARCHIVE' }, { plannedCount: 3 }, { status: 'UNKNOWN' }])('拒绝不匹配的创建回执 %j', async (change) => {
    const task = useArchiveExportJob('PDF')
    api.createArchiveExportJob.mockResolvedValue({ data: { ...job('current', 'PENDING'), ...change } })
    await expect(task.start({ format: 'PDF', ids: [1, 2] })).rejects.toThrow('导出任务')
    expect(task.job.value).toBeNull()
    expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
  })

  it('取消替代在途轮询后，原任务迟到的拒绝仍清理取消状态', async () => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    const denied = Object.assign(new Error('拒绝'), { code: 403 })
    let reject!: () => void
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    api.getArchiveExportJob.mockReturnValueOnce(new Promise((_, no) => { reject = () => no(denied) }))
    api.cancelArchiveExportJob.mockResolvedValue({ data: { ...job('current', 'PROCESSING'), cancelRequested: true } })
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      await vi.advanceTimersByTimeAsync(500)
      await task.cancel()
      expect(task.cancelling.value).toBe(true)
      reject()
      await vi.advanceTimersByTimeAsync(1000)
      expect(task.job.value).toBeNull()
      expect(task.cancelling.value).toBe(false)
      expect(api.getArchiveExportJob).toHaveBeenCalledOnce()
    }
    finally { scope.stop() }
  })

  it.each([
    { response: { status: 409 } },
    { response: { status: 500 } },
    { response: { status: 599 } },
    { response: { data: { code: '500' } } },
    { code: 500 },
    { status: '409' },
    { isAxiosError: true, code: 'ERR_NETWORK' },
    { isAxiosError: true, response: { status: 503 } },
  ])('取消请求结果未确认 %j，即使任务完成也仅允许手动下载', async (conflict) => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    api.cancelArchiveExportJob.mockRejectedValueOnce(conflict)
    api.getArchiveExportJob.mockResolvedValue({ data: job('current', 'SUCCESS') })
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      await expect(task.cancel()).rejects.toBe(conflict)
      await vi.advanceTimersByTimeAsync(500)
      expect(task.job.value?.status).toBe('SUCCESS')
      expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it('丢弃任务后忽略已经发出的旧轮询响应', async () => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('job-old', 'PROCESSING') })
    api.cancelArchiveExportJob.mockResolvedValue({ data: job('job-old', 'CANCELLED') })
    const pending = deferred<{ data: ReturnType<typeof job> }>()
    api.getArchiveExportJob.mockReturnValue(pending.promise)

    const scope = effectScope()
    const composable = scope.run(() => useArchiveExportJob('PDF'))
    expect(composable).toBeDefined()
    if (!composable) { return }

    await composable.start({ format: 'PDF', ids: [1, 2] })
    await vi.advanceTimersByTimeAsync(500)
    await composable.discard()

    pending.resolve({ data: job('job-old', 'SUCCESS') })
    await Promise.resolve()
    await Promise.resolve()

    expect(composable.job.value).toBeNull()
    scope.stop()
  })

  it('运行中任务取消后继续轮询到CANCELLED', async () => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('job-cancel', 'PROCESSING') })
    api.cancelArchiveExportJob.mockResolvedValue({
      data: { ...job('job-cancel', 'PROCESSING'), cancelRequested: true },
    })
    api.getArchiveExportJob.mockResolvedValue({ data: job('job-cancel', 'CANCELLED') })

    const scope = effectScope()
    const composable = scope.run(() => useArchiveExportJob('PDF'))
    expect(composable).toBeDefined()
    if (!composable) { return }

    await composable.start({ format: 'PDF', ids: [1, 2] })
    await composable.cancel()
    expect(composable.job.value?.status).toBe('PROCESSING')
    expect(composable.job.value?.cancelRequested).toBe(true)
    expect(composable.cancelling.value).toBe(true)

    await vi.advanceTimersByTimeAsync(500)

    expect(composable.job.value?.status).toBe('CANCELLED')
    expect(composable.cancelling.value).toBe(false)
    scope.stop()
  })

  it('取消成功后迟到的旧轮询不能恢复处理中状态', async () => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('job-race', 'PROCESSING') })
    api.cancelArchiveExportJob.mockResolvedValue({ data: job('job-race', 'CANCELLED') })
    const pending = deferred<{ data: ReturnType<typeof job> }>()
    api.getArchiveExportJob.mockReturnValue(pending.promise)
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      await vi.advanceTimersByTimeAsync(500)
      await task.cancel()
      expect(task.job.value?.status).toBe('CANCELLED')
      pending.resolve({ data: job('job-race', 'PROCESSING') })
      await vi.advanceTimersByTimeAsync(0)
      expect(task.job.value?.status).toBe('CANCELLED')
      await vi.advanceTimersByTimeAsync(1500)
      expect(api.getArchiveExportJob).toHaveBeenCalledTimes(1)
    }
    finally { scope.stop() }
  })

  it('取消失败后恢复轮询，连续取消不重复发请求', async () => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('job-retry', 'PROCESSING') })
    let reject!: (reason: unknown) => void
    api.cancelArchiveExportJob.mockReturnValueOnce(new Promise((_resolve, fail) => { reject = fail }))
    api.getArchiveExportJob.mockResolvedValue({ data: job('job-retry', 'SUCCESS') })
    exportDownload.downloadExportJobToBrowser.mockResolvedValue('blob')
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      const cancellation = task.cancel()
      const failure = expect(cancellation).rejects.toThrow('synthetic cancel failure')
      await task.cancel()
      expect(api.cancelArchiveExportJob).toHaveBeenCalledTimes(1)
      reject(new Error('synthetic cancel failure'))
      await failure
      expect(task.cancelling.value).toBe(false)
      await vi.advanceTimersByTimeAsync(500)
      expect(task.job.value?.status).toBe('SUCCESS')
      expect(exportDownload.downloadExportJobToBrowser).toHaveBeenCalledTimes(1)
    }
    finally { scope.stop() }
  })

  it('任务完成后自动下载完整的导出文件', async () => {
    const completedJob = job('job-complete', 'SUCCESS')
    api.createArchiveExportJob.mockResolvedValue({ data: job('job-complete', 'PROCESSING') })
    api.getArchiveExportJob.mockResolvedValue({ data: completedJob })
    exportDownload.downloadExportJobToBrowser.mockResolvedValue('blob')

    const scope = effectScope()
    const composable = scope.run(() => useArchiveExportJob('PDF'))
    expect(composable).toBeDefined()
    if (!composable) { return }

    await composable.start({ format: 'PDF', ids: [1, 2] })
    await vi.advanceTimersByTimeAsync(500)

    expect(exportDownload.downloadExportJobToBrowser).toHaveBeenCalledWith(completedJob, expect.any(Function), expect.any(Function))
    const isCurrent = exportDownload.downloadExportJobToBrowser.mock.calls[0][1]
    expect(isCurrent()).toBe(true)
    scope.stop()
    expect(isCurrent()).toBe(false)
  })

  it('下载预算拒绝时保留成功任务和重新下载入口，不报告导出生成失败', async () => {
    const completedJob = job('job-budget', 'SUCCESS')
    api.createArchiveExportJob.mockResolvedValue({ data: job('job-budget', 'PROCESSING') })
    api.getArchiveExportJob.mockResolvedValue({ data: completedJob })
    exportDownload.downloadExportJobToBrowser.mockRejectedValue(new Error('请分批导出'))
    const scope = effectScope()
    const composable = scope.run(() => useArchiveExportJob('PDF'))!
    await composable.start({ format: 'PDF', ids: [1, 2] })
    await vi.advanceTimersByTimeAsync(500)
    expect(composable.job.value).toEqual(completedJob)
    expect(message.error).toHaveBeenCalledWith(expect.stringContaining('已生成'))
    expect(message.success).not.toHaveBeenCalled()
    scope.stop()
  })

  it.each([
    undefined,
    job('other', 'SUCCESS'),
    { ...job('current', 'SUCCESS'), format: 'ZIP' },
    { ...job('current', 'SUCCESS'), scope: 'WHOLE_ARCHIVE' },
    { ...job('current', 'SUCCESS'), plannedCount: 3 },
    { ...job('current', 'SUCCESS'), status: 'UNKNOWN' },
    { ...job('current', 'SUCCESS'), id: undefined },
  ])('轮询回执缺失或任务不匹配不覆盖当前任务：%#', async (data) => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    api.getArchiveExportJob.mockResolvedValue({ data })
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      await vi.advanceTimersByTimeAsync(500)
      expect(task.job.value).toMatchObject({ id: 'current', status: 'PROCESSING' })
      expect(task.pollIssue.value).toEqual({ id: 'current', retryable: false })
      await task.retryStatus('current')
      expect(task.downloading.value).toBe(false)
      expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
      expect(message.error).toHaveBeenCalledOnce()
      await vi.advanceTimersByTimeAsync(3000)
      expect(api.getArchiveExportJob).toHaveBeenCalledOnce()
    }
    finally { scope.stop() }
  })

  it.each([undefined, job('other', 'CANCELLED'), job('current', 'PROCESSING')])('取消回执无效时保留原任务并恢复原任务轮询：%#', async (data) => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    api.cancelArchiveExportJob.mockResolvedValue({ data })
    api.getArchiveExportJob.mockResolvedValue({ data: job('current', 'CANCELLED') })
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      await task.start({ format: 'PDF', ids: [1, 2] })
      await task.cancel()
      expect(message.warning).toHaveBeenCalledOnce()
      expect(task.job.value).toMatchObject({ id: 'current', status: 'PROCESSING' })
      expect(task.cancelling.value).toBe(false)
      await vi.advanceTimersByTimeAsync(500)
      expect(api.getArchiveExportJob).toHaveBeenCalledExactlyOnceWith('current')
      expect(task.job.value?.status).toBe('CANCELLED')
    }
    finally { scope.stop() }
  })

  it('确认框中的任务已被替换时不能取消新任务', async () => {
    const scope = effectScope()
    try {
      const task = scope.run(() => useArchiveExportJob('ZIP'))!
      api.createArchiveExportJob.mockResolvedValue({ data: job('new', 'PROCESSING', 'ZIP') })
      await task.start({ format: 'ZIP', ids: [1] })
      await task.cancel('old')
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
      expect(task.job.value?.id).toBe('new')
    }
    finally { scope.stop() }
  })

  it('会话清理后不能以新账号取消迟到创建的任务', async () => {
    const scope = effectScope()
    try {
      const task = scope.run(() => useArchiveExportJob('ZIP'))!
      const pending = deferred<{ data: ReturnType<typeof job> }>()
      api.createArchiveExportJob.mockReturnValue(pending.promise)
      const running = task.start({ format: 'ZIP', ids: [1] })
      task.dismiss()
      pending.resolve({ data: job('previous', 'PENDING', 'ZIP') })
      await running
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
      expect(task.job.value).toBeNull()
    }
    finally { scope.stop() }
  })

  it('组件释放后不接受迟到的取消动作', async () => {
    api.createArchiveExportJob.mockResolvedValue({ data: job('current', 'PROCESSING') })
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    await task.start({ format: 'PDF', ids: [1, 2] })
    scope.stop()
    await task.cancel()
    expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
  })

  it('账号切换后迟到创建不使用新账号取消旧任务', async () => {
    const pending = deferred<{ data: ReturnType<typeof job> }>()
    api.createArchiveExportJob.mockReturnValueOnce(pending.promise)
    const scope = effectScope()
    try {
      const task = scope.run(() => useArchiveExportJob('PDF'))!
      const running = task.start({ format: 'PDF', ids: [1, 2] })
      user.token = 'replacement'
      user.sessionEpoch++
      pending.resolve({ data: job('old-account', 'PENDING') })
      await running
      expect(task.job.value).toBeNull()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
      expect(message.info).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it('撤销后恢复导出权限不能恢复迟到任务或自动取消', async () => {
    const pending = deferred<{ data: ReturnType<typeof job> }>()
    api.createArchiveExportJob.mockReturnValueOnce(pending.promise)
    const scope = effectScope()
    try {
      const task = scope.run(() => useArchiveExportJob('PDF'))!
      const running = task.start({ format: 'PDF', ids: [1, 2] })
      user.permissions = ['record:read']
      user.permissions = ['record:read', 'record:pdf:export']
      pending.resolve({ data: job('old-permission', 'PENDING') })
      await running
      expect(task.job.value).toBeNull()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })

  it('共享令牌替换后禁止使用新账号取消旧任务', async () => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      api.createArchiveExportJob.mockResolvedValue({ data: job('old', 'PENDING') })
      await task.start({ format: 'PDF', ids: [1, 2] })
      expect(task.job.value?.id).toBe('old')
      user.sharedSessionIsCurrent = () => false
      await task.cancel()
      await task.discard()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })
})

describe('取消与生成并发', () => {
  it.each([true, false])('取消时任务已完成，直接返回终态为 %s，保留手动下载', async (direct) => {
    vi.useFakeTimers()
    vi.resetAllMocks()
    const scope = effectScope()
    try {
      const task = scope.run(() => useArchiveExportJob('PDF'))!
      api.createArchiveExportJob.mockResolvedValue({ data: job('late', 'PROCESSING') })
      api.cancelArchiveExportJob.mockResolvedValue({ data: job('late', direct ? 'SUCCESS' : 'PROCESSING') })
      api.getArchiveExportJob.mockResolvedValue({ data: job('late', 'SUCCESS') })
      await task.start({ format: 'PDF', ids: [1, 2] })
      await task.cancel()
      await vi.advanceTimersByTimeAsync(600)
      expect(task.job.value?.status).toBe('SUCCESS')
      expect(task.cancelling.value).toBe(false)
      expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
      expect(message.warning).toHaveBeenCalledWith('导出文件已生成，未自动下载，可按需手动下载')
    }
    finally {
      scope.stop()
      vi.useRealTimers()
    }
  })
})
