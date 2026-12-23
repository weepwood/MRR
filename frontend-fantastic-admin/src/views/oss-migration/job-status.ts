import type { MigrationJob } from '@/api/modules/oss'

export const TERMINAL_STATUSES = new Set(['cancelled', 'interrupted', 'completed', 'completed_with_errors', 'failed', 'paused'])

export const ACTIVE_STATUSES = new Set(['pending', 'running', 'cancelling', 'paused'])

export function validJob(job: MigrationJob | undefined, id: number): job is MigrationJob & { id: number, status: string } {
  return Number.isSafeInteger(id) && id > 0 && job?.id === id && !!job.status && (ACTIVE_STATUSES.has(job.status) || TERMINAL_STATUSES.has(job.status))
}
