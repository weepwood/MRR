import type { MigrationJob } from '@/api/modules/oss'

function duration(ms: number | undefined) {
  if (ms == null || !Number.isFinite(ms) || ms < 0) { return '—' }
  const seconds = Math.ceil(ms / 1000)
  if (seconds < 60) { return `${seconds} 秒` }
  if (seconds < 3600) { return `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒` }
  return `${Math.floor(seconds / 3600)} 时 ${Math.floor(seconds % 3600 / 60)} 分`
}

export function migrationPerformance(job?: MigrationJob) {
  const ms = job?.activeProcessingMs
  const seconds = typeof ms === 'number' && Number.isFinite(ms) && ms > 0 ? ms / 1000 : 0
  const successful = Math.max(0, (job?.processedImages ?? 0) - (job?.failedImages ?? 0))
  const imagesPerSecond = seconds && Number.isFinite(successful) ? successful / seconds : undefined
  const bytes = job?.processedBytes
  const bytesPerSecond = seconds && typeof bytes === 'number' && Number.isFinite(bytes) && bytes >= 0 ? bytes / seconds : undefined
  const remaining = (job?.currentArchiveTotal ?? 0) - (job?.currentArchiveMigrated ?? 0)
  const canEstimate = job?.status === 'running' && !job.pauseRequested && !job.nextRetryAt
    && successful >= 10 && Number.isFinite(remaining) && remaining > 0 && imagesPerSecond != null && imagesPerSecond > 0
  return {
    imagesPerSecond,
    bytesPerSecond,
    activeDuration: duration(ms),
    estimatedRemaining: canEstimate ? `约 ${duration(remaining / imagesPerSecond! * 1000)}` : '—',
  }
}
