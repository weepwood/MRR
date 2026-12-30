import { describe, expect, it } from 'vitest'
import { buildPickList, parseBoxLookup } from './batch-lookup'

describe('按原始上架号批量查档', () => {
  it('识别 Excel 表头、空行和两列，保留前导零且只提交一次相同编号对', () => {
    expect(parseBoxLookup('病案号\t上架号\r\n 0012\t000001 \r\n\r\n0012，000001\n123 ABC-123')).toEqual({
      items: [{ sjh: '000001', bah: '0012' }, { sjh: 'ABC-123', bah: '123' }],
      duplicates: 1,
    })
  })
  it('有表头时全批列数固定，无表头仍可按行使用两种精确查档方式', () => {
    expect(() => parseBoxLookup('病案号\t上架号\n001\t002\n003')).toThrow('第 3 行')
    expect(() => parseBoxLookup('bah,sjh\n003')).toThrow('第 2 行')
    expect(() => parseBoxLookup('上架号\n001\t002')).toThrow('第 2 行')
    expect(parseBoxLookup('001\t002\n00001').items).toEqual([{ bah: '001', sjh: '002' }, { sjh: '00001' }])
  })
  it.each(['123\t', '\t123', '12,34,56', 'a'.repeat(65)])('不把有缺列或无效编号的行当上架号 %s', (line) => {
    expect(() => parseBoxLookup(`上架号\n${line}`)).toThrow('第 2 行')
  })
  it('首行前有空行时仍然识别表头，不能把表头加入清单', () => {
    expect(parseBoxLookup('\n\t\n病案号\t上架号\n001\t002').items).toEqual([{ bah: '001', sjh: '002' }])
  })
  it.each(['病案号\n001', '上架号\t病案号\n001\t002', 'sjh,bah\n001,002', '001\n上架号\n002', '12\u000034'])('拒绝不支持的表头、颠倒列和控制字符 %s', (input) => {
    expect(() => parseBoxLookup(input)).toThrow(/第 [12] 行/)
  })
  it('拒绝同一上架号下的冲突输入，并限制批量规模', () => {
    expect(() => parseBoxLookup('1 001\n2 001')).toThrow('第 2 行')
    expect(() => parseBoxLookup('sjh')).toThrow('请粘贴')
    const text = Array.from({ length: 200 }, (_, i) => String(i)).join('\n')
    expect(parseBoxLookup(text).items).toHaveLength(200)
    expect(() => parseBoxLookup(`${text}\n200`)).toThrow('200')
  })
  it('按箱号和上架号自然排序，异常结果不得带出其他箱号和病案号', () => {
    const rows = buildPickList(parseBoxLookup('1\n11\n9\n8').items, [
      { sjh: '1', status: 'NORMAL', boxNo: 'A10' },
      { sjh: '11', status: 'NORMAL', boxNo: 'A2' },
      { sjh: '9', status: 'AMBIGUOUS', bah: 'other', boxNo: 'other' },
      { sjh: '8', status: 'CONFLICT', boxNo: 'A2' },
    ])
    expect(rows.map(row => row.sjh)).toEqual(['8', '11', '1', '9'])
    expect(rows[3]).toMatchObject({ bah: '', box: '', status: '多条匹配' })
  })
  it('拒绝不完整、错位、串号的响应', () => {
    const input = [{ sjh: 'S01', bah: 'A01' }]
    expect(() => buildPickList(input, undefined)).toThrow()
    expect(() => buildPickList(input, [])).toThrow()
    expect(() => buildPickList(input, [{ sjh: 'S02', bah: 'A01', status: 'MISSING' }])).toThrow()
    expect(() => buildPickList(input, [{ sjh: 'S01', bah: 'A02', status: 'NORMAL', boxNo: 'X' }])).toThrow()
  })
})
