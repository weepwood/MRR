import type { CensusJob, CensusSummary } from '@/api/modules/census'

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}

function revision(value: unknown): value is string {
  return typeof value === 'string' && /^(?:0|[1-9]\d{0,18})$/.test(value)
    && BigInt(value) <= BigInt('9223372036854775807')
}

export function mergeCensusProgress(row: CensusJob, head: CensusSummary['job']): CensusJob {
  if (!head || row.id !== head.id || !revision(head.id) || head.id === '0'
    || !revision(head.revision) || !revision(row.revision) || BigInt(head.revision) < BigInt(row.revision)
    || !['READY', 'PAUSED', 'COMPLETED', 'CANCELLED'].includes(head.status)
    || !count(row.processed) || !count(head.processed) || head.processed < row.processed
    || (head.revision === row.revision && (head.processed !== row.processed || head.status !== row.status))
    || (['CANCELLED', 'COMPLETED'].includes(row.status) && head.status !== row.status)) {
    throw new Error('任务标识或进度不一致')
  }
  const updated = { ...row, status: head.status, revision: head.revision, processed: head.processed }
  if (row.total != null) {
    if (!count(head.total) || head.total !== row.total || head.processed > head.total
      || (head.status === 'COMPLETED' && head.processed !== head.total)) {
      throw new Error('上架号检查范围不一致')
    }
  }
  else {
    const { anomalyCount, inactiveCount, verifiedCount } = head
    if (!count(anomalyCount) || !count(inactiveCount) || !count(verifiedCount)
      || anomalyCount + inactiveCount + verifiedCount !== head.processed) {
      throw new Error('扫描分类计数与进度不一致')
    }
    updated.anomaly_count = anomalyCount
    updated.inactive_count = inactiveCount
    updated.verified_count = verifiedCount
  }
  if (count(head.consecutiveFailures)) {
    updated.consecutive_failures = head.consecutiveFailures
    updated.last_failure = head.lastFailure ?? null
    updated.next_attempt_at = head.nextAttemptAt ?? null
  }
  return updated
}

export function pendingCensusJobs(rows: CensusJob[]) {
  return rows.filter(job => job.status === 'PAUSED'
    || (job.status === 'READY' && (!job.auto_run || job.consecutive_failures > 0)))
}
