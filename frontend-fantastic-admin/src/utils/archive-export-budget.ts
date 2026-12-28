/** 首轮上线预算；提高上限前必须完成目标终端和下载链路验收。 */
export const ARCHIVE_EXPORT_MAX_BYTES = 128 * 1024 * 1024
export const ARCHIVE_PRINT_MAX_IMAGES = 50
/** 仅用于打印工作台的排版 PDF，普通选页 PDF 仍使用服务端规划。 */
export const ARCHIVE_LAYOUT_PDF_MAX_IMAGES = 20
export const ARCHIVE_EXPORT_BUDGET_MESSAGE = '导出文件超过首轮 128 MiB 上限，请减少选页并分批导出'

/** 预算拒绝不得被断点下载当成可重试的传输错误。 */
export class ArchiveExportBudgetError extends Error {
  constructor() {
    super(ARCHIVE_EXPORT_BUDGET_MESSAGE)
    this.name = 'ArchiveExportBudgetError'
  }
}

export function requireArchiveExportSize(bytes: unknown): number {
  if (typeof bytes !== 'number' || !Number.isSafeInteger(bytes) || bytes <= 0) {
    throw new Error('导出文件大小未知或无效，请刷新任务后重试，或减少选页分批导出')
  }
  if (bytes > ARCHIVE_EXPORT_MAX_BYTES) {
    throw new ArchiveExportBudgetError()
  }
  return bytes
}

export function requireArchiveExportBlob(blob: Blob): Blob {
  if (!(blob instanceof Blob) || blob.size <= 0) {
    throw new Error('服务器返回的导出文件为空')
  }
  requireArchiveExportSize(blob.size)
  return blob
}

export class ArchiveExportIntegrityError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'ArchiveExportIntegrityError'
  }
}
