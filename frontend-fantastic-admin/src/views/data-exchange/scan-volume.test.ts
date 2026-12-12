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
  const next = '9007199254740993'
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', next), '9007199254740992')).resolves.toEqual({ count: 100000, next })
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', next), next)).rejects.toThrow()
  await expect(readDatasetVolume('archives', file, meta('100000', 'true', '9223372036854775808'))).rejects.toThrow()
  await expect(readDatasetVolume('patients', file, meta('100000', 'false'))).rejects.toThrow()
})
