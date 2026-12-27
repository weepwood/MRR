import type { OcrJob } from '@/api/modules/ocr'
import { onScopeDispose, ref } from 'vue'
import { getOcrJob } from '@/api/modules/ocr'

import { isSessionAccessDenied } from '@/utils/session-access-denied'

const active = new Set(['PENDING', 'RUNNING', 'CANCEL_REQUESTED'])
const terminal = new Set(['SUCCESS', 'PARTIAL_SUCCESS', 'FAILED', 'CANCELLED', 'INTERRUPTED'])

export function useOcrJob(onDenied?: () => void) {
  const job = ref<OcrJob | null>(null)
  const error = ref('')
  const tracking = ref(false)
  // 可见性切换仅替换请求，任务切换才解除拒绝回执的归属。
  let followVersion = 0
  let generation = 0
  let disposed = false
  let currentId = ''
  let expectedArchiveId: number | undefined
  let timer: ReturnType<typeof setTimeout> | undefined
  let controller: AbortController | undefined

  function clearTimer() {
    if (timer !== undefined) { clearTimeout(timer) }
    timer = undefined
  }

  function abortRead() {
    const old = controller
    controller = undefined
    old?.abort()
  }

  async function poll(version: number) {
    if (disposed || !currentId || document.hidden || version !== generation) { return }
    const owner = followVersion
    const request = new AbortController()
    controller = request
    try {
      const result = await getOcrJob(currentId, request.signal)
      if (version !== generation) { return }
      if (!result.data || result.data.id !== currentId || (expectedArchiveId !== undefined && result.data.archiveId !== expectedArchiveId)) {
        job.value = null
        error.value = '任务身份不一致，请刷新后重新核对'
        stop()
        return
      }
      if (!active.has(result.data.status) && !terminal.has(result.data.status)) {
        job.value = null
        error.value = '任务状态异常，请刷新后重新核对'
        stop()
        return
      }
      // 取消已被确认时，延迟返回的旧进度不能重新开放操作。
      const finished = terminal.has(result.data.status)
      if (finished || job.value?.status !== 'CANCEL_REQUESTED') { job.value = result.data }
      tracking.value = !finished
      error.value = ''
    }
    catch (failure) {
      if (owner !== followVersion) { return }
      if (isSessionAccessDenied(failure)) {
        job.value = null
        error.value = '无法继续访问任务，请重新确认权限'
        stop()
        onDenied?.()
        return
      }
      if (version !== generation) { return }
      error.value = '任务进度读取失败，可稍后刷新'
    }
    finally { if (controller === request) { controller = undefined } }
    if (version === generation && !document.hidden && !terminal.has(job.value?.status || '')) {
      timer = setTimeout(() => void poll(version), 3000)
    }
  }

  function stop() {
    followVersion++
    generation++
    currentId = ''
    tracking.value = false
    expectedArchiveId = undefined
    clearTimer()
    abortRead()
  }

  function follow(id: string, archiveId?: number) {
    if (disposed) { return }
    stop()
    job.value = null
    error.value = ''
    currentId = id
    tracking.value = true
    expectedArchiveId = archiveId
    void poll(generation)
  }

  function visibilityChanged() {
    if (disposed) { return }
    clearTimer()
    generation++
    abortRead()
    if (!document.hidden && currentId && !terminal.has(job.value?.status || '')) { void poll(generation) }
  }

  document.addEventListener('visibilitychange', visibilityChanged)
  onScopeDispose(() => {
    disposed = true
    stop()
    document.removeEventListener('visibilitychange', visibilityChanged)
  })
  return { job, error, tracking, follow, stop }
}
