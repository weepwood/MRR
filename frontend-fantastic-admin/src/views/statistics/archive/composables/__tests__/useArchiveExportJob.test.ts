import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { setArchiveAccessMode } from '@/utils/archive-access-mode'
import { ArchiveFileRecoveryError } from '../../utils/resumable-export-download'
import { useArchiveExportJob } from '../useArchiveExportJob'
import { useArchiveSelectedZip } from '../useArchiveSelectedZip'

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
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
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

  it.each(['poll', 'cancel'])('整档 %s 接受后台重新核定的页数', async (phase) => {
    const initial = { ...job('whole', 'PENDING', 'ZIP'), scope: 'WHOLE_ARCHIVE', plannedCount: 1000 }
    api.createArchiveExportJob.mockResolvedValueOnce({ data: initial })
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('ZIP'))!
    try {
      await task.start({ format: 'ZIP', bah: '123' })
      if (phase === 'poll') {
        api.getArchiveExportJob.mockResolvedValueOnce({ data: { ...initial, status: 'SUCCESS', plannedCount: 1, processedCount: 1, outputBytes: 900 } })
        await vi.advanceTimersByTimeAsync(500)
        expect(exportDownload.downloadExportJobToBrowser).toHaveBeenCalledOnce()
      }
      else {
        api.cancelArchiveExportJob.mockResolvedValueOnce({ data: { ...initial, status: 'CANCELLED', plannedCount: 1, cancelRequested: true } })
        await task.cancel()
        expect(task.job.value?.status).toBe('CANCELLED')
        expect(exportDownload.downloadExportJobToBrowser).not.toHaveBeenCalled()
      }
      expect(task.job.value?.plannedCount).toBe(1)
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

  it('服务端取消未确认返回冲突后，即使任务完成也仅允许手动下载', async () => {
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    const conflict = { response: { status: 409 } }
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

    expect(exportDownload.downloadExportJobToBrowser).toHaveBeenCalledWith(completedJob, expect.any(Function))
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

  it('创建回执缺少任务编号时，不开始轮询也不请求取消', async () => {
    api.createArchiveExportJob.mockResolvedValue({ data: { ...job('current', 'PROCESSING'), id: undefined } })
    const scope = effectScope()
    const task = scope.run(() => useArchiveExportJob('PDF'))!
    try {
      await expect(task.start({ format: 'PDF', ids: [1, 2] })).rejects.toThrow('导出任务')
      expect(task.job.value).toBeNull()
      expect(task.creating.value).toBe(false)
      await vi.advanceTimersByTimeAsync(500)
      expect(api.getArchiveExportJob).not.toHaveBeenCalled()
      expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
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
})

describe('取消与生成并发', () => {
  it.each([true, false])('取消时任务已完成，直接返回终态为 %s，保留手动下载', async (direct) => {
    vi.useFakeTimers()
    vi.clearAllMocks()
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
