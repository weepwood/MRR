import type { ArchiveBoxLookupItem, ArchiveBoxLookupRow } from '@/api/modules/archive-boxes'
import { statusOptions } from '@/utils/archive-box-status'

export const lookupHeaders = ['实际箱号', '病案号', '上架号', '状态']
const labels = new Map<string, string>(statusOptions.map(item => [item.value, item.label]))
labels.set('NOT_FOUND', '未找到')
labels.set('MISMATCH', '编号不符')
labels.set('AMBIGUOUS', '多条匹配')

export function parseBoxLookup(input: string) {
  const items: ArchiveBoxLookupItem[] = []
  const seen = new Map<string, string | undefined>()
  let headerWidth: number | undefined
  let first = true
  let duplicates = 0
  for (const [index, line] of input.split(/\r\n?|\n/).entries()) {
    if (!line.trim()) { continue }
    // Excel 的空单元格也有含义。不能把缺上架号的双列行误作单列查询。
    const columns = /[\t,，]/.test(line) ? line.split(/[\t,，]/).map(cell => cell.trim()) : line.trim().split(/\s+/)
    const heading = first && /^(?:上架号|sjh|病案号,上架号|bah,sjh)$/i.test(columns.join(','))
    first = false
    if (heading) {
      headerWidth = columns.length
      continue
    }
    // An explicit header applies to every row, even when a trailing separator was lost.
    if (headerWidth && columns.length !== headerWidth) {
      throw new Error(`第 ${index + 1} 行请按表头填写${headerWidth === 2 ? '病案号和上架号两列' : '一列上架号'}`)
    }
    if (columns.some(code => /^(?:上架号|病案号|sjh|bah)$/i.test(code))) {
      throw new Error(`第 ${index + 1} 行表头有误，请使用上架号，或按病案号、上架号的顺序粘贴`)
    }
    const sjh = columns[columns.length - 1]
    const bah = columns.length === 2 ? columns[0] : undefined
    if (columns.length > 2 || columns.some(code => !code || code.length > 64 || /[\s\p{Cc}]/u.test(code))) {
      throw new Error(`第 ${index + 1} 行请填上架号，或病案号和上架号两列`)
    }
    if (seen.has(sjh)) {
      if (seen.get(sjh) !== bah) { throw new Error(`第 ${index + 1} 行上架号重复，病案号不一致`) }
      duplicates++
      continue
    }
    seen.set(sjh, bah)
    items.push({ sjh, bah })
    if (items.length > 200) { throw new Error('一次最多查 200 份，请分批粘贴') }
  }
  if (!items.length) { throw new Error('请粘贴上架号，或病案号和上架号两列') }
  return { items, duplicates }
}

export function buildPickList(items: ArchiveBoxLookupItem[], rows: ArchiveBoxLookupRow[] | undefined) {
  if (!Array.isArray(rows) || rows.length !== items.length) { throw new Error('查询结果不完整，请重试') }
  const list = rows.map((row, i) => {
    const input = items[i]
    const status = labels.get(row?.status)
    if (!status || row.sjh !== input.sjh || (input.bah && row.bah !== input.bah)
      || (row.status === 'NORMAL' && !row.boxNo?.trim())) {
      throw new Error('返回的编号或状态不一致，请重新查询')
    }
    const unresolved = ['MISMATCH', 'AMBIGUOUS', 'NOT_FOUND'].includes(row.status)
    return {
      box: unresolved ? '' : row.boxNo || '',
      bah: (unresolved ? input.bah : row.bah) || '',
      sjh: row.sjh,
      status,
      code: row.status,
    }
  })
  const compare = new Intl.Collator('zh-CN', { numeric: true })
  return list.sort((a, b) => Number(!a.box) - Number(!b.box)
    || compare.compare(a.box, b.box) || a.box.localeCompare(b.box) || compare.compare(a.sjh, b.sjh))
}

export type PickList = ReturnType<typeof buildPickList>
