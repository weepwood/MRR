import type { ImageShape } from './image-geometry'

export const WALL_WINDOW_THRESHOLD = 1000

interface WallCell {
  row: number
  column: number
  span: number
  height: number
}

interface WallRow {
  start: number
  end: number
  top: number
  height: number
}

export interface WallLayout {
  rows: WallRow[]
  cells: WallCell[]
  height: number
  columns: number
}

interface ImageSize {
  shape: ImageShape
  ratio?: number
}

// 对齐 ArchiveWall 的 1px 边框、长图高度上限与跨列规则。按原档顺序换行，不回填上一行空位。
export function layoutWall(count: number, width: number, columns: number, gap: number, sizeAt?: (index: number) => ImageSize | undefined): WallLayout {
  const rows: WallRow[] = []
  const cells: WallCell[] = []
  const pitch = (width + gap) / columns
  let column = 0
  let height = 0
  for (let index = 0; index < count; index++) {
    const size = sizeAt?.(index)
    const shape = size?.shape
    const span = shape === 'ultrawide' ? columns : shape === 'wide' ? Math.min(2, columns) : 1
    if (!index || column + span > columns) {
      rows.push({ start: index, end: index, top: index ? height + gap : 0, height: 0 })
      column = 0
    }
    const inner = Math.max(0, pitch * span - gap - 2)
    const ratio = shape === 'wide' ? size?.ratio || 2 : shape === 'ultrawide' ? size?.ratio || 5 : 3 / 4
    const cardHeight = 2 + (shape === 'tall' ? Math.min(720, inner * 2) : inner / ratio)
    const row = rows[rows.length - 1]
    row.end++
    row.height = Math.max(row.height, cardHeight)
    cells.push({ row: rows.length - 1, column, span, height: cardHeight })
    column += span
    height = row.top + row.height
  }
  return { rows, cells, height, columns }
}

export function rowAt(rows: WallRow[], offset: number) {
  let lo = 0
  let hi = rows.length - 1
  while (lo < hi) {
    const mid = (lo + hi) >>> 1
    if (rows[mid].top + rows[mid].height < offset) { lo = mid + 1 }
    else { hi = mid }
  }
  return lo
}

// 当前卡片即使滚出屏幕也保留一个焦点位置，不为它额外加载离屏原图。
export function wallWindow(layout: WallLayout, top: number, bottom: number, active: number) {
  const { rows, cells } = layout
  const first = rowAt(rows, top)
  const indexes: number[] = []
  if (active >= 0 && active < rows[first].start) { indexes.push(active) }
  for (let i = first; i < rows.length && rows[i].top <= bottom; i++) {
    const row = rows[i]
    for (let index = row.start; index < row.end; index++) { indexes.push(index) }
  }
  if (active >= 0 && active < cells.length && active > (indexes[indexes.length - 1] ?? -1)) { indexes.push(active) }
  return indexes.map((index) => {
    const cell = cells[index]
    const y = rows[cell.row].top
    return { index, y, cell, mounted: y + cell.height >= top && y <= bottom }
  })
}

export function adjacentWallCard(layout: WallLayout, index: number, direction: -1 | 1) {
  const current = layout.cells[index]
  const next = layout.rows[current.row + direction]
  if (!next) { return direction < 0 ? 0 : layout.cells.length - 1 }
  const center = current.column + current.span / 2
  let nearest = next.start
  let distance = Infinity
  for (let i = next.start; i < next.end; i++) {
    const cell = layout.cells[i]
    const offset = Math.abs(cell.column + cell.span / 2 - center)
    if (offset < distance) {
      nearest = i
      distance = offset
    }
  }
  return nearest
}
