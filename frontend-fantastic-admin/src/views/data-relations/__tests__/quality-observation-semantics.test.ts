import type { QualityRun } from '@/api/modules/data-relations'
import { describe, expect, it } from 'vitest'
import { qualityRuleCount, qualityRuleScope, qualityRunCount, qualityRunNote } from '../components/quality-observation-semantics'

describe('historical quality observation semantics', () => {
  it('distinguishes successful observed zero from missing and invalid counts', () => {
    expect(qualityRuleCount({ severity: 'WARNING', issue_count: 0 })).toBe(0)
    expect(qualityRuleCount({ severity: 'WARNING' })).toBeNull()
    expect(qualityRuleCount({ severity: 'WARNING', issueCount: -1 })).toBeNull()
    expect(qualityRuleCount({ severity: 'WARNING', issueCount: Number.NaN })).toBeNull()
    expect(qualityRuleCount({ severity: 'WARNING', issueCount: 3.5 })).toBeNull()
    expect(qualityRuleCount({ severity: 'WARNING', issueCount: Number.MAX_SAFE_INTEGER + 1 })).toBeNull()
  })

  it('never treats default counts from unfinished or failed runs as observations', () => {
    for (const status of ['PENDING', 'RUNNING', 'CANCEL_REQUESTED', 'CANCELLED', 'FAILED', 'UNKNOWN']) {
      const run: QualityRun = { id: 1, status, criticalCount: 0, warning_count: 0 }
      expect(qualityRunCount(run, 'critical')).toBeNull()
      expect(qualityRunCount(run, 'warning')).toBeNull()
      expect(qualityRunNote(run, false)).toContain('汇总未知')
    }
    expect(qualityRunCount({ id: 1, status: 'SUCCESS', criticalCount: 0 }, 'critical')).toBe(0)
    expect(qualityRunCount({ id: 1, status: 'SUCCESS' }, 'warning')).toBeNull()
    expect(qualityRunNote({ id: 1, status: 'SUCCESS' }, true)).toContain('刷新失败')
    expect(qualityRunNote(null, false)).toContain('尚未取得')
  })

  it('keeps estimates, ID windows, duplicate groups and patient ambiguity distinct', () => {
    expect(qualityRuleScope('SCAN_ARCHIVE_LINK_MISSING_ESTIMATED')).toContain('估算')
    expect(qualityRuleScope('SCAN_PAGES_INVALID_RECENT')).toContain('ID 窗口')
    expect(qualityRuleScope('DUPLICATE_SJH')).toContain('组代表')
    expect(qualityRuleScope('PATIENT_ARCHIVE_UNLINKED')).toContain('关联为空')
    expect(qualityRuleScope('PATIENT_ARCHIVE_LINK_MISMATCH')).toContain('已关联住院行')
    expect(qualityRuleScope('PATIENT_SHELF_ID_CONFLICT')).toContain('上架号组')
    expect(qualityRuleScope('PATIENT_ARCHIVE_AMBIGUOUS')).toContain('非已确认住院冲突')
    expect(qualityRuleScope('STATISTICS_ARCHIVE_WITHOUT_SCAN')).toContain('非去重病案数')
    expect(qualityRuleScope('FUTURE_RULE')).toBe('计量口径未确认')
    expect(qualityRuleScope('toString')).toBe('计量口径未确认')
    expect(qualityRuleScope('__proto__')).toBe('计量口径未确认')
  })
})
