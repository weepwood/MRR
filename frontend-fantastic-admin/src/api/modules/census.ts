import { getRequest, postRequest } from '../index'

export type CensusKind = 'SCAN' | 'SHELF'
export type CensusAction = 'PAUSE' | 'RESUME' | 'CANCEL'
export interface CensusPage<T> { rows: T[], nextCursor: string | null }
export interface CensusJob {
  id: string
  status: 'READY' | 'PAUSED' | 'COMPLETED' | 'CANCELLED'
  processed: number
  revision: string
  rule_version: number
  auto_run: boolean
  consecutive_failures: number
  last_failure: string | null
  next_attempt_at: string | null
  created_at: string
  updated_at: string
  total?: number
  start_sjh?: string
  end_sjh?: string
  upper_id?: number
  after_id?: number
  anomaly_count?: number
  inactive_count?: number
  verified_count?: number
}
export interface CensusSummary {
  job: { id: string, processed: number, revision: string, status: CensusJob['status'], anomalyCount?: number, inactiveCount?: number, verifiedCount?: number, total?: number, consecutiveFailures?: number, lastFailure?: string | null, nextAttemptAt?: string | null }
  categories: { dimension?: string, state?: string, link_state?: string, candidate_state?: string, observed_count: number }[]
  classifiedAnomalies?: number
  categoryCoverageComplete?: boolean
}
export interface CensusObservation {
  shelf_number?: string
  scan_id?: number
  allocation_state?: string
  master_state?: string
  statistics_state?: string
  box_state?: string
  box_exception_observed?: boolean
  patient_state?: string
  scan_state?: string
  link_state?: string
  candidate_state?: string
  observed_at: string
}

const base = '/api/v1/system/data-relations/census'
export function listCensusJobs(kind: CensusKind, before?: string, signal?: AbortSignal) {
  return getRequest<CensusPage<CensusJob>>(`${base}/jobs`, { params: { kind, before, limit: 20 }, signal, skipGlobalError: true })
}
export function getCensusSummary(kind: CensusKind, id: string, signal?: AbortSignal) {
  return kind === 'SCAN'
    ? getRequest<CensusSummary>(`${base}/scan/${id}/summary`, { signal, skipGlobalError: true })
    : getRequest<CensusSummary>(`${base}/shelf/${id}/summary`, { signal, skipGlobalError: true })
}
export function getCensusMatrix(id: string, filter: string, after?: string, signal?: AbortSignal) {
  return getRequest<CensusPage<CensusObservation>>(`${base}/shelf/${id}/matrix`, { params: { filter, after, limit: 50 }, signal, skipGlobalError: true })
}
export function getCensusIssues(id: string, link?: string, candidate?: string, after?: string, signal?: AbortSignal) {
  return getRequest<CensusPage<CensusObservation>>(`${base}/scan/${id}/issues`, { params: { link, candidate, after, limit: 50 }, signal, skipGlobalError: true })
}
export function createCensusJob(kind: CensusKind, data: { creationKey: string, automatic: boolean, from?: string, to?: string }) {
  return kind === 'SCAN'
    ? postRequest<{ id: string }>(`${base}/scan/jobs`, data, { skipGlobalError: true })
    : postRequest<{ id: string }>(`${base}/shelf/jobs`, data, { skipGlobalError: true })
}
export function advanceCensusJob(kind: CensusKind, id: string, revision: string) {
  return kind === 'SCAN'
    ? postRequest(`${base}/scan/${id}/advance`, { revision }, { skipGlobalError: true })
    : postRequest(`${base}/shelf/${id}/advance`, { revision }, { skipGlobalError: true })
}
export function transitionCensusJob(kind: CensusKind, id: string, action: CensusAction, revision: string) {
  return kind === 'SCAN'
    ? postRequest(`${base}/scan/${id}/transition/${action}`, { revision }, { skipGlobalError: true })
    : postRequest(`${base}/shelf/${id}/transition/${action}`, { revision }, { skipGlobalError: true })
}

export interface CensusShelfGroup {
  observed_shelf: string
  observed_count: number
  unlinked_count: number
  no_candidate_count: number
}
export interface CensusShelfGroups {
  page: CensusPage<CensusShelfGroup>
  totalAnomalies: number
  attributed: number
  unresolved: number
  unclassified: number
  jobComplete: boolean
}
export function getCensusShelfGroups(id: string, after?: string, signal?: AbortSignal) {
  return getRequest<CensusShelfGroups>(`${base}/scan/${id}/shelf-groups`, { params: { after, limit: 50 }, signal, skipGlobalError: true })
}
export function getCensusShelfIssues(id: string, shelf: string, after?: string, signal?: AbortSignal) {
  return getRequest<CensusPage<CensusObservation>>(`${base}/scan/${id}/shelf-groups/${shelf}/issues`, { params: { after, limit: 50 }, signal, skipGlobalError: true })
}

export type CensusReviewAction = 'CONFIRM' | 'DEFER' | 'REOPEN'
export interface CensusReviewEvent {
  revision: number
  status: 'OPEN' | 'CONFIRMED' | 'DEFERRED'
  actorId: string
  occurredAt: string
}
export interface CensusReviewContext {
  writable: boolean
  reviewable: boolean
  status: CensusReviewEvent['status']
  revision: number
  events: CensusReviewEvent[]
  nextBefore: number | null
}
export interface CensusReviewTarget {
  kind: CensusKind
  job: string
  entity: string
}
export function getCensusReview(target: CensusReviewTarget, before = 0, signal?: AbortSignal) {
  const { kind, job, entity } = target
  return getRequest<CensusReviewContext>(`${base}/reviews/${kind}/${job}/${entity}`, { params: { before }, signal, skipGlobalError: true })
}
export function decideCensusReview(target: CensusReviewTarget, expectedRevision: number, action: CensusReviewAction) {
  const { kind, job, entity } = target
  return postRequest<CensusReviewEvent>(`${base}/reviews/${kind}/${job}/${entity}`, { expectedRevision, action }, { skipGlobalError: true })
}

export interface CensusRecheck {
  outcome: string
  identityComparison: string
  historicalObservedAt: string
  currentObservedAt: string
  comparisons: { dimension: string, historical: string | null, current: string | null }[]
}
export function recheckCensusObservation(target: CensusReviewTarget, signal?: AbortSignal) {
  const { kind, job, entity } = target
  return getRequest<CensusRecheck>(`${base}/rechecks/${kind}/${job}/${entity}`, { signal, skipGlobalError: true })
}
