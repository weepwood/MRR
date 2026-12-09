import type { createMigrationJournal } from './migration-journal'
import type { MockScanRecord } from './records'
import type { MigrationArchiveRecord, MigrationJob, MigrationJobPayload } from '@/api/modules/oss'
import { migrationSnapshot } from './migration'
import { demoMigrationJournal } from './migration-journal'
import { demoRecords } from './records'
import { boundedInt } from './response'

const interval = 1000
interface ArchiveGroup { sjh: string, archiveId: number, ids: number[] }

function archiveGroups(scans: MockScanRecord[], eligible: MockScanRecord[], minSjh?: string, maxSjh?: string) {
  const key = (v: string) => v.trim().replace(/^0+(?=\d)/, '')
  const compare = (a: string, b: string) => key(a).length - key(b).length || key(a).localeCompare(key(b))
  const groups = new Map<number, ArchiveGroup>()
  for (const scan of eligible) {
    if (scan.archiveId == null) { continue }
    const canonical = scans.find(item => item.archiveId === scan.archiveId && /^\d{4,}$/.test(item.sjh.trim()))?.sjh
    if (!canonical || compare(scan.sjh, canonical) !== 0 || (minSjh && compare(canonical, minSjh) < 0) || (maxSjh && compare(canonical, maxSjh) > 0)) { continue }
    const group = groups.get(scan.archiveId) ?? { sjh: canonical, archiveId: scan.archiveId, ids: [] }
    group.ids.push(scan.id)
    groups.set(scan.archiveId, group)
  }
  return [...groups.values()].sort((a, b) => compare(b.sjh, a.sjh) || b.archiveId - a.archiveId)
}
function groupIds(groups: ArchiveGroup[]) { return groups.flatMap(group => group.ids.sort((a, b) => a - b)) }

export function createMigrationJobs(scans: MockScanRecord[], journal: ReturnType<typeof createMigrationJournal>) {
  const jobs: MigrationJob[] = []
  let nextId = 1
  let nextBookId = 1
  const history: MigrationArchiveRecord[] = []
  let work: { job: MigrationJob, ids: number[], nextAt: number, groups?: ArchiveGroup[], cursor: number, groupCursor: number, snapshot: number, waitUntil?: number } | undefined

  function advance(now = Date.now()) {
    if (!work || work.job.status === 'paused' || now < work.nextAt) { return }
    const job = work.job
    if (job.status === 'pending') {
      job.status = 'running'
      job.startedAt ??= new Date(work.nextAt).toISOString()
      work.nextAt += interval
    }
    while (work && now >= work.nextAt) {
      if (work.waitUntil != null) {
        const at = work.waitUntil
        const eligible = migrationSnapshot(scans, at).pending.filter(scan => scan.id <= work!.snapshot && scan.migrationStatus === 'retry_wait' && (scan.migrationAttempts ?? 0) < 3)
        const groups = archiveGroups(scans, eligible)
        job.retryRound = (job.retryRound ?? 0) + 1
        job.nextRetryAt = undefined
        work.waitUntil = undefined
        work.groups = groups
        work.ids = groupIds(groups)
        work.cursor = 0
        work.groupCursor = 0
        if (!work.ids.length) {
          job.status = 'completed_with_errors'
          job.completedAt = new Date(at).toISOString()
          job.totalCount = job.processedCount
          job.rate = 100
          work = undefined
          break
        }
      }
      const ids = work.ids
      const index = work.cursor++
      const at = work.nextAt
      const group = work.groups?.[work.groupCursor]
      const members = group ? scans.filter(scan => scan.archiveId === group.archiveId && scan.uploadFlag !== 0 && scan.id <= work!.snapshot) : []
      let book = group && job.mode === 'auto' ? history.find(item => item.jobId === job.id && item.archiveId === group.archiveId && (item.retryRound ?? 0) === (job.retryRound ?? 0)) : undefined
      if (group && job.mode === 'auto' && !book) {
        book = {
          id: nextBookId++,
          jobId: job.id!,
          retryRound: job.retryRound ?? 0,
          archiveId: group.archiveId,
          sjh: group.sjh,
          bah: members[0]?.bah,
          status: 'running',
          totalCount: members.length,
          migratedCount: members.filter(scan => scan.ossUrl).length,
          initialMigratedCount: members.filter(scan => scan.ossUrl).length,
          processedImages: 0,
          failedImages: 0,
          migratedBytes: 0,
          startedAt: new Date(at).toISOString(),
          updatedAt: new Date(at).toISOString(),
        }
        history.unshift(book)
      }
      const result = journal.upload([ids[index]], at)
      const unsuccessful = result.results.filter(item => item.status !== 'success' && item.status !== 'skipped').length
      if (group) {
        job.currentArchiveSjh = group.sjh
        job.currentArchiveTotal = members.length
        job.currentArchiveMigrated = members.filter(scan => scan.ossUrl).length
        job.processedImages = (job.processedImages ?? 0) + 1
        job.failedImages = (job.failedImages ?? 0) + unsuccessful
        if (job.mode === 'auto') {
          const bytes = result.results.filter(item => item.status === 'success').reduce((total, item) => total + (item.fileSize ?? 0), 0)
          job.activeProcessingMs = (job.activeProcessingMs ?? 0) + interval
          job.processedBytes = (job.processedBytes ?? 0) + bytes
          // Synthetic demo timings; never actual hospital storage measurements.
          job.observedAttempts = (job.observedAttempts ?? 0) + 1
          job.sourceReadNanos = (job.sourceReadNanos ?? 0) + interval * 350000
          job.objectCheckNanos = (job.objectCheckNanos ?? 0) + interval * 50000
          job.putNanos = (job.putNanos ?? 0) + interval * 450000
          job.databaseNanos = (job.databaseNanos ?? 0) + interval * 100000
          job.rateWaitNanos = job.rateWaitNanos ?? 0
          job.sourceBytes = (job.sourceBytes ?? 0) + bytes
          job.putRequestedBytes = (job.putRequestedBytes ?? 0) + bytes
          job.putConfirmedBytes = (job.putConfirmedBytes ?? 0) + bytes
          job.reusedBytes = job.reusedBytes ?? 0
        }
        if (book) {
          book.totalCount = members.length
          book.migratedCount = job.currentArchiveMigrated
          book.processedImages++
          book.failedImages += unsuccessful
          book.migratedBytes += result.results.filter(item => item.status === 'success').reduce((total, item) => total + (item.fileSize ?? 0), 0)
          book.updatedAt = new Date(at).toISOString()
        }
        if (ids[index] === group.ids[group.ids.length - 1]) {
          if (book) {
            book.status = book.migratedCount === book.totalCount ? 'completed' : book.migratedCount ? 'partial' : 'failed'
            book.endedAt = new Date(at).toISOString()
            if (book.status === 'completed') { book.completedAt = book.endedAt }
          }
          const previous = book ? history.find(item => item.jobId === job.id && item.archiveId === group.archiveId && (item.retryRound ?? 0) < (job.retryRound ?? 0)) : undefined
          const incomplete = job.currentArchiveMigrated !== job.currentArchiveTotal
          if (!previous) {
            job.processedCount = (job.processedCount ?? 0) + 1
            if (incomplete) { job.failedCount = (job.failedCount ?? 0) + 1 }
          }
          else if (previous.status === 'completed' && incomplete) { job.failedCount = (job.failedCount ?? 0) + 1 }
          else if (previous.status !== 'completed' && !incomplete) { job.failedCount = Math.max(0, (job.failedCount ?? 0) - 1) }
          work.groupCursor++
        }
      }
      else {
        job.processedCount = index + 1
        job.failedCount = (job.failedCount ?? 0) + unsuccessful
      }
      job.rate = job.mode === 'auto' ? 0 : Math.round((job.processedCount ?? 0) * 100 / (job.totalCount ?? 1))
      job.updatedAt = new Date(at).toISOString()
      if (work.cursor === ids.length) {
        const retryDates = job.mode === 'auto'
          ? scans.filter(scan =>
              scan.id <= work!.snapshot && scan.archiveId != null && scan.uploadFlag !== 0 && !scan.ossUrl
              && /^\d{4,}$/.test(scan.sjh.trim()) && scan.migrationStatus === 'retry_wait' && (scan.migrationAttempts ?? 0) < 3,
            ).map(scan => Math.max(at, scan.migrationNextRetryAt ? Date.parse(scan.migrationNextRetryAt) : at)).filter(Number.isFinite)
          : []
        const next = retryDates.length ? Math.min(...retryDates) : undefined
        if (next != null && (job.retryRound ?? 0) < 3 && next - at <= 180000) {
          work.waitUntil = next
          work.nextAt = next
          job.nextRetryAt = new Date(next).toISOString()
          continue
        }
        if (next != null) { job.nextRetryAt = new Date(next).toISOString() }
        job.status = job.failedCount || next != null ? 'completed_with_errors' : 'completed'
        if (job.mode === 'auto') { job.totalCount = job.processedCount; job.rate = 100 }
        job.completedAt = job.updatedAt
        work = undefined
      }
      else {
        work.nextAt += interval
      }
    }
  }

  return {
    advance,
    active() {
      return work ? { ...work.job } : undefined
    },
    list() {
      return jobs.map(job => ({ ...job }))
    },
    create(payload: MigrationJobPayload, now = Date.now()) {
      advance(now)
      if (work) { return { ...work.job, reused: true } }
      const eligible = migrationSnapshot(scans, now).pending.filter(scan => !payload.folder || scan.folder === payload.folder)
      const archive = payload.migrationUnit === 'archive'
      const automatic = payload.mode === 'auto'
      if (automatic && (!archive || payload.limit != null || payload.folder || payload.minSjh || payload.maxSjh)) { return undefined }
      if (archive && ((!automatic && payload.mode !== 'batch') || payload.folder)) { return undefined }
      const limit = automatic ? scans.length : archive ? boundedInt(payload.limit, 100, 1000) : payload.mode === 'full' ? scans.length : boundedInt(payload.limit, 500, 10000)
      const groups = archive ? archiveGroups(scans, eligible, payload.minSjh, payload.maxSjh).slice(0, limit) : undefined
      const ids = groups ? groupIds(groups) : eligible.slice(0, limit).map(scan => scan.id)
      if (!ids.length) { return undefined }
      const job: MigrationJob = {
        id: nextId++,
        status: 'pending',
        mode: payload.mode,
        scopeValue: payload.folder,
        migrationUnit: archive ? 'archive' : 'scan',
        minSjh: payload.minSjh,
        maxSjh: payload.maxSjh,
        requestedCount: automatic ? undefined : limit,
        totalCount: automatic ? 0 : groups?.length ?? ids.length,
        retryRound: automatic ? 0 : undefined,
        activeProcessingMs: automatic ? 0 : undefined,
        processedBytes: automatic ? 0 : undefined,
        maxImagesPerSecond: automatic ? 0 : undefined,
        imageConcurrency: automatic ? 1 : undefined,
        processedImages: archive ? 0 : undefined,
        failedImages: archive ? 0 : undefined,
        processedCount: 0,
        failedCount: 0,
        rate: 0,
        createdBy: 'admin',
        createdAt: new Date(now).toISOString(),
      }
      jobs.unshift(job)
      work = { job, ids, groups, cursor: 0, groupCursor: 0, snapshot: Math.max(...scans.map(scan => scan.id)), nextAt: now + interval }
      return { ...job }
    },
    pause(id: number, now = Date.now()) {
      advance(now)
      if (!work || work.job.id !== id || work.job.mode !== 'auto' || work.job.status !== 'running') { return undefined }
      work.job.status = 'paused'
      work.job.pauseReason = 'USER'
      work.job.nextRetryAt = undefined
      work.job.updatedAt = new Date(now).toISOString()
      const book = history.find(item => item.jobId === id && item.status === 'running')
      if (book) { book.status = 'paused'; book.updatedAt = work.job.updatedAt }
      return { ...work.job }
    },
    resume(id: number, now = Date.now()) {
      if (!work || work.job.id !== id || work.job.status !== 'paused') { return undefined }
      work.job.status = 'running'
      work.job.pauseReason = undefined
      work.nextAt = work.waitUntil != null ? Math.max(work.waitUntil, now + interval) : now + interval
      if (work.waitUntil != null) { work.job.nextRetryAt = new Date(work.waitUntil).toISOString() }
      const book = history.find(item => item.jobId === id && item.status === 'paused')
      if (book) { book.status = 'running' }
      return { ...work.job }
    },
    history(status?: string, code?: string) {
      const key = (v?: string) => (v ?? '').trim().replace(/^0+(?=\d)/, '')
      return history.filter(row => (!status || row.status === status) && (!code || [row.sjh, row.bah].some(v => key(v) === key(code)))).map(row => ({ ...row }))
    },
    candidates(now = Date.now()) {
      const active = work
      if (active && active.job.mode !== 'auto') { return [] }
      if (active?.waitUntil != null) { return [] }
      if (active?.groups) {
        return active.groups.slice(active.groupCursor + (history.some(row => row.jobId === active.job.id && ['running', 'paused'].includes(row.status)) ? 1 : 0), active.groupCursor + 6).slice(0, 5).map((group) => {
          const members = scans.filter(scan => scan.archiveId === group.archiveId && scan.uploadFlag !== 0)
          return { sjh: group.sjh, totalCount: members.length, migratedCount: members.filter(scan => scan.ossUrl).length }
        })
      }
      const groups = new Map<number, string>()
      for (const scan of migrationSnapshot(scans, now).pending) {
        if (scan.archiveId == null) { continue }
        const canonical = scans.find(item => item.archiveId === scan.archiveId && /^\d{4,}$/.test(item.sjh))?.sjh
        if (canonical && canonical === scan.sjh) { groups.set(scan.archiveId, canonical) }
      }
      return [...groups.entries()].sort((a, b) => b[1].length - a[1].length || b[1].localeCompare(a[1]) || b[0] - a[0]).slice(0, 5).map(([id, sjh]) => {
        const members = scans.filter(scan => scan.archiveId === id && scan.uploadFlag !== 0)
        return { sjh, totalCount: members.length, migratedCount: members.filter(scan => scan.ossUrl).length }
      })
    },
    issues(recordId: number, afterId = 0, limit = 20) {
      const row = history.find(item => item.id === recordId)
      if (!row) { return undefined }
      const all = scans.filter(scan => scan.archiveId === row.archiveId && scan.uploadFlag && !scan.ossUrl && scan.id > afterId).sort((a, b) => a.id - b.id)
      const list = all.slice(0, limit).map(scan => ({ scanId: scan.id, status: scan.migrationStatus, errorCode: scan.migrationErrorCode, attempts: scan.migrationAttempts, nextRetryAt: scan.migrationNextRetryAt }))
      return { list, hasMore: all.length > limit, nextAfterId: list.at(-1)?.scanId ?? afterId }
    },
    summary(now = Date.now()) {
      const day = new Date(now).toLocaleDateString('en-CA')
      return {
        completed: history.filter(row => row.status === 'completed').length,
        incomplete: history.filter(row => ['partial', 'failed'].includes(row.status)).length,
        today: history.filter(row => row.completedAt && new Date(row.completedAt).toLocaleDateString('en-CA') === day).length,
        images: history.reduce((sum, row) => sum + row.processedImages, 0),
        bytes: history.reduce((sum, row) => sum + row.migratedBytes, 0),
        daily: Array.from({ length: 7 }, (_, index) => {
          const date = new Date(now)
          date.setDate(date.getDate() - 6 + index)
          const day = date.toLocaleDateString('en-CA')
          return { day, completed: history.filter(row => row.completedAt && new Date(row.completedAt).toLocaleDateString('en-CA') === day).length }
        }),
      }
    },
    cancel(id: number, now = Date.now()) {
      advance(now)
      if (!work || work.job.id !== id) { return undefined }
      const job = work.job
      job.status = 'cancelled'
      const book = history.find(item => item.jobId === id && ['running', 'paused'].includes(item.status))
      if (book) { book.status = 'cancelled'; book.endedAt = new Date(now).toISOString(); book.updatedAt = book.endedAt }
      job.cancelRequested = true
      job.nextRetryAt = undefined
      job.completedAt = new Date(now).toISOString()
      job.updatedAt = job.completedAt
      work = undefined
      return { ...job }
    },
  }
}

export const demoMigrationJobs = createMigrationJobs(demoRecords.scans, demoMigrationJournal)
