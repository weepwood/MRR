import { describe, expect, it } from 'vitest'
import { compareArchiveTypeLabels, isMissingArchiveType, UNSCANNED_ARCHIVE_TYPE } from './archive-types'

describe('archive types', () => {
  it('treats blank and 未扫描 as missing', () => {
    expect(isMissingArchiveType('')).toBe(true)
    expect(isMissingArchiveType(null)).toBe(true)
    expect(isMissingArchiveType(UNSCANNED_ARCHIVE_TYPE)).toBe(true)
    expect(isMissingArchiveType('住院病案')).toBe(false)
  })

  it('sorts named types before the 未扫描 fallback', () => {
    const unordered = ['未扫描', '门诊病案', '住院病案', '', '急诊病案']
    expect([...unordered].sort(compareArchiveTypeLabels)).toEqual([
      '急诊病案',
      '门诊病案',
      '住院病案',
      '',
      '未扫描',
    ])
  })

  it('is deterministic for the same input order', () => {
    const first = ['住院病案', '门诊病案'].sort(compareArchiveTypeLabels)
    const second = ['门诊病案', '住院病案'].sort(compareArchiveTypeLabels)
    expect(first).toEqual(second)
  })
})
