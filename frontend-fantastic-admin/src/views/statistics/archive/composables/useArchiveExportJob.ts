import type { ArchivePollIssue } from '../types'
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
import { getRequestErrorStatus } from '@/utils/request-error-message'
import { isRequestCanceled, isTransientRequestFailure } from '@/utils/request-retry'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import {
  ArchiveFileRecoveryError,
  downloadExportJobToBrowser,
  downloadExportJobWithResume,
} from '../utils/resumable-export-download'
import { useArchiveExportAccess } from './useArchiveExportAccess'

function createIdempotencyKey(request: CreateArchiveExportJobRequest): string {
  const random = typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`
  return `${request.format.toLowerCase()}:${random}`
}

function responseStatuses(error: unknown) {
  interface Fields { code?: unknown, status?: unknown }
  const failure = error as (Fields & { response?: { data?: Fields } }) | null
  const body = failure?.response?.data
  return [getRequestErrorStatus(error), body?.code, body?.status, failure?.code, failure?.status]
    .filter(value => typeof value === 'number' || typeof value === 'string')
    .map(Number)
    .filter(Number.isInteger)
}

// 取消请求发生冲突、网络故障或服务端异常时，请求可能已经生效。
// 这里只约束原任务的自动交付，不重发取消，也不扩大状态查询的重试范围。
function uncertainCancellation(error: unknown) {
  return isTransientRequestFailure(error)
    || responseStatuses(error).some(status => status === 409 || (status >= 500 && status < 600))
}

function creationRejected(error: unknown) {
  return isRequestCanceled(error)
    || responseStatuses(error).some(status => status >= 400 && status < 500 && status !== 408 && status !== 429)
}

export function useArchiveExportJob(formatHint?: 'ZIP' | 'PDF') {
  const format = ref(formatHint)
  const ownsSession = useArchiveExportAccess(() => format.value, dismiss)
  const job = ref<ArchiveExportJob | null>(null)
  const pollIssue = ref<ArchivePollIssue | null>(null)
  const creating = ref(false)
  const cancelling = ref(false)
  const downloading = ref(false)
  let pollTimer: ReturnType<typeof setTimeout> | undefined
  let disposed = false
  let generation = 0
  let dismissal = 0
  let pollRevision = 0
  let autoDownloadGeneration = -1
  let cancelGeneration = -1
  let unconfirmed: { signature: string, key: string } | undefined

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
    pollIssue.value = null
    if (pollTimer) {
      clearTimeout(pollTimer)
      pollTimer = undefined
    }
  }

  function isTerminal(status: ArchiveExportJob['status']) {
    return ['SUCCESS', 'FAILED', 'CANCELLED', 'EXPIRED'].includes(status)
  }

  function matchesJob(next: ArchiveExportJob | undefined, expected: Pick<ArchiveExportJob, 'format' | 'scope'> & { plannedCount?: number }) {
    return next && next.format === expected.format && next.scope === expected.scope
      && Number.isSafeInteger(next.plannedCount) && next.plannedCount > 0
      // 整档建单可能只返回预估页数，后台准备完成后可按实际影像修正计划。
      // 选中影像的页数来自固定 ID 集合，必须始终与建单一致。
      && (expected.scope === 'WHOLE_ARCHIVE' || expected.plannedCount === undefined || next.plannedCount === expected.plannedCount)
      && (next.status === 'PENDING' || next.status === 'PROCESSING' || isTerminal(next.status))
  }

  function dismissDenied(error: unknown) {
    if (!isSessionAccessDenied(error)) { return false }
    dismiss()
    ElMessage.error('导出访问已被拒绝，请重新确认权限')
    return true
  }

  // 文件可能在生成成功与实际传输之间失效。保留网络失败的重下入口，不自动重建任务。
  function handleUnavailableDownload(error: unknown) {
    if (dismissDenied(error)) { return true }
    const status = getRequestErrorStatus(error)
    if (status === 409) {
      dismiss()
      ElMessage.warning('导出文件与当前病案无法核对，请核实后重新导出')
      return true
    }
    if (status === 410 && job.value) {
      job.value.status = 'EXPIRED'
      ElMessage.warning('导出文件已过期，请重新导出')
      return true
    }
    if (status !== 404) { return false }
    dismiss()
    ElMessage.warning('导出文件已不可用，请重新导出')
    return true
  }

  function isCurrent(id: string, token: number) {
    return !disposed && ownsSession() && token === generation && job.value?.id === id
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
      if (response.data?.id !== id || !job.value || !matchesJob(response.data, job.value)) { throw new Error('导出任务状态响应不匹配') }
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
            await downloadExportJobToBrowser(completedJob, () => isCurrent(id, token), ownsSession.revalidate)
            if (!isCurrent(id, token)) { return }
            ElMessage.success('病案导出文件已生成，已开始下载')
          }
          catch (error: unknown) {
            if (!isCurrent(id, token) || handleUnavailableDownload(error)) { return }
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
        else if (job.value?.status === 'EXPIRED') {
          ElMessage.warning('导出任务已过期，请重新导出')
        }
        else if (job.value?.status === 'CANCELLED') {
          ElMessage.info('病案导出任务已取消')
        }
        return
      }
      schedulePoll(id, token, 1500)
    }
    catch (error: unknown) {
      if (!isCurrent(id, token) || dismissDenied(error) || revision !== pollRevision) { return }
      stopPolling()
      cancelling.value = false
      const status = getRequestErrorStatus(error)
      if (status === 404 || status === 410) {
        dismiss()
        ElMessage.warning('导出任务已不可用，请重新导出')
        return
      }
      const retryable = isTransientRequestFailure(error)
      pollIssue.value = { id, retryable }
      if (!retryable) { ElMessage.error('未能核实导出任务状态，已停止查询') }
    }
  }

  async function retryStatus(expectedId: string) {
    const issue = pollIssue.value
    const current = job.value
    const token = generation
    if (!issue?.retryable || issue.id !== expectedId || !current || !isCurrent(expectedId, token)
      || isTerminal(current.status) || cancelling.value || creating.value || downloading.value) { return }
    // 同步收起重查入口，连点不能产生第二个 GET。取消仍由 pollRevision 抢占。
    stopPolling()
    pollIssue.value = { id: expectedId, retryable: false, checking: true }
    await poll(expectedId, token)
  }

  async function start(request: CreateArchiveExportJobRequest) {
    if ((formatHint && formatHint !== request.format) || !ownsSession(request.format)) { return null }
    if (disposed || creating.value || (job.value && !isTerminal(job.value.status))) { return null }
    format.value = request.format
    stopPolling()
    const token = ++generation
    const previousDismissal = dismissal
    // 只在本入口的下一次同范围人工重试中使用。与请求体一样将 ID 转成字符串，保留顺序。
    const signature = JSON.stringify([request.format, request.bah, request.sjh, request.ids?.map(String) ?? []])
    const key = request.idempotencyKey || (unconfirmed?.signature === signature ? unconfirmed.key : createIdempotencyKey(request))
    unconfirmed = undefined
    downloading.value = false
    creating.value = true
    cancelling.value = false
    try {
      const response = await createArchiveExportJob({ ...request, idempotencyKey: key })
      if (!ownsSession(request.format)) { return null }
      if (typeof response.data?.id !== 'string' || !response.data.id.trim()) {
        if (disposed || token !== generation) { return null }
        throw new Error('服务器未返回有效的导出任务编号')
      }
      if (!matchesJob(response.data, {
        format: request.format,
        scope: request.ids?.length ? 'SELECTED_IMAGES' : 'WHOLE_ARCHIVE',
        plannedCount: request.ids?.length || undefined,
      })) {
        if (disposed || token !== generation) { return null }
        throw new Error('导出任务范围、格式或状态不匹配')
      }
      if (disposed || token !== generation) {
        if (previousDismissal === dismissal && !isTerminal(response.data.status)) {
          void cancelArchiveExportJob(response.data.id).catch(() => undefined)
        }
        return null
      }
      applyJob(response.data)
      const createdJob = job.value
      if (createdJob && !isTerminal(createdJob.status)) {
        schedulePoll(createdJob.id, token, 500)
      }
      else if (createdJob?.status === 'SUCCESS') {
        ElMessage.info('导出文件已生成，可点击下载')
      }
      else if (createdJob?.status === 'CANCELLED') {
        ElMessage.info('病案导出任务已取消')
      }
      else {
        ElMessage.error(createdJob?.status === 'EXPIRED' ? '导出任务已过期，请重新导出' : '病案导出任务失败')
      }
      return createdJob
    }
    catch (error) {
      if (disposed || token !== generation || !ownsSession()) { return null }
      if (isSessionAccessDenied(error)) { dismiss() }
      else if (!request.idempotencyKey && !creationRejected(error)) {
        unconfirmed = { signature, key }
      }
      throw error
    }
    finally {
      if (token === generation) { creating.value = false }
    }
  }

  async function cancel(expectedId?: string) {
    const current = job.value
    if (disposed || !ownsSession() || !current || (expectedId !== undefined && expectedId !== current.id) || isTerminal(current.status) || cancelling.value) { return }
    const token = generation
    // Cancellation takes precedence over status reads issued before it.
    pollRevision++
    stopPolling()
    cancelling.value = true
    try {
      const response = await cancelArchiveExportJob(current.id)
      if (!isCurrent(current.id, token)) { return }
      // 取消回执异常也不能触发自动下载，继续核对原任务并保留手动下载。
      cancelGeneration = token
      if (response.data?.id !== current.id || !matchesJob(response.data, current)
        || (!isTerminal(response.data.status) && response.data.cancelRequested !== true)) {
        cancelling.value = false
        ElMessage.warning('未确认取消结果，将继续查询原导出任务')
        schedulePoll(current.id, token, 500)
        return
      }
      applyJob(response.data)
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
      if (!isCurrent(current.id, token)) { return }
      if (isSessionAccessDenied(error)) { dismiss() }
      else {
        if (uncertainCancellation(error)) { cancelGeneration = token }
        cancelling.value = false
        if (job.value && !isTerminal(job.value.status)) { schedulePoll(current.id, token, 500) }
      }
      throw error
    }
  }

  async function discard() {
    unconfirmed = undefined
    const current = job.value
    generation++
    stopPolling()
    job.value = null
    downloading.value = false
    creating.value = false
    cancelling.value = false
    if (!current || isTerminal(current.status) || !ownsSession()) { return }
    try {
      await cancelArchiveExportJob(current.id)
    }
    catch {
      // 当前页面已切换病案或选择，失效旧按钮状态不能被取消请求失败阻塞。
    }
  }

  async function download() {
    const current = job.value
    if (disposed || !ownsSession() || creating.value || downloading.value || !current || current.status !== 'SUCCESS') { return }
    const token = generation
    autoDownloadGeneration = token
    downloading.value = true
    try {
      const mode = await downloadExportJobWithResume(current, () => isCurrent(current.id, token), ownsSession.revalidate)
      if (!isCurrent(current.id, token)) { return }
      ElMessage.success(mode === 'resumable' ? '导出文件已写入磁盘' : '导出文件已开始下载')
    }
    catch (error: unknown) {
      if (!isCurrent(current.id, token)) { return }
      if (error instanceof ArchiveFileRecoveryError && error.accessDenied) {
        dismiss()
        ElMessage.error(error.message)
        return
      }
      if (handleUnavailableDownload(error)) { return }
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
    // 仅撤下本地任务，迟到的创建回执不能借用下一会话发起取消。
    unconfirmed = undefined
    dismissal++
    generation++
    stopPolling()
    job.value = null
    downloading.value = false
    creating.value = false
    cancelling.value = false
  }

  if (getCurrentScope()) {
    onScopeDispose(() => {
      unconfirmed = undefined
      disposed = true
      generation++
      downloading.value = false
      stopPolling()
    })
  }

  return {
    job,
    pollIssue,
    retryStatus,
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
