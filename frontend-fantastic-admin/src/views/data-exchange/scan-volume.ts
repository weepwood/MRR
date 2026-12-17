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

// Keep field state across chunks, including split escaped quotes and CRLF.
async function checkRecords(file: Blob, count: number, dataset: DataExchangeExportDataset) {
  const header = new TextEncoder().encode(`\uFEFF${columns[dataset]}\n`)
  let state: 'start' | 'plain' | 'quoted' | 'closed' | 'cr' = 'start'
  const expectedFields = columns[dataset].split(',').length
  let fields = 1
  let records = 0
  let last = -1
  const size = 256 * 1024
  for (let offset = 0; offset < file.size; offset += size) {
    const bytes = new Uint8Array(await file.slice(offset, offset + size).arrayBuffer())
    if (!offset && !header.every((byte, i) => bytes[i] === byte)) { invalid() }
    for (const byte of bytes) {
      last = byte
      if (state === 'quoted') {
        if (byte === 34) { state = 'closed' }
        continue
      }
      if (state === 'cr' && byte !== 10) { invalid() }
      if (byte === 34) {
        if (state === 'plain') { invalid() }
        state = 'quoted'
      }
      else if (byte === 44) {
        fields++
        state = 'start'
      }
      else if (byte === 13) {
        state = 'cr'
      }
      else if (byte === 10) {
        state = 'start'
        if (fields !== expectedFields) { invalid() }
        fields = 1
        records++
      }
      else {
        if (state === 'closed') { invalid() }
        state = 'plain'
      }
    }
  }
  if (state !== 'start' || last !== 10 || records !== count + 1) { invalid() }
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
  const rowLimit = getResponseHeader(headers, 'x-export-row-limit')
  if (rowLimit === undefined && rows === undefined && more === undefined && raw === undefined) { return null }
  if (!rows || !/^(?:0|[1-9]\d{0,5})$/.test(rows) || Number(rows) > limit
    || rowLimit !== String(limit)) { invalid() }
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
