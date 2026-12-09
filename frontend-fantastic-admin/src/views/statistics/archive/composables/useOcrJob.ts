import type { OcrJob } from '@/api/modules/ocr'
import { onScopeDispose, ref } from 'vue'
import { getOcrJob } from '@/api/modules/ocr'

const terminal = new Set(['SUCCESS', 'PARTIAL_SUCCESS', 'FAILED', 'CANCELLED', 'INTERRUPTED'])

export function useOcrJob() {
  const job = ref<OcrJob | null>(null)
  const error = ref('')
  const tracking = ref(false)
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
      job.value = result.data
      tracking.value = !terminal.has(result.data.status)
      error.value = ''
    }
    catch {
      if (version === generation) { error.value = '任务进度读取失败，可稍后刷新' }
    }
    finally { if (controller === request) { controller = undefined } }
    if (version === generation && !document.hidden && !terminal.has(job.value?.status || '')) {
      timer = setTimeout(() => void poll(version), 3000)
    }
  }

  function stop() {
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
