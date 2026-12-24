import { getRequest, postRequest } from '../index'

export interface OcrJob {
  id: string
  archiveId: number
  status: string
  plannedCount: number
  processedCount: number
  ocrSuccessCount: number
  failedCount: number
  cancelRequested: boolean
}

export interface OcrFact {
  scanId: number
  archiveId: number
  status: string
  confidence: number | null
  resultVersion: string | null
  contentHash: string | null
  engineVersion: string | null
  processedAt: string | null
  text: string | null
}

export function getOcrFact(scanId: number, full = false, signal?: AbortSignal) {
  return getRequest<OcrFact>(`/api/v1/scan/${scanId}/ocr`, { params: { full }, signal, skipGlobalError: true })
}

export function createOcrJob(archiveId: number, scanId?: number) {
  return postRequest<OcrJob>(`/api/v1/archive-records/${archiveId}/ocr/jobs`, {
    idempotencyKey: `ocr-${Date.now()}-${Math.random().toString(36).slice(2)}`,
    scanId,
  }, { skipGlobalError: true, retry: false })
}

export function getOcrJob(id: string, signal?: AbortSignal) {
  return getRequest<OcrJob>(`/api/v1/ocr/jobs/${id}`, { signal, skipGlobalError: true })
}

export function getOcrJobs(archiveId: number, signal?: AbortSignal) {
  return getRequest<OcrJob[]>(`/api/v1/archive-records/${archiveId}/ocr/jobs`, { signal, skipGlobalError: true })
}

export function cancelOcrJob(id: string) {
  return postRequest<OcrJob>(`/api/v1/ocr/jobs/${id}/cancel`, undefined, { skipGlobalError: true, retry: false })
}
