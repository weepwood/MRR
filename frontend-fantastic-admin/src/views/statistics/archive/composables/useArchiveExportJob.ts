import type {
  ArchiveExportJob,
  CreateArchiveExportJobRequest,
} from '@/api/modules/archive-export'
import { ElMessage } from 'element-plus'
import { getCurrentScope, onScopeDispose, ref } from 'vue'
import {
  cancelArchiveExportJob,
  createArchiveExportJob,
  getArchiveExportJob,
} from '@/api/modules/archive-export'
import {
  downloadExportJobToBrowser,
  downloadExportJobWithResume,
} from '../utils/resumable-export-download'

function createIdempotencyKey(request: CreateArchiveExportJobRequest): string {
  const random = typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`
  return `${request.format.toLowerCase()}:${random}`
}

export function useArchiveExportJob(_formatHint?: 'ZIP' | 'PDF') {
  const job = ref<ArchiveExportJob | null>(null)
  const creating = ref(false)
  const cancelling = ref(false)
  const downloading = ref(false)
  let pollTimer: ReturnType<typeof setTimeout> | undefined
  let disposed = false
  let generation = 0
  let pollRevision = 0
  let autoDownloadGeneration = -1
  let cancelGeneration = -1

  function notifyCancelledRace() {
    ElMessage.warning('导出文件已生成，未自动下载，可按需手动下载')
  }

  function applyJob(next: ArchiveExportJob) {
    if (job.value?.id === next.id) {
      Object.assign(job.value, next)
    }
    else {
      job.value = next
    }
  }

  function stopPolling() {
    if (pollTimer) {
      clearTimeout(pollTimer)
      pollTimer = undefined
    }
  }

  function isTerminal(status: ArchiveExportJob['status']) {
    return ['SUCCESS', 'FAILED', 'CANCELLED', 'EXPIRED'].includes(status)
  }

  function isCurrent(id: string, token: number) {
    return !disposed && token === generation && job.value?.id === id
  }

  function schedulePoll(id: string, token: number, delay: number) {
    if (!isCurrent(id, token)) { return }
    stopPolling()
    pollTimer = setTimeout(() => void poll(id, token), delay)
  }

  async function poll(id: string, token: number) {
    if (!isCurrent(id, token)) { return }
    const revision = pollRevision
    try {
      const response = await getArchiveExportJob(id)
      // discard/dismiss 或新任务启动后，即使旧请求稍后返回也不得恢复旧按钮状态。
      if (!isCurrent(id, token) || revision !== pollRevision) { return }
      if (response.data?.id !== id) { throw new Error('导出任务状态响应不匹配') }
      applyJob(response.data)
      if (!job.value || isTerminal(job.value.status)) {
        stopPolling()
        cancelling.value = false
        if (job.value?.status === 'SUCCESS') {
          if (cancelGeneration === token) { return notifyCancelledRace() }
          if (downloading.value || autoDownloadGeneration === token) { return }
          autoDownloadGeneration = token
          downloading.value = true
          const completedJob = job.value
          try {
            await downloadExportJobToBrowser(completedJob, () => isCurrent(id, token))
            if (!isCurrent(id, token)) { return }
            ElMessage.success('病案导出文件已生成，已开始下载')
          }
          catch (error: unknown) {
            if (!isCurrent(id, token)) { return }
            const reason = (error as { message?: string })?.message || '请点击按钮重新下载'
            ElMessage.error(`导出文件已生成，但下载未完成：${reason}`)
          }
          finally {
            if (isCurrent(id, token)) { downloading.value = false }
          }
        }
        else if (job.value?.status === 'FAILED') {
          ElMessage.error(job.value.errorMessage || '病案导出任务失败')
        }
        else if (job.value?.status === 'CANCELLED') {
          ElMessage.info('病案导出任务已取消')
        }
        return
      }
      schedulePoll(id, token, 1500)
    }
    catch (error: unknown) {
      if (!isCurrent(id, token) || revision !== pollRevision) { return }
      stopPolling()
      cancelling.value = false
      ElMessage.error((error as { message?: string })?.message || '导出任务状态查询失败')
    }
  }

  async function start(request: CreateArchiveExportJobRequest) {
    stopPolling()
    const token = ++generation
    downloading.value = false
    creating.value = true
    cancelling.value = false
    try {
      const response = await createArchiveExportJob({
        ...request,
        idempotencyKey: request.idempotencyKey || createIdempotencyKey(request),
      })
      if (typeof response.data?.id !== 'string' || !response.data.id.trim()) {
        if (disposed || token !== generation) { return null }
        throw new Error('服务器未返回有效的导出任务编号')
      }
      if (disposed || token !== generation) {
        if (!isTerminal(response.data.status)) {
          void cancelArchiveExportJob(response.data.id).catch(() => undefined)
        }
        return null
      }
      applyJob(response.data)
      ElMessage.info('病案较大，已转为后台生成任务，进度将在按钮上显示')
      const createdJob = job.value
      if (createdJob && !isTerminal(createdJob.status)) {
        schedulePoll(createdJob.id, token, 500)
      }
      return createdJob
    }
    finally {
      if (token === generation) { creating.value = false }
    }
  }

  async function cancel() {
    const current = job.value
    if (disposed || !current || isTerminal(current.status) || cancelling.value) { return }
    const token = generation
    // Cancellation takes precedence over status reads issued before it.
    pollRevision++
    stopPolling()
    cancelling.value = true
    try {
      const response = await cancelArchiveExportJob(current.id)
      if (!isCurrent(current.id, token)) { return }
      if (response.data?.id !== current.id) {
        cancelling.value = false
        ElMessage.warning('未确认取消结果，将继续查询原导出任务')
        schedulePoll(current.id, token, 500)
        return
      }
      applyJob(response.data)
      cancelGeneration = token
      switch (response.data.status) {
        case 'SUCCESS': notifyCancelledRace(); break
        case 'FAILED': ElMessage.error('导出任务已失败'); break
        case 'EXPIRED': ElMessage.warning('导出任务已过期'); break
        case 'CANCELLED': ElMessage.info('导出任务已取消'); break
        default: ElMessage.info('正在取消导出任务')
      }
      if (job.value && !isTerminal(job.value.status)) {
        // PROCESSING 任务的取消是协作式的，继续轮询直到后端写入终态。
        schedulePoll(current.id, token, 500)
      }
      else {
        stopPolling()
        cancelling.value = false
      }
    }
    catch (error) {
      if (isCurrent(current.id, token)) {
        cancelling.value = false
        if (job.value && !isTerminal(job.value.status)) { schedulePoll(current.id, token, 500) }
      }
      throw error
    }
  }

  async function discard() {
    const current = job.value
    generation++
    stopPolling()
    job.value = null
    downloading.value = false
    creating.value = false
    cancelling.value = false
    if (!current || isTerminal(current.status)) { return }
    try {
      await cancelArchiveExportJob(current.id)
    }
    catch {
      // 当前页面已切换病案或选择，失效旧按钮状态不能被取消请求失败阻塞。
    }
  }

  async function download() {
    const current = job.value
    if (disposed || creating.value || downloading.value || !current || current.status !== 'SUCCESS') { return }
    const token = generation
    autoDownloadGeneration = token
    downloading.value = true
    try {
      const mode = await downloadExportJobWithResume(current, () => isCurrent(current.id, token))
      if (!isCurrent(current.id, token)) { return }
      ElMessage.success(mode === 'resumable' ? '导出文件已写入磁盘' : '导出文件已开始下载')
    }
    catch (error: unknown) {
      if (!isCurrent(current.id, token)) { return }
      if ((error as { name?: string })?.name === 'AbortError') {
        ElMessage.info('已取消选择下载文件')
        return
      }
      ElMessage.error((error as { message?: string })?.message || '导出文件下载失败')
    }
    finally {
      if (isCurrent(current.id, token)) { downloading.value = false }
    }
  }

  function dismiss() {
    generation++
    stopPolling()
    job.value = null
    downloading.value = false
    creating.value = false
    cancelling.value = false
  }

  if (getCurrentScope()) {
    onScopeDispose(() => {
      disposed = true
      generation++
      downloading.value = false
      stopPolling()
    })
  }

  return {
    job,
    creating,
    cancelling,
    downloading,
    start,
    cancel,
    discard,
    download,
    dismiss,
  }
}
