import { describe, expect, it } from 'vitest'
import { createMigrationJobs } from './migration-jobs'
import { createMigrationJournal } from './migration-journal'
import { createDemoRecords } from './records'

describe('demo migration execution', () => {
  it('scopes and limits work, progresses once per elapsed interval and updates logs', () => {
    const { scans } = createDemoRecords()
    const journal = createMigrationJournal(scans)
    const jobs = createMigrationJobs(scans, journal)
    const now = Date.now()
    const job = jobs.create({ mode: 'pilot', limit: 1, folder: scans[0].folder }, now)!
    expect(job.totalCount).toBe(1)
    expect(job.status).toBe('pending')
    expect(jobs.create({ mode: 'batch' }, now)?.reused).toBe(true)
    jobs.advance(now + 1000)
    expect(jobs.list()[0].status).toBe('running')
    expect(jobs.list()[0].processedCount).toBe(0)
    jobs.advance(now + 2000)
    expect(jobs.list()[0].status).toBe('completed')
    expect(jobs.list()[0].processedCount).toBe(1)
    expect(scans[0].ossUrl).toMatch(/^data:image/)
    expect(journal.list({ scanId: 1, status: 'success' })).toHaveLength(1)
    jobs.advance(now + 100000)
    expect(journal.list({ scanId: 1, status: 'success' })).toHaveLength(1)
  })

  it('cancels without processing further records and rejects empty scopes', () => {
    const { scans } = createDemoRecords()
    const journal = createMigrationJournal(scans)
    const jobs = createMigrationJobs(scans, journal)
    const now = Date.now()
    expect(jobs.create({ mode: 'batch', folder: 'unknown' }, now)).toBeUndefined()
    const job = jobs.create({ mode: 'batch', limit: 3 }, now)!
    jobs.advance(now + 2000)
    expect(jobs.cancel(job.id!, now + 2000)?.status).toBe('cancelled')
    const count = jobs.list()[0].processedCount
    jobs.advance(now + 100000)
    expect(jobs.list()[0].processedCount).toBe(count)
    expect(jobs.active()).toBeUndefined()
    expect(jobs.cancel(job.id!, now + 100000)).toBeUndefined()
  })

  it('limits by archive, orders numerically, processes all pages and records incomplete books', () => {
    const { scans } = createDemoRecords()
    const now = Date.now()
    const fixture = scans.slice(0, 5).map((scan, index) => ({
      ...scan,
      archiveId: index < 2 ? 1 : index < 4 ? 2 : 3,
      sjh: index < 2 ? '09999' : index < 4 ? '100000' : '1000',
      uploadFlag: 1,
      ossUrl: undefined,
      migrationStatus: index === 1 ? 'failed' : 'not_migrated',
      migrationNextRetryAt: null,
      migrationAttempts: 0,
    }))
    const journal = createMigrationJournal(fixture)
    const jobs = createMigrationJobs(fixture, journal)
    const job = jobs.create({ mode: 'batch', migrationUnit: 'archive', limit: 2 }, now)!
    expect(job.totalCount).toBe(2)
    jobs.advance(now + 2000)
    expect(jobs.list()[0].currentArchiveSjh).toBe('100000')
    expect(jobs.list()[0].processedCount).toBe(0)
    jobs.advance(now + 3000)
    expect(jobs.list()[0].processedCount).toBe(1)
    jobs.advance(now + 4000)
    expect(jobs.list()[0]).toMatchObject({ status: 'completed_with_errors', processedCount: 2, failedCount: 1, processedImages: 3, currentArchiveSjh: '09999', currentArchiveTotal: 2, currentArchiveMigrated: 1 })
    expect(fixture[4].ossUrl).toBeUndefined()
    expect(jobs.create({ mode: 'batch', migrationUnit: 'archive', limit: 100 }, now + 5000)?.totalCount).toBe(1)
  })

  it('automatically processes all eligible books and preserves paused record identity and timestamps', () => {
    const { scans } = createDemoRecords()
    const fixture = scans.slice(0, 5).map((scan, index) => ({
      ...scan,
      archiveId: index < 3 ? 1 : 2,
      sjh: index < 3 ? '100000' : '09999',
      uploadFlag: 1,
      ossUrl: undefined,
      migrationStatus: index === 2 ? 'failed' : 'not_migrated',
      migrationNextRetryAt: null,
      migrationAttempts: 0,
    }))
    const journal = createMigrationJournal(fixture)
    const jobs = createMigrationJobs(fixture, journal)
    const now = Date.now()
    const job = jobs.create({ mode: 'auto', migrationUnit: 'archive' }, now)!
    expect(job.requestedCount).toBeUndefined()
    jobs.advance(now + 2000)
    const first = jobs.history()[0]
    expect(first.sjh).toBe('100000')
    expect(first.status).toBe('running')
    expect(jobs.pause(job.id!, now + 2000)?.status).toBe('paused')
    jobs.advance(now + 20000)
    expect(jobs.history()[0].processedImages).toBe(1)
    expect(jobs.create({ mode: 'auto', migrationUnit: 'archive' }, now + 20000)?.reused).toBe(true)
    expect(jobs.resume(job.id!, now + 20000)?.status).toBe('running')
    jobs.advance(now + 24000)
    expect(jobs.list()[0]).toMatchObject({ status: 'completed_with_errors', processedCount: 2, failedCount: 1, processedImages: 4 })
    const partial = jobs.history('partial', '100000')[0]
    expect(partial.id).toBe(first.id)
    expect(partial.startedAt).toBe(first.startedAt)
    expect(partial.endedAt).toBeTruthy()
    expect(partial.completedAt).toBeUndefined()
    expect(jobs.issues(partial.id)?.list).toHaveLength(1)
    expect(jobs.history('completed')).toHaveLength(1)
  })

  it('waits for delayed retries, resumes automatically and keeps distinct-book counters', () => {
    const { scans } = createDemoRecords()
    const fixture = scans.slice(0, 2).map((scan, index) => ({
      ...scan,
      id: 7 + index,
      archiveId: index + 1,
      sjh: index === 0 ? '100000' : '09999',
      uploadFlag: 1,
      ossUrl: undefined,
      migrationStatus: 'not_migrated',
      migrationNextRetryAt: null,
      migrationAttempts: 0,
    }))
    const now = Date.now()
    const jobs = createMigrationJobs(fixture, createMigrationJournal(fixture))
    const job = jobs.create({ mode: 'auto', migrationUnit: 'archive' }, now)!
    jobs.advance(now + 3000)
    expect(jobs.list()[0]).toMatchObject({ status: 'running', processedCount: 2, failedCount: 1, processedImages: 2, retryRound: 0 })
    expect(jobs.list()[0].nextRetryAt).toBeTruthy()
    expect(jobs.pause(job.id!, now + 4000)?.status).toBe('paused')
    jobs.advance(now + 70000)
    expect(jobs.list()[0].processedImages).toBe(2)
    expect(jobs.resume(job.id!, now + 70000)?.status).toBe('running')
    jobs.advance(now + 71000)
    expect(jobs.list()[0].retryRound).toBe(1)
    jobs.advance(now + 140000)
    expect(jobs.list()[0]).toMatchObject({ status: 'completed', processedCount: 2, failedCount: 0, processedImages: 4, failedImages: 2, retryRound: 2 })
    expect(jobs.history(undefined, '100000').map(row => row.status)).toEqual(['completed', 'failed', 'failed'])
  })
})
