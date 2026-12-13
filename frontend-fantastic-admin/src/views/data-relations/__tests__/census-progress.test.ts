import type { CensusJob } from '@/api/modules/census'
import { describe, expect, it } from 'vitest'
import { mergeCensusProgress, pendingCensusJobs } from '../components/census-progress'

const row: CensusJob = {
  id: '9007199254740993',
  status: 'READY',
  processed: 10,
  revision: '9007199254740993',
  rule_version: 1,
  auto_run: false,
  consecutive_failures: 0,
  last_failure: null,
  next_attempt_at: null,
  created_at: '',
  updated_at: '',
  total: 20,
}
const head = { id: row.id, revision: '9007199254740994', status: 'PAUSED' as const, processed: 15, total: 20 }

describe('普查进度', () => {
  it('只接受当前任务的有效进度，保留长整型版本', () => {
    expect(mergeCensusProgress(row, head)).toMatchObject({ processed: 15, status: 'PAUSED', revision: head.revision })
    expect(row.processed).toBe(10)
  })

  it.each([
    { id: '9007199254740992' },
    { revision: '9007199254740992' },
    { revision: 'x' },
    { processed: 9 },
    { processed: 1.5 },
    { processed: 21 },
    { total: 21 },
    { status: 'COMPLETED' },
  ])('拒绝错位或回退的摘要 %o', (change) => {
    expect(() => mergeCensusProgress(row, { ...head, ...change } as typeof head)).toThrow()
  })

  it('扫描主键上界不作为总量，异常计数不能超过已检查量', () => {
    const scan = { ...row, total: undefined, upper_id: 8 }
    const valid = { ...head, total: undefined, anomalyCount: 2, inactiveCount: 3, verifiedCount: 10 }
    expect(mergeCensusProgress(scan, valid)).toMatchObject({ processed: 15, anomaly_count: 2 })
    expect(() => mergeCensusProgress(scan, { ...valid, anomalyCount: 17 })).toThrow()
  })

  it('待处理仅含本页暂停、手工与失败任务，排除正常自动任务和终态', () => {
    expect(pendingCensusJobs([
      row,
      { ...row, id: '2', status: 'PAUSED', auto_run: true },
      { ...row, id: '3', auto_run: true },
      { ...row, id: '4', auto_run: true, consecutive_failures: 1 },
      { ...row, id: '5', status: 'CANCELLED', consecutive_failures: 2 },
      { ...row, id: '6', status: 'COMPLETED' },
    ]).map(job => job.id)).toEqual([row.id, '2', '4'])
  })
})
