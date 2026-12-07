export const ARCHIVE_DEFAULT_PAGE_SIZE = 18

export const ARCHIVE_CARD_MIN_WIDTH = 300
/** Match the compact archive grid: minmax(300px, 1fr), 12px gap. */
export const ARCHIVE_GRID_GAP = 12

export function getArchiveColumnCount(containerWidth: number) {
  return Math.max(
    1,
    Math.floor((containerWidth + ARCHIVE_GRID_GAP) / (ARCHIVE_CARD_MIN_WIDTH + ARCHIVE_GRID_GAP)),
  )
}

/** 以 18 条为基准向上补齐整行，避免非末页出现残缺行。 */
export function getArchivePageSize(containerWidth: number) {
  if (!Number.isFinite(containerWidth) || containerWidth <= 0) {
    return ARCHIVE_DEFAULT_PAGE_SIZE
  }

  const columns = getArchiveColumnCount(containerWidth)
  return Math.ceil(ARCHIVE_DEFAULT_PAGE_SIZE / columns) * columns
}
