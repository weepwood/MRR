import type { DataExchangeExportDataset } from '@/api/modules/data-exchange'
import { getResponseHeader } from '@/utils/file-download'
import { isPositiveBigintId } from '@/utils/positive-bigint-id'

export interface ScanVolume {
  count: number
  next?: number
}

const limit = 100000
const columns = {
  'patients': 'bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh',
  'statistics': 'bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate',
  'archives': 'id,sjh,bah,patient_id,patient_name,inpatient_department,device_id,operator_no,archive_date,discharge_date,archive_type,page_count,source_statistics_id',
  'archive-boxes': 'bah,sjh,box_no,expected_box_no,status,remark',
  'scan': 'sjh,bah,brxh,folder,filename,btype,filesize',
} satisfies Record<DataExchangeExportDataset, string>
function invalid(): never { throw new Error('分卷信息与文件不符') }

// Inspect only one chunk at a time. Escaped double quotes toggle twice;
// both quoted line breaks and quotes split across chunk boundaries are safe.
async function checkRecords(file: Blob, count: number, dataset: DataExchangeExportDataset) {
  const header = new TextEncoder().encode(`\uFEFF${columns[dataset]}\n`)
  let quoted = false
  const expectedFields = columns[dataset].split(',').length
  let fields = 1
  let records = 0
  let last = -1
  const size = 256 * 1024
  for (let offset = 0; offset < file.size; offset += size) {
    const bytes = new Uint8Array(await file.slice(offset, offset + size).arrayBuffer())
    if (!offset && !header.every((byte, i) => bytes[i] === byte)) { invalid() }
    for (const byte of bytes) {
      if (byte === 34) { quoted = !quoted }
      if (!quoted && byte === 44) { fields++ }
      if (!quoted && byte === 10) {
        if (fields !== expectedFields) { invalid() }
        fields = 1
        records++
      }
      last = byte
    }
  }
  if (quoted || last !== 10 || records !== count + 1) { invalid() }
}

export async function readScanVolume(file: Blob, headers: unknown, afterId?: number): Promise<ScanVolume | null> {
  const receipt = await readDatasetVolume('scan', file, headers, afterId?.toString())
  if (!receipt) { return null }
  return receipt.next ? { count: receipt.count, next: Number(receipt.next) } : { count: receipt.count }
}

export async function readDatasetVolume(dataset: DataExchangeExportDataset, file: Blob, headers: unknown, afterId?: string) {
  const rows = getResponseHeader(headers, 'x-export-row-count')
  const more = getResponseHeader(headers, 'x-export-has-more')
  const raw = getResponseHeader(headers, 'x-export-next-after-id')
  if (rows === undefined && more === undefined && raw === undefined) { return null }
  if (!rows || !/^(?:0|[1-9]\d{0,5})$/.test(rows) || Number(rows) > limit
    || getResponseHeader(headers, 'x-export-row-limit') !== String(limit)) { invalid() }
  const count = Number(rows)
  if (more === 'true') {
    if (count !== limit || !isPositiveBigintId(raw)
      || (dataset === 'scan' && Number(raw) > 2147483647)) { invalid() }
    // Only an explicit lower bound implies a minimum span. Gaps are legal.
    if (afterId !== undefined && ((afterId !== '0' && !isPositiveBigintId(afterId))
      || BigInt(raw) - BigInt(afterId) < BigInt(count))) { invalid() }
  }
  else if (more !== 'false' || raw !== undefined) { invalid() }
  await checkRecords(file, count, dataset)
  return raw ? { count, next: raw } : { count }
}
