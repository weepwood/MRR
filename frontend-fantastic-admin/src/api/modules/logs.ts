import type { ImageAuditAnalytics, LogRecord, PaginatedResult } from '../types'
import { demoCsvResponse, isDemoFileMode } from '../demo-file'
import api, { getRequest, postRequest } from '../index'

export interface ImageAuditFilterParams {
  keyword?: string
  username?: string
  clientIp?: string
  auditAction?: string
  responseStatus?: string
  startTime?: string
  endTime?: string
}

export function searchSystemLogs(params: {
  page: number
  size: number
  keyword?: string
  username?: string
  clientIp?: string
  requestUri?: string
  method?: string
  responseStatus?: string
  startTime?: string
  endTime?: string
}, authSessionToken?: string, options?: { signal: AbortSignal, silent: boolean }) {
  return getRequest<PaginatedResult<LogRecord>>('/api/v1/logs/search', { params, authSessionToken, signal: options?.signal, skipGlobalError: options?.silent })
}

export function searchImageAuditLogs(params: ImageAuditFilterParams & {
  page: number
  size: number
}, authSessionToken?: string, signal?: AbortSignal) {
  return getRequest<PaginatedResult<LogRecord>>('/api/v1/logs/audit/images', { params, authSessionToken, signal })
}

export function getImageAuditAnalytics(params: ImageAuditFilterParams, authSessionToken?: string, signal?: AbortSignal) {
  return getRequest<ImageAuditAnalytics>('/api/v1/logs/audit/images/analytics', { params, authSessionToken, signal })
}

export async function exportImageAuditLogs(params: ImageAuditFilterParams & {
  scope?: 'all' | 'user' | 'target'
  value?: string
}, authSessionToken?: string, signal?: AbortSignal) {
  if (isDemoFileMode) {
    return getRequest<{ text: string, name: string }>('/api/v1/logs/audit/images/export', { params, authSessionToken, signal, retry: false, skipResponseMetrics: true }).then(r => demoCsvResponse(r.data))
  }
  // The global Axios response interceptor returns response.data directly.
  // Normalize the Blob back to the shape expected by the download caller.
  const blob = await api.get<Blob>('/api/v1/logs/audit/images/export', {
    params,
    signal,
    retry: false,
    responseType: 'blob',
    authSessionToken,
    skipResponseMetrics: true,
  }) as unknown as Blob

  if (!(blob instanceof Blob)) {
    throw new TypeError('导出接口未返回有效的文件数据')
  }

  return {
    data: blob,
    headers: {} as Record<string, string>,
  }
}

export function getLogById(id: string | number, signal?: AbortSignal, authSessionToken?: string) {
  return getRequest<LogRecord>(`/api/v1/logs/${id}`, { signal, authSessionToken, retry: false, skipGlobalError: true })
}

export interface LogRetentionCleanupResult {
  enabled: boolean
  skipped: boolean
  /** Execution outcome, distinct from the outer API response code. */
  success: boolean
  message: string | null
  retentionDays: number
  batchSize: number
  maxBatchesPerRun: number
  executedAt: string | null
  cutoff: string | null
  /** Confirmed deletions only; not necessarily the total affected rows. */
  deleted: number
  /** Absent on older servers. Only explicit false establishes a known deletion outcome. */
  deletionOutcomeUncertain?: boolean
  remainingOlderThanCutoff: number
  /** Only explicit true makes remainingOlderThanCutoff an observed count. */
  remainingCountKnown?: boolean
  batches: number
}

/** POST /api/v1/logs/retention/cleanup — 运行日志清理；不得自动重放不确定的写操作。 */
export function runLogRetentionCleanup(params?: { cutoff?: string }) {
  return postRequest<LogRetentionCleanupResult>('/api/v1/logs/retention/cleanup', null, { params, retry: false })
}

/** GET /api/v1/logs/retention/export — 导出待清理日志（blob 下载，不走 Result 包装） */
export function exportLogRetentionLogs() {
  return api.get<Blob>('/api/v1/logs/retention/export', {
    responseType: 'blob',
  })
}

export type OperationOutcome = 'RETURNED' | 'DENIED' | 'FAILED' | 'OTHER'

export interface OperationQuery {
  changesOnly?: boolean
  username?: string
  action?: string
  outcome?: OperationOutcome
  startTime?: string
  endTime?: string
  beforeTime?: string
  beforeId?: string
}

export interface OperationRow {
  id: string
  time: string
  username?: string | null
  clientIp?: string | null
  requestId?: string | null
  action: string
  outcome: OperationOutcome
  status?: string | null
  target?: string | null
  note?: string | null
  inferred: boolean
  changes: { field: string, before: string, after: string }[]
}

export interface OperationAlert {
  username: string
  rule: 'QUERY' | 'DOWNLOAD' | 'DENIED'
  amount: number
  firstTime: string
  lastTime: string
  requestId?: string | null
}

export interface OperationWatch {
  startTime: string
  endTime: string
  count: number
  hasMore: boolean
}

export interface OperationReport {
  analysis: {
    days: { date: string, amount: number, exports: number, downloads: number }[]
    hours: { value: string, count: number }[]
    exports: number
    downloads: number
    changes: number
  }
  alerts: {
    rules: { queries: number, downloads: number, denied: number }
    items: OperationAlert[]
    hasMore: boolean
  }
  startTime: string
  endTime: string
  total: number
  failed: number
  denied: number
  hasMore: boolean
  labels: Record<string, string>
  accounts: { value: string, count: number }[]
  actions: { value: string, count: number }[]
  rows: OperationRow[]
}

export function getUserOperations(params: OperationQuery, authSessionToken: string, signal: AbortSignal) {
  return getRequest<OperationReport>('/api/v1/logs/audit/operations', {
    params,
    authSessionToken,
    signal,
    retry: false,
    skipGlobalError: true,
  })
}

export function getOperationWatch(authSessionToken: string, signal: AbortSignal) {
  return getRequest<OperationWatch>('/api/v1/logs/audit/operations/watch', {
    authSessionToken,
    signal,
    retry: false,
    skipGlobalError: true,
  })
}
