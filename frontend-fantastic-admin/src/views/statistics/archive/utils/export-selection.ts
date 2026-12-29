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

/** 即使两个就诊返回相同影像编号，也不能共用选页任务。 */
export function exportSelectionKey(images: readonly GalleryImage[]) {
  return JSON.stringify(images.map(image => [image.bah, image.sjh, image.id, image.filename, image.imageUrl]))
}
