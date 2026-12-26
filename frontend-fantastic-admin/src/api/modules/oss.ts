import type {
  ApiResult,
  MigrationLogRecord,
  MigrationStatistics,
  OssUploadResult,
  PaginatedResult,
  ScanRecord,
} from '../types'
import { getRequest, postRequest } from '../index'

export interface OssUploadBatchResult {
  results: OssUploadResult[]
  total?: number
  success?: number
  written?: number
  reused?: number
  registered?: number
  confirmed?: number
  deferred?: number
  failed?: number
  waitingSjh?: number
  bah?: string
}

type OssUploadResponse = ApiResult<OssUploadBatchResult> & Partial<OssUploadBatchResult>

interface OssUrlResult {
  scanId: number
  ossUrl: string
}

export interface OssBrowserEntry {
  name: string
  key: string
  directory: boolean
  size: number
  lastModified?: string | null
  etag?: string | null
  storageClass?: string | null
}

export interface OssBrowserPage {
  configured: boolean
  bucket?: string
  endpoint?: string
  region?: string
  rootPrefix: string
  prefix: string
  entries: OssBrowserEntry[]
  nextContinuationToken?: string | null
  truncated: boolean
  maxKeys: number
  loadedDirectories: number
  loadedFiles: number
  loadedBytes: number
}

export interface MigrationJob {
  id?: number
  status?: string
  mode?: 'pilot' | 'batch' | 'full' | 'auto' | string
  scopeValue?: string
  migrationUnit?: 'scan' | 'archive'
  minSjh?: string
  maxSjh?: string
  currentArchiveSjh?: string
  currentArchiveTotal?: number
  currentArchiveMigrated?: number
  retryRound?: number
  nextRetryAt?: string | null
  activeProcessingMs?: number
  observedAttempts?: number | null
  sourceReadNanos?: number | null
  sourceBytes?: number | null
  objectCheckNanos?: number | null
  putNanos?: number | null
  putRequestedBytes?: number | null
  putConfirmedBytes?: number | null
  reusedBytes?: number | null
  databaseNanos?: number | null
  rateWaitNanos?: number | null
  processedBytes?: number
  imageConcurrency?: number
  maxImagesPerSecond?: number
  processedImages?: number
  failedImages?: number
  requestedCount?: number
  maxScanId?: number
  pauseRequested?: boolean
  pauseReason?: string
  cancelRequested?: boolean
  totalCount?: number
  processedCount?: number
  failedCount?: number
  rate?: number
  errorMessage?: string
  createdBy?: string
  startedAt?: string
  completedAt?: string
  createdAt?: string
  updatedAt?: string
  reused?: boolean
}

export interface MigrationReadiness {
  ready: boolean
  ossConfigured: boolean
  ossConnection?: { status: string, message: string, checkedAt?: string | null, loadedGeneration: number }
  sourcePathConfigured: boolean
  sourcePathReadable: boolean
  noActiveJob: boolean
  pendingCount: number
  sampleSize: number
  sampleReadableCount: number
  sampleMissingCount: number
  sampleInvalidCount: number
  recommendedMode?: 'pilot' | 'batch' | string
  recommendedAction?: string
  activeJob?: MigrationJob
  warnings: string[]
}

export interface MigrationJobPayload {
  mode: 'pilot' | 'batch' | 'full' | 'auto'
  migrationUnit?: 'scan' | 'archive'
  minSjh?: string
  maxSjh?: string
  limit?: number
  folder?: string
  confirmation?: string
}

export interface MigrationScanRecord extends ScanRecord {
  migrationAttempts?: number | null
  migrationErrorCode?: string
  migrationNextRetryAt?: string | null
  migrationUpdatedAt?: string | null
}

export interface MigrationRecordQuery {
  limit?: number
  folder?: string
  bah?: string
  sjh?: string
}

export interface MigrationRecordResult {
  list: MigrationScanRecord[]
  returned: number
  limit: number
  hasMore: boolean
}

export function uploadToOss(scanIds: number[]): Promise<OssUploadResponse> {
  return postRequest<OssUploadBatchResult, { scanIds: number[] }>('/api/v1/oss/upload', { scanIds }, { retry: false, skipGlobalError: true }) as Promise<OssUploadResponse>
}

export function uploadByBah(bah: string, sjh?: string): Promise<OssUploadResponse> {
  return postRequest<OssUploadBatchResult>(`/api/v1/oss/upload/archive/v2/bah/${encodeURIComponent(bah)}`, sjh ? { sjh } : undefined, { retry: false, skipGlobalError: true }) as Promise<OssUploadResponse>
}

export function getOssUrl(scanId: number) {
  return getRequest<OssUrlResult>(`/api/v1/oss/url/${scanId}`)
}

export function browseOssObjects(
  params: { prefix?: string, continuationToken?: string, maxKeys?: number } = {},
  signal?: AbortSignal,
) {
  return getRequest<OssBrowserPage>('/api/v1/oss/browser', { params, signal, skipGlobalError: true })
}

export function getOssBrowserUrl(key: string, signal?: AbortSignal) {
  return getRequest<{ key: string, ossUrl: string }>('/api/v1/oss/browser/url', { params: { key }, signal, skipGlobalError: true })
}

export function getMigrationStatistics(signal?: AbortSignal) {
  return getRequest<MigrationStatistics>('/api/v1/oss/migration/statistics', { signal })
}

export function getMigrationReadiness(sampleSize = 100) {
  return getRequest<MigrationReadiness>('/api/v1/oss/migration/readiness', { params: { sampleSize } })
}

export function getPendingMigrations(params: { limit?: number, folder?: string } = {}) {
  return getRequest<{ list: ScanRecord[], total: number, limit?: number }>('/api/v1/oss/migration/pending', { params })
}

export function getPendingManagementRecords(params: MigrationRecordQuery = {}) {
  return getRequest<MigrationRecordResult>('/api/v1/oss/migration/management/pending', { params })
}

export function getWaitingSjhRecords(params: MigrationRecordQuery = {}) {
  return getRequest<MigrationRecordResult>('/api/v1/oss/migration/management/waiting-sjh', { params })
}

export function getPendingFolders(signal?: AbortSignal) {
  return getRequest<{ folder: string, cnt: number }[]>('/api/v1/oss/migration/pending-folders', { signal })
}

export function getMigrationLogs(
  params: { status?: string, scanId?: number, page?: number, size?: number } = {},
) {
  return getRequest<PaginatedResult<MigrationLogRecord>>('/api/v1/oss/migration/management/logs', { params })
}

export function createMigrationJob(payload: MigrationJobPayload) {
  return postRequest<MigrationJob, MigrationJobPayload>('/api/v1/oss/migration/jobs', payload, { retry: false })
}

export function cancelMigrationJob(id: number) {
  return postRequest<MigrationJob>(`/api/v1/oss/migration/jobs/${id}/cancel`, undefined, { retry: false })
}

export function retryMigrationScans(scanIds: number[]) {
  return postRequest<{ updated: number }, { scanIds: number[] }>('/api/v1/oss/migration/retry', { scanIds })
}

export function getMigrationJob(id: number) {
  return getRequest<MigrationJob>(`/api/v1/oss/migration/jobs/${id}`)
}

export function getMigrationJobs(params: { page?: number, size?: number } = {}) {
  return getRequest<PaginatedResult<MigrationJob>>('/api/v1/oss/migration/jobs', { params })
}

export interface MigrationArchiveRecord {
  id: number
  jobId: number
  retryRound?: number
  archiveId: number
  sjh: string
  bah?: string
  status: string
  totalCount: number
  migratedCount: number
  initialMigratedCount: number
  processedImages: number
  failedImages: number
  migratedBytes: number
  startedAt: string
  endedAt?: string | null
  completedAt?: string | null
  updatedAt?: string
}
export interface MigrationArchiveSummary {
  completed: number
  incomplete: number
  today: number
  images: number
  bytes: number
  daily?: { day: string, completed: number }[]
}
export function pauseMigrationJob(id: number) {
  return postRequest<MigrationJob>(`/api/v1/oss/migration/jobs/${id}/pause`, undefined, { retry: false })
}
export function resumeMigrationJob(id: number) {
  return postRequest<MigrationJob>(`/api/v1/oss/migration/jobs/${id}/resume`, undefined, { retry: false })
}
export function getMigrationArchiveHistory(params: { status?: string, code?: string, page?: number, size?: number } = {}, signal?: AbortSignal) {
  return getRequest<PaginatedResult<MigrationArchiveRecord>>('/api/v1/oss/migration/archives', { params, signal, skipGlobalError: true })
}
export function getMigrationArchiveSummary(signal?: AbortSignal) {
  return getRequest<MigrationArchiveSummary>('/api/v1/oss/migration/archives/summary', { signal, skipGlobalError: true })
}

export interface MigrationArchiveCandidate { sjh: string, totalCount: number, migratedCount: number }
export interface MigrationArchiveIssue { scanId: number, status?: string | null, errorCode?: string | null, attempts?: number | null, nextRetryAt?: string | null }
export function getNextMigrationArchives(signal?: AbortSignal) {
  return getRequest<MigrationArchiveCandidate[]>('/api/v1/oss/migration/archives/next', { signal, skipGlobalError: true })
}
export function getMigrationArchiveIssues(id: number, afterId = 0, signal?: AbortSignal) {
  return getRequest<{ list: MigrationArchiveIssue[], hasMore: boolean, nextAfterId: number }>(`/api/v1/oss/migration/archives/${id}/unmigrated`, { params: { afterId, limit: 20 }, signal, skipGlobalError: true })
}
