import { getResponseHeader } from '@/utils/file-download'

export interface ScanVolume {
  count: number
  next?: number
}

const limit = 100000
const header = new TextEncoder().encode('\uFEFFsjh,bah,brxh,folder,filename,btype,filesize\n')
function invalid(): never { throw new Error('扫描记录分卷信息与文件不符') }

// Inspect only one chunk at a time. Escaped double quotes toggle twice;
// both quoted line breaks and quotes split across chunk boundaries are safe.
async function checkRecords(file: Blob, count: number) {
  let quoted = false
  let records = 0
  let last = -1
  const size = 256 * 1024
  for (let offset = 0; offset < file.size; offset += size) {
    const bytes = new Uint8Array(await file.slice(offset, offset + size).arrayBuffer())
    if (!offset && !header.every((byte, i) => bytes[i] === byte)) { invalid() }
    for (const byte of bytes) {
      if (byte === 34) { quoted = !quoted }
      if (byte === 10 && !quoted) { records++ }
      last = byte
    }
  }
  if (quoted || last !== 10 || records !== count + 1) { invalid() }
}

export async function readScanVolume(file: Blob, headers: unknown, afterId = 0): Promise<ScanVolume | null> {
  const rows = getResponseHeader(headers, 'x-export-row-count')
  const more = getResponseHeader(headers, 'x-export-has-more')
  const raw = getResponseHeader(headers, 'x-export-next-after-id')
  if (rows === undefined && more === undefined && raw === undefined) { return null }
  if (!rows || !/^(?:0|[1-9]\d{0,5})$/.test(rows) || Number(rows) > limit
    || getResponseHeader(headers, 'x-export-row-limit') !== String(limit)) { invalid() }
  const count = Number(rows)
  if (more === 'true') {
    if (count !== limit || !raw || !/^[1-9]\d{0,9}$/.test(raw)
      || Number(raw) <= afterId || Number(raw) > 2147483647) { invalid() }
  }
  else if (more !== 'false' || raw !== undefined) { invalid() }
  await checkRecords(file, count)
  return raw ? { count, next: Number(raw) } : { count }
}
