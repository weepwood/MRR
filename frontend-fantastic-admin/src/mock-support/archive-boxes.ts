import type { MockScanRecord } from './records'
import type { ArchiveBoxGroup, ArchiveBoxRecord, ArchiveBoxStatus } from '@/api/modules/archive-boxes'

import { statusOptions } from '@/utils/archive-box-status'

const statuses = statusOptions.map(item => item.value)
const statusAliases = new Map<string, ArchiveBoxStatus>(statusOptions.map(item => [item.label, item.value]))
statusAliases.set('位置不一致', 'MISPLACED')
statusAliases.set('冲突', 'CONFLICT')
statusAliases.set('正常(箱号冲突)', 'CONFLICT')
statusAliases.set('正常（箱号冲突）', 'CONFLICT')
statusAliases.set('其他', 'OTHER')

function normalizeStatus(raw: unknown) {
  const value = clean(raw)
  return value && (statusAliases.get(value) ?? value.toUpperCase())
}

function clean(value: unknown) {
  return typeof value === 'string' ? value.trim() || undefined : undefined
}

function code(value: unknown) {
  const text = clean(value)
  return text && /^\d+$/.test(text) ? text.replace(/^0+(?=\d)/, '') : text
}

function matchesCode(value: string | undefined, term: string) {
  return value?.toLowerCase().includes(term)
    || (/^0\d+$/.test(term) && /^\d+$/.test(value ?? '') && code(value)?.includes(code(term)!))
}

export function createArchiveBoxStore(scans: readonly MockScanRecord[]) {
  // 演示统计逐条来自扫描数据。与服务端一样只按原始上架号反查，不覆盖装箱字段。
  const linkedCodes = new Map<string, string[]>()
  for (const scan of scans) {
    const codes = linkedCodes.get(scan.sjh) ?? []
    codes.push(scan.bah)
    linkedCodes.set(scan.sjh, codes)
  }
  let revision = 0
  const nextVersion = () => (++revision).toString(16).padStart(64, '0')
  const records: ArchiveBoxRecord[] = scans.filter(scan => /^\d{4,}$/.test(scan.sjh)).slice(0, 24).map((scan, index) => {
    const status = statuses[index % statuses.length]
    const expectedBoxNo = `DEMO-BOX-${String(Math.floor(index / 4) + 1).padStart(3, '0')}`
    return {
      id: index + 1,
      editVersion: nextVersion(),
      bah: scan.bah,
      sjh: scan.sjh,
      boxNo: status === 'MISSING' ? undefined : status === 'MISPLACED' ? 'DEMO-BOX-099' : expectedBoxNo,
      expectedBoxNo,
      status,
      remark: '合成档案位置记录',
      createdAt: scan.uploadDate,
      updatedAt: scan.uploadDate,
    }
  })
  let nextId = records.length + 1

  function list(query: Record<string, unknown> = {}) {
    const keyword = clean(query.keyword)?.toLowerCase()
    const bah = clean(query.bah)?.toLowerCase()
    const sjh = clean(query.sjh)?.toLowerCase()
    const boxNo = clean(query.boxNo)?.toLowerCase()
    const status = normalizeStatus(query.status)
    const sort = ['bah', 'sjh', 'boxNo', 'status', 'createdAt', 'updatedAt'].includes(String(query.sortBy))
      ? query.sortBy as keyof ArchiveBoxRecord
      : 'updatedAt'
    const direction = query.sortOrder === 'asc' ? 1 : -1
    return records.filter((row) => {
      const codes = [row.bah, ...((row.sjh && linkedCodes.get(row.sjh)) || [])]
      return (!keyword || [...codes, row.sjh, row.boxNo, row.expectedBoxNo, row.status, row.remark].some(value => value?.toLowerCase().includes(keyword)))
        && (!bah || codes.some(value => matchesCode(value, bah)))
        && (!sjh || matchesCode(row.sjh, sjh))
        && (!boxNo || row.boxNo?.toLowerCase().includes(boxNo))
        && (!status || row.status === status)
    })
      .sort((a, b) => direction * String(a[sort] ?? '').localeCompare(String(b[sort] ?? '')) || (b.id ?? 0) - (a.id ?? 0))
      .map(row => ({ ...row }))
  }

  function groups(keyword?: unknown) {
    const filter = clean(keyword)?.toLowerCase()
    const grouped = new Map<string, ArchiveBoxGroup>()
    for (const row of records) {
      if (!row.boxNo || (filter && !row.boxNo.toLowerCase().includes(filter))) { continue }
      const group = grouped.get(row.boxNo) ?? { boxNo: row.boxNo, recordCount: 0, abnormalCount: 0 }
      group.recordCount++
      if (row.status !== 'NORMAL') { group.abnormalCount++ }
      if (!group.updatedAt || (row.updatedAt ?? '') > group.updatedAt) { group.updatedAt = row.updatedAt }
      grouped.set(row.boxNo, group)
    }
    return [...grouped.values()].sort((a, b) => a.boxNo.localeCompare(b.boxNo))
  }

  function save(payload: Record<string, unknown>, id?: number) {
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) { throw new Error('装箱记录不能为空') }
    const current = id === undefined ? undefined : records.find(row => row.id === id)
    if (id !== undefined && !current) { throw new Error('未找到装箱记录') }
    const bah = code(payload?.bah)
    const sjh = code(payload?.sjh)
    const boxNo = clean(payload?.boxNo)
    const expectedBoxNo = clean(payload?.expectedBoxNo)
    const remark = clean(payload?.remark)
    const status = (normalizeStatus(payload?.status) ?? 'NORMAL') as ArchiveBoxStatus
    if (!statuses.includes(status)) { throw new Error('不支持的装箱状态') }
    if (!bah && !sjh) { throw new Error('病案号和上架号至少填写一项') }
    if (status !== 'MISSING' && !boxNo) { throw new Error('非缺失状态必须填写实际箱号') }
    if ([bah, sjh, boxNo, expectedBoxNo].some(value => (value?.length ?? 0) > 64) || (remark?.length ?? 0) > 1000) {
      throw new Error('装箱字段超出长度限制')
    }
    if (sjh && records.some(row => code(row.sjh) === sjh && row.id !== id)) { throw new Error('上架号已存在装箱记录') }
    const now = new Date().toISOString()
    const row = { id: id ?? nextId++, editVersion: nextVersion(), bah, sjh, boxNo, expectedBoxNo, remark, status, createdAt: current?.createdAt ?? now, updatedAt: now }
    if (current) { Object.assign(current, row) }
    else { records.push(row) }
    return { ...row }
  }

  return {
    list,
    groups,
    summary: () => ({
      totalRecords: records.length,
      totalBoxes: groups().length,
      missingCount: records.filter(row => row.status === 'MISSING').length,
      abnormalCount: records.filter(row => row.status !== 'NORMAL').length,
    }),
    get(id: number) {
      const row = records.find(item => item.id === id)
      return row ? { ...row } : undefined
    },
    byCode(value: string) {
      const normalized = code(value)
      return normalized ? list().filter(row => code(row.bah) === normalized || code(row.sjh) === normalized) : []
    },
    byBox(value: string) {
      return clean(value) ? list().filter(row => row.boxNo === clean(value)) : []
    },
    save,
    remove(id: number, expectedVersion: string) {
      const index = records.findIndex(row => row.id === id)
      if (index < 0) { return false }
      if (!expectedVersion || records[index].editVersion !== expectedVersion) { return false }
      records.splice(index, 1)
      return true
    },
  }
}
