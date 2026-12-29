import { describe, expect, it } from 'vitest'
import { batchField, detectBatchField, parseStatisticsBatch } from '../batch-query'

describe('统计明细批量筛选', () => {
  it('单列默认上架号，识别 Excel 表头并按原值去重', () => {
    expect(batchField()).toBe('sjh')
    expect(detectBatchField('\n 病案号 \r\n0012')).toBe('bah')
    expect(detectBatchField('sjh\n0012')).toBe('sjh')
    expect(parseStatisticsBatch('\n 病案号 \r\n0012\n12\n 0012 ', 'bah')).toEqual({
      items: [{ bah: '0012' }, { bah: '12' }],
      duplicates: 1,
    })
    expect(parseStatisticsBatch('上架号', 'sjh').items).toEqual([])
  })
  it('两列配对去重，同一病案号的不同登记都保留', () => {
    expect(detectBatchField('0012\t0001')).toBe('pair')
    const input = '病案号\t上架号\r\n0012\t0001\n0012，0002\n0012 0001'
    expect(parseStatisticsBatch(input, 'pair')).toEqual({
      items: [{ bah: '0012', sjh: '0001' }, { bah: '0012', sjh: '0002' }],
      duplicates: 1,
    })
  })
  it.each(['a\t', '\tb', 'a b c', 'a', 'a\u0000b,c', '上架号,病案号'])('缺列或错列时不放宽查询 %s', (input) => {
    expect(() => parseStatisticsBatch(input, 'pair')).toThrow('第 1 行')
  })
  it('拒绝混合输入和超限，不截断查询', () => {
    expect(() => parseStatisticsBatch('001\n002\t003', 'sjh')).toThrow('第 2 行')
    expect(() => parseStatisticsBatch('X'.repeat(65), 'bah')).toThrow('64')
    const codes = Array.from({ length: 200 }, (_, i) => String(i)).join('\n')
    expect(parseStatisticsBatch(`${codes}\n0`, 'sjh').items).toHaveLength(200)
    expect(() => parseStatisticsBatch(`${codes}\n200`, 'sjh')).toThrow('200')
  })
})
