import type { CensusJob, CensusKind, CensusObservation } from '@/api/modules/census'
import { demoError, demoOk, hoursAgo } from './response'

type Job = CensusJob & { kind: CensusKind, creationKey?: string }
const jobs: Job[] = [
  { id: '1', kind: 'SHELF', status: 'COMPLETED', processed: 6, total: 6, start_sjh: '100001', end_sjh: '100006', revision: '1', rule_version: 1, auto_run: false, consecutive_failures: 0, last_failure: null, next_attempt_at: null, created_at: hoursAgo(3), updated_at: hoursAgo(2) },
  { id: '2', kind: 'SCAN', status: 'PAUSED', processed: 4, upper_id: 8, after_id: 4, anomaly_count: 3, inactive_count: 0, verified_count: 1, revision: '2', rule_version: 1, auto_run: false, consecutive_failures: 0, last_failure: null, next_attempt_at: null, created_at: hoursAgo(3), updated_at: hoursAgo(1) },
]
let nextId = 3
function shelfRow(number: string): CensusObservation {
  const n = Number(BigInt(number) % BigInt(6))
  return {
    shelf_number: number,
    allocation_state: n === 0 ? 'VACANT' : n === 5 ? 'UNKNOWN' : 'ALLOCATED',
    master_state: n === 0 || n === 5 || n === 3 ? 'ABSENT' : 'PRESENT',
    statistics_state: n === 2 ? 'UNLINKED_CANDIDATE' : n === 3 ? 'MASTER_UNRESOLVED' : n === 4 ? 'CODE_CONFLICT' : n === 0 || n === 5 ? 'NO_MATCH_OBSERVED' : 'LINKED_MATCH',
    box_state: n === 1 || n === 2 || n === 4 ? 'LINKED_MATCH' : 'NO_MATCH_OBSERVED',
    patient_state: n === 1 || n === 2 || n === 4 ? 'BAH_MATCH_OBSERVED' : 'NOT_CHECKED',
    scan_state: n === 1 || n === 4 ? 'LINKED_ACTIVE_OBSERVED' : n === 2 ? 'NO_LINKED_ACTIVE_OBSERVED' : 'NOT_CHECKED',
    box_exception_observed: n === 4,
    observed_at: hoursAgo(2),
  }
}
function scanRows(job: Job): CensusObservation[] {
  return Array.from({ length: job.processed }, (_, i) => i + 1).filter(i => i % 4 !== 0).map(i => ({
    scan_id: i,
    link_state: i % 3 === 0 ? 'LINKED_WRONG_TARGET' : 'UNLINKED',
    candidate_state: i % 3 === 0 ? 'UNIQUE_CANDIDATE' : 'NO_CANDIDATE',
    observed_at: hoursAgo(1),
  }))
}
function shelfRows(job: Job) {
  return Array.from({ length: job.processed }, (_, i) => shelfRow((BigInt(job.start_sjh!) + BigInt(i)).toString()))
}
function matches(r: CensusObservation, filter: string) {
  switch (filter) {
    case 'GAP_UNVERIFIED': return r.allocation_state === 'UNKNOWN' && r.master_state === 'ABSENT'
    case 'VACANT_REGISTERED': return r.allocation_state === 'VACANT'
    case 'ALLOCATED_MASTER_ABSENT': return r.allocation_state === 'ALLOCATED' && r.master_state === 'ABSENT'
    case 'ALLOCATION_CONFLICT': return r.allocation_state === 'CONFLICT' || (r.allocation_state === 'VACANT' && (r.master_state !== 'ABSENT' || r.statistics_state !== 'NO_MATCH_OBSERVED' || r.box_state !== 'NO_MATCH_OBSERVED'))
    case 'MASTER_CONFLICT': return r.master_state === 'CONFLICT'
    case 'RELATION_CONFLICT': return [r.statistics_state, r.box_state].some(s => s === 'CODE_CONFLICT' || s === 'LINK_TARGET_CONFLICT')
    case 'UNLINKED': return [r.statistics_state, r.box_state].includes('UNLINKED_CANDIDATE')
    case 'LIMIT_REACHED': return [r.allocation_state, r.statistics_state, r.box_state].includes('LIMIT_REACHED')
    case 'SCAN_NO_LINKED_ACTIVE': return r.scan_state === 'NO_LINKED_ACTIVE_OBSERVED'
    case 'BOX_EXCEPTION': return r.box_exception_observed
    default: return true
  }
}
function page<T>(rows: T[], cursor: (row: T) => string, limit: number) {
  const result = rows.slice(0, limit)
  return demoOk({ rows: result, nextCursor: rows.length > limit ? cursor(result[result.length - 1]) : null })
}
function commandJob(job: Job) {
  return { id: job.id, status: job.status, revision: job.revision, processed: job.processed, total: job.total, anomalyCount: job.anomaly_count, inactiveCount: job.inactive_count, verifiedCount: job.verified_count, consecutiveFailures: job.consecutive_failures, lastFailure: job.last_failure, nextAttemptAt: job.next_attempt_at }
}
export function demoCensusJobs(query: Record<string, unknown>) {
  const kind = query.kind
  const before = query.before ? Number(query.before) : Infinity
  return page(jobs.filter(j => j.kind === kind && Number(j.id) < before).sort((a, b) => Number(b.id) - Number(a.id)), j => j.id, 20)
}
export function demoCensusSummary(kind: CensusKind, id: string) {
  const job = jobs.find(j => j.kind === kind && j.id === id)
  if (!job) { return demoError(404, '演示任务不存在') }
  const counts = new Map<string, number>()
  const add = (parts: string[]) => {
    const key = JSON.stringify(parts)
    counts.set(key, (counts.get(key) ?? 0) + 1)
  }
  if (kind === 'SCAN') {
    scanRows(job).forEach(r => add([r.link_state!, r.candidate_state!]))
    return demoOk({ job: commandJob(job), categories: Array.from(counts, ([key, observed_count]) => {
      const [link_state, candidate_state] = JSON.parse(key)
      return { link_state, candidate_state, observed_count }
    }), classifiedAnomalies: job.anomaly_count, categoryCoverageComplete: true })
  }
  shelfRows(job).forEach((r) => {
    for (const [dimension, state] of [['ALLOCATION', r.allocation_state], ['MASTER', r.master_state], ['STATISTICS', r.statistics_state], ['BOX', r.box_state], ['PATIENT', r.patient_state], ['SCAN', r.scan_state], ['BOX_EXCEPTION', r.box_exception_observed ? 'OBSERVED' : 'NOT_OBSERVED']]) { add([dimension!, state!]) }
  })
  return demoOk({ job: commandJob(job), categories: Array.from(counts, ([key, observed_count]) => {
    const [dimension, state] = JSON.parse(key)
    return { dimension, state, observed_count }
  }) })
}
export function demoCensusRows(kind: CensusKind, id: string, query: Record<string, unknown>) {
  const job = jobs.find(j => j.kind === kind && j.id === id)
  if (!job) { return demoError(404, '演示任务不存在') }
  if (kind === 'SCAN') {
    return page(scanRows(job).filter(r => r.scan_id! > Number(query.after ?? -2147483649) && (!query.link || r.link_state === query.link) && (!query.candidate || r.candidate_state === query.candidate)), r => String(r.scan_id), 50)
  }
  return page(shelfRows(job).filter(r => BigInt(r.shelf_number!) > BigInt(String(query.after ?? '0')) && matches(r, String(query.filter ?? 'ALL'))), r => r.shelf_number!, 50)
}
export function demoCensusCreate(kind: CensusKind, body: Record<string, unknown>) {
  const creationKey = String(body.creationKey ?? '')
  const auto = body.automatic === true
  const previous = jobs.find(j => j.kind === kind && j.creationKey === creationKey)
  if (previous) {
    if (previous.auto_run !== auto || (kind === 'SHELF' && (previous.start_sjh !== body.from || previous.end_sjh !== body.to))) { return demoError(409, '创建请求参数已变化') }
    return demoOk(commandJob(previous))
  }
  if (jobs.some(j => j.kind === kind && ['READY', 'PAUSED'].includes(j.status))) { return demoError(409, '已有未结束的普查') }
  if (!creationKey) { return demoError(400, '需要创建请求标识') }
  let range = {}
  if (kind === 'SHELF') {
    const from = String(body.from ?? '')
    const to = String(body.to ?? '')
    if (!/^\d+$/.test(from) || !/^\d+$/.test(to) || BigInt(from) <= BigInt(0) || BigInt(to) < BigInt(from) || BigInt(to) - BigInt(from) >= BigInt(100000)) { return demoError(400, '无效区间') }
    range = { start_sjh: from, end_sjh: to, total: Number(BigInt(to) - BigInt(from) + BigInt(1)) }
  }
  else { range = { upper_id: 8, after_id: -2147483649, anomaly_count: 0, inactive_count: 0, verified_count: 0 } }
  const job: Job = { id: String(nextId++), kind, creationKey, status: 'READY', processed: 0, revision: '0', rule_version: 1, auto_run: auto, consecutive_failures: 0, last_failure: null, next_attempt_at: null, created_at: hoursAgo(0), updated_at: hoursAgo(0), ...range }
  jobs.push(job)
  return demoOk(commandJob(job))
}
export function demoCensusCommand(kind: CensusKind, id: string, action: string, body: Record<string, unknown>) {
  const job = jobs.find(j => j.kind === kind && j.id === id)
  if (!job) { return demoError(404, '演示任务不存在') }
  if (job.revision !== body.revision) { return demoError(409, '普查任务版本已变化，请刷新') }
  if (action === 'PAUSE' && job.status === 'READY') { job.status = 'PAUSED' }
  else if (action === 'RESUME' && job.status === 'PAUSED') { job.status = 'READY' }
  else if (action === 'CANCEL' && ['READY', 'PAUSED'].includes(job.status)) { job.status = 'CANCELLED' }
  else if (action === 'ADVANCE' && job.status === 'READY') {
    const total = kind === 'SHELF' ? job.total! : job.upper_id!
    job.processed = Math.min(total, job.processed + (kind === 'SHELF' ? 50 : 250))
    if (kind === 'SCAN') { job.after_id = job.processed; job.anomaly_count = scanRows(job).length; job.verified_count = job.processed - job.anomaly_count }
    if (job.processed === total) { job.status = 'COMPLETED' }
  }
  else { return demoError(409, '任务当前不能执行此操作') }
  job.revision = String(Number(job.revision) + 1)
  job.updated_at = hoursAgo(0)
  return demoOk(commandJob(job))
}

// Demonstration only: assign stable synthetic keys to the already observed issues.
function demoObservedShelf(row: CensusObservation) {
  return row.scan_id === 3 ? '0' : String(100001 + Math.floor((row.scan_id! - 1) / 2))
}
export function demoCensusShelfGroups(id: string, query: Record<string, unknown>) {
  const job = jobs.find(j => j.kind === 'SCAN' && j.id === id)
  if (!job) { return demoError(404, '演示任务不存在') }
  const rows = scanRows(job)
  const counts = new Map<string, { observed_shelf: string, observed_count: number, unlinked_count: number, no_candidate_count: number }>()
  for (const row of rows) {
    const shelf = demoObservedShelf(row)
    const group = counts.get(shelf) ?? { observed_shelf: shelf, observed_count: 0, unlinked_count: 0, no_candidate_count: 0 }
    group.observed_count++
    if (row.link_state === 'UNLINKED') { group.unlinked_count++ }
    if (row.candidate_state === 'NO_CANDIDATE') { group.no_candidate_count++ }
    counts.set(shelf, group)
  }
  const unresolved = counts.get('0')?.observed_count ?? 0
  const filtered = [...counts.values()].filter(r => Number(r.observed_shelf) > Number(query.after ?? -1)).sort((a, b) => Number(a.observed_shelf) - Number(b.observed_shelf))
  return demoOk({ page: page(filtered, r => r.observed_shelf, 50).data, totalAnomalies: rows.length, attributed: rows.length - unresolved, unresolved, unclassified: 0, jobComplete: job.status === 'COMPLETED' })
}
export function demoCensusShelfIssues(id: string, shelf: string, query: Record<string, unknown>) {
  const job = jobs.find(j => j.kind === 'SCAN' && j.id === id)
  if (!job) { return demoError(404, '演示任务不存在') }
  return page(scanRows(job).filter(r => demoObservedShelf(r) === shelf && r.scan_id! > Number(query.after ?? -2147483649)), r => String(r.scan_id), 50)
}

// Sparse synthetic review events; never mutate the underlying observation.
const reviewEvents = new Map<string, import('@/api/modules/census').CensusReviewEvent[]>()
function reviewObservation(kind: string, id: string, entity: string) {
  const job = jobs.find(j => j.kind === kind && j.id === id)
  if (!job) { return undefined }
  return kind === 'SCAN' ? scanRows(job).find(r => String(r.scan_id) === entity) : shelfRows(job).find(r => r.shelf_number === entity)
}
function reviewable(kind: string, row: CensusObservation) {
  if (kind === 'SCAN') { return true }
  return row.allocation_state !== 'VACANT' || row.master_state !== 'ABSENT'
    || row.statistics_state !== 'NO_MATCH_OBSERVED' || row.box_state !== 'NO_MATCH_OBSERVED'
    || !!row.box_exception_observed
}
export function demoCensusReview(kind: string, job: string, entity: string, query: Record<string, unknown>) {
  const observation = reviewObservation(kind, job, entity)
  if (!observation) { return demoError(404, '历史观测不存在') }
  const events = reviewEvents.get(JSON.stringify([kind, job, entity])) ?? []
  const before = Number(query.before ?? 0)
  const history = events.filter(e => !before || e.revision < before)
  return demoOk({ writable: true, reviewable: reviewable(kind, observation), status: events[0]?.status ?? 'OPEN', revision: events[0]?.revision ?? 0, events: history.slice(0, 50), nextBefore: history.length > 50 ? history[49].revision : null })
}
export function demoCensusReviewDecision(kind: string, job: string, entity: string, body: Record<string, unknown>) {
  const observation = reviewObservation(kind, job, entity)
  if (!observation) { return demoError(404, '历史观测不存在') }
  if (!reviewable(kind, observation)) { return demoError(409, '当前观测无待复核信号') }
  const key = JSON.stringify([kind, job, entity])
  const events = reviewEvents.get(key) ?? []
  const revision = events[0]?.revision ?? 0
  const current = events[0]?.status ?? 'OPEN'
  if (body.expectedRevision !== revision) { return demoError(409, '复核版本已变化，请刷新') }
  const status = body.action === 'CONFIRM' && current === 'OPEN'
    ? 'CONFIRMED'
    : body.action === 'DEFER' && current === 'OPEN'
      ? 'DEFERRED'
      : body.action === 'REOPEN' && current !== 'OPEN' ? 'OPEN' : null
  if (!status) { return demoError(409, '当前复核状态不允许此操作') }
  const event = { revision: revision + 1, status, actorId: '42', occurredAt: hoursAgo(0) } as const
  reviewEvents.set(key, [event, ...events])
  return demoOk(event)
}

export function demoCensusRecheck(kind: string, job: string, entity: string) {
  const row = reviewObservation(kind, job, entity)
  if (!row) { return demoError(404, '历史观测不存在') }
  const scan = kind === 'SCAN'
  const dimensions = scan
    ? [['LINK', row.link_state], ['CANDIDATE', row.candidate_state]]
    : [['ALLOCATION', row.allocation_state], ['MASTER', row.master_state], ['STATISTICS', row.statistics_state], ['BOX', row.box_state], ['PATIENT', row.patient_state], ['SCAN', row.scan_state], ['BOX_EXCEPTION', row.box_exception_observed ? 'OBSERVED' : 'NOT_OBSERVED']]
  const unknown = scan && demoObservedShelf(row) === '0'
  return demoOk({
    outcome: scan ? unknown ? 'IDENTITY_EVIDENCE_INSUFFICIENT' : 'CURRENT_LINK_ANOMALY' : 'OBSERVATION_UNCHANGED',
    identityComparison: scan ? unknown ? 'HISTORICAL_SHELF_UNAVAILABLE' : 'SAME_SHELF_OBSERVED' : 'SAME_SHELF_QUERY',
    historicalObservedAt: row.observed_at,
    currentObservedAt: hoursAgo(0),
    comparisons: dimensions.map(([dimension, state]) => ({ dimension, historical: state, current: state })),
  })
}
