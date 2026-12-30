import { describe, expect, it } from 'vitest'
import { admissionTimeError, patientImportHint, patientSourceHint } from './patient-source'

describe('患者来源日期和上架号', () => {
  it.each(['9:08', '22:11:12', '09:11:12.123456789'])('时分 %s 需要同一行的入院日期', (value) => {
    expect(admissionTimeError(null, value)).toContain('入院日期')
    expect(admissionTimeError('2026-01-01', value)).toBe('')
  })
  it.each(['24:00', '23:60', '9:08:61', '00:00:00.1234567890'])('拒绝无效时分 %s', (value) => {
    expect(admissionTimeError('2026-01-01', value)).toContain('有效')
  })
  it('按完整日期段提示旧格式跨日，不对时分或无法识别的日期作推断', () => {
    expect(patientSourceHint('2024-02-09', '2024-2-9 09:08', '')).toBe('')
    expect(patientSourceHint('2024-02-09', '2024/2/29T09:08:00', '')).toContain('跨日')
    expect(patientSourceHint('2024-02-09', '2024-2-30 09:08', '')).toBe('')
    expect(patientSourceHint('2024-02-09', '09:08', '')).toBe('')
  })
  it('仅在来源需要核对时提示，不展示编号或具体日期', () => {
    expect(patientSourceHint('2026-01-01', '2026-01-01 09:08', '08100001')).toBe('')
    expect(patientSourceHint('2026-01-01', '2025-12-31 23:59:00', '081000001')).toBe('入院日期与时间跨日，请核对 · 上架号超过 8 位，仅保留来源')
    expect(patientImportHint()).toBe('')
    expect(patientImportHint({ dateConflictRows: 0, sourceOnlyShelfRows: 2 })).toBe('上架号超过 8 位 2 行（仅保留来源）')
  })
})
