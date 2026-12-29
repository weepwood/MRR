import type { StatisticsBatchItem } from '@/api/modules/statistics'

export type BatchField = 'sjh' | 'bah' | 'pair'

export function batchField(item?: StatisticsBatchItem): BatchField {
  return item?.bah ? (item.sjh ? 'pair' : 'bah') : 'sjh'
}

function columns(line: string) {
  // Excel 里空单元格也占一列。不能把缺少上架号的行当作单列查询。
  return /[\t,，]/.test(line) ? line.split(/[\t,，]/).map(cell => cell.trim()) : line.trim().split(/\s+/)
}

function header(cells: string[]): BatchField | undefined {
  const label = cells.join(',').toLowerCase()
  if (label === '病案号' || label === 'bah') { return 'bah' }
  if (label === '上架号' || label === 'sjh') { return 'sjh' }
  if (label === '病案号,上架号' || label === 'bah,sjh') { return 'pair' }
}

export function detectBatchField(text: string) {
  const first = text.split(/\r\n?|\n/).find(line => line.trim())
  if (!first) { return }
  const cells = columns(first)
  return header(cells) ?? (cells.length === 2 ? 'pair' : undefined)
}

export function parseStatisticsBatch(text: string, field: BatchField) {
  const items: StatisticsBatchItem[] = []
  const seen = new Set<string>()
  let duplicates = 0
  let first = true
  for (const [index, line] of text.split(/\r\n?|\n/).entries()) {
    if (!line.trim()) { continue }
    const cells = columns(line)
    const heading = header(cells)
    if (first && heading === field) {
      first = false
      continue
    }
    first = false
    if (heading || cells.some(cell => /^(?:病案号|上架号|bah|sjh)$/i.test(cell))) {
      throw new Error(`第 ${index + 1} 行表头与查询方式不符`)
    }
    if (cells.length !== (field === 'pair' ? 2 : 1) || cells.some(cell => !cell || cell.length > 64 || /[\s\p{Cc}]/u.test(cell))) {
      const expected = field === 'pair' ? '病案号和上架号两列' : `一列${field === 'bah' ? '病案号' : '上架号'}`
      throw new Error(`第 ${index + 1} 行请填${expected}，每个编号最多 64 个字符`)
    }
    const key = cells.join('\t')
    if (seen.has(key)) {
      duplicates++
      continue
    }
    seen.add(key)
    items.push(field === 'pair' ? { bah: cells[0], sjh: cells[1] } : { [field]: cells[0] })
    if (items.length > 200) { throw new Error('一次最多查询 200 项，请分批粘贴') }
  }
  return { items, duplicates }
}
