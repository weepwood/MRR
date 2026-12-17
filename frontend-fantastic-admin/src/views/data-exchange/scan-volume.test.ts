// @vitest-environment node
import { expect, it } from 'vitest'
import { readDatasetVolume, readScanVolume } from './scan-volume'

const header = '\uFEFFsjh,bah,brxh,folder,filename,btype,filesize\n'
const row = '1,2,3,"nested\nfolder","a""x",4,12\n'
function meta(count: string, more: string, next?: string) {
  return {
    'x-export-row-limit': '100000',
    'x-export-row-count': count,
    'x-export-has-more': more,
    'x-export-next-after-id': next,
  }
}
it('续卷采用服务端的非连续主键，不使用行数推算；正确处理引号内换行', async () => {
  const file = new Blob([header, row.repeat(100000)])
  await expect(readScanVolume(file, meta('100000', 'true', '307901'), 18)).resolves.toEqual({ count: 100000, next: 307901 })
  await expect(readScanVolume(file, meta('100000', 'false'), 18)).resolves.toEqual({ count: 100000 })
})
it('空卷与旧版响应不同，不能把没有元数据当作最后一卷', async () => {
  await expect(readScanVolume(new Blob([header]), meta('0', 'false'))).resolves.toEqual({ count: 0 })
  await expect(readScanVolume(new Blob([header]), {})).resolves.toBeNull()
})
it.each([
  meta('100000', 'true', '20'),
  meta('100000', 'true', '3e8'),
  meta('100000', 'true', '2147483648'),
  meta('1', 'true', '220000'),
  meta('1', 'false', '22'),
  meta('2', 'false'),
  meta('1', 'maybe'),
])('拒绝不一致、后退、非整数或缺行的卷 %#', async (headers) => {
  await expect(readScanVolume(new Blob([header, row]), headers, 20)).rejects.toThrow()
})
it('截断数据即使行数看似正确也不推进', async () => {
  await expect(readScanVolume(new Blob([header, row, 'x']), meta('1', 'false'))).rejects.toThrow()
  await expect(readScanVolume(new Blob([header, '"x\n']), meta('1', 'false'))).rejects.toThrow()
})

it('主档游标按十进制字符串传递，校验完整表头和 64 位上限', async () => {
  const archive = '\uFEFFid,sjh,bah,patient_id,patient_name,inpatient_department,device_id,operator_no,archive_date,discharge_date,archive_type,page_count,source_statistics_id\n'
  const file = new Blob([archive, '5,,,,,,,,,,,,\n'.repeat(100000)])
  const next = '9007199254840993'
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', next), '9007199254740992')).resolves.toEqual({ count: 100000, next })
  // Number rounding would incorrectly turn this 99999-wide span into 100000.
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', '9007199254840992'), '9007199254740993')).rejects.toThrow()
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', next), next)).rejects.toThrow()
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', '9223372036854775808'))).rejects.toThrow()
  await expect(readDatasetVolume('patients', file, meta('100000', 'false'))).rejects.toThrow()
})

it('满卷中末行缺列不能续卷', async () => {
  const file = new Blob([header, row.repeat(99999), '1,2\n'])
  await expect(readScanVolume(file, meta('100000', 'true', '307901'))).rejects.toThrow()
})
it('拒绝不可能覆盖本卷记录数的游标，允许恰好连续', async () => {
  const file = new Blob([header, row.repeat(100000)])
  await expect(readScanVolume(file, meta('100000', 'true', '99999'), 0)).rejects.toThrow()
  await expect(readScanVolume(file, meta('100000', 'true', '21'), 20)).rejects.toThrow()
  await expect(readScanVolume(file, meta('100000', 'true', '100020'), 20)).resolves.toEqual({ count: 100000, next: 100020 })
})
it('跨块保留引号内逗号和转义引号，拒绝多列', async () => {
  const prefix = '1,2,3,"'
  const padded = 'x'.repeat(256 * 1024 - new TextEncoder().encode(header + prefix).length - 1)
  const file = new Blob([header, prefix, padded, '"",y",,4,12\n'])
  await expect(readScanVolume(file, meta('1', 'false'))).resolves.toEqual({ count: 1 })
  await expect(readScanVolume(new Blob([header, '1,2,3,4,5,6,7,8\n']), meta('1', 'false'))).rejects.toThrow()
})

it('仅收到行数上限时拒绝续卷，不能回退为旧版响应', async () => {
  const headers = { 'x-export-row-limit': '100000' }
  await expect(readScanVolume(new Blob([header, row]), headers, 20)).rejects.toThrow('分卷信息与文件不符')
})

it.each(['"a"b', 'a"b"', 'a\rb'])('拒绝非法字段 %j', async (field) => {
  const file = new Blob([header, '1,2,3,4,', field, ',6,7\n'])
  await expect(readScanVolume(file, meta('1', 'false'))).rejects.toThrow('分卷信息与文件不符')
})

it('转义引号跨越读取块时保留字段状态', async () => {
  const prefix = new Blob([header, '1,2,3,4,"'])
  const file = new Blob([prefix, 'a'.repeat(256 * 1024 - prefix.size - 1), '"",b",6,7\n'])
  await expect(readScanVolume(file, meta('1', 'false'))).resolves.toEqual({ count: 1 })
})
