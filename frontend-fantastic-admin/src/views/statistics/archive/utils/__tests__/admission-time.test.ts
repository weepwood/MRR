import { describe, expect, it } from 'vitest'
import { admissionTimeText, splitAdmissionTime } from '../admission-time'

describe('入院日期与完整时间', () => {
  it.each([
    ['2025-06-08 09:35', '2025-06-08', '2025-06-08 09:35'],
    ['2025/06/08 09:35:07', '2025-06-08', '2025-06-08 09:35:07'],
    ['2025-06-08T00:01:02.300+08:00', '2025-06-08', '2025-06-08 00:01:02.300+08:00'],
    ['2025-06-08T23:59Z', '2025-06-08', '2025-06-08 23:59Z'],
    ['2025-06-08', '2025-06-08', ''],
    ['2025/06/08', '2025-06-08', ''],
    ['', '', ''],
  ])('保留返回的时间精度和本地日期 %s', (value, date, detail) => {
    expect(splitAdmissionTime(value)).toEqual({ date, detail })
  })

  it('同时返回日期和完整时间时保留原时间，不拼接另一字段的日期', () => {
    expect(admissionTimeText({ ruyuan: '2025-06-01', admissionTime: '2025-06-08 14:20' })).toBe('2025-06-08 14:20')
  })

  it('兼容普通查档的旧字段和单独的入院日期', () => {
    expect(admissionTimeText({ admissiontime: '2025-06-08 14:20' })).toBe('2025-06-08 14:20')
    expect(admissionTimeText({ admissionTime: ' ', ruyuan: '2025-06-08' })).toBe('2025-06-08')
    expect(admissionTimeText({ admissiontime: '14:20', ruyuan: '2025-06-08' })).toBe('2025-06-08 14:20')
    expect(admissionTimeText()).toBe('')
  })
})
