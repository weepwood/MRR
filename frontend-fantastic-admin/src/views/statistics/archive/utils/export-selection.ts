import type { GalleryImage } from '../types'

/** 保留原顺序，拒绝整组选页，避免过滤后悄悄缩小导出范围。 */
export function selectedExportIds(images: readonly GalleryImage[]): number[] | null {
  const ids = new Set<number>()
  for (const { id } of images) {
    if (typeof id !== 'number' || !Number.isSafeInteger(id) || id <= 0 || ids.has(id)) { return null }
    ids.add(id)
  }
  return ids.size ? [...ids] : null
}
