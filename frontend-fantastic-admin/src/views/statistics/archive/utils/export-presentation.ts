import type { ArchiveExportJob } from '@/api/modules/archive-export'

function formatBytes(value: number | undefined): string {
  const bytes = Number(value || 0)
  if (!Number.isFinite(bytes) || bytes <= 0) {
    return '大小未知'
  }
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let amount = bytes
  let index = 0
  while (amount >= 1024 && index < units.length - 1) {
    amount /= 1024
    index++
  }
  return `${amount >= 10 || index === 0 ? amount.toFixed(0) : amount.toFixed(1)} ${units[index]}`
}

export function resolveExportButtonType(job: ArchiveExportJob | null, idleType: '' | 'primary') {
  if (!job) {
    return idleType
  }
  if (job.status === 'SUCCESS') {
    return 'success'
  }
  if (job.status === 'FAILED' || job.status === 'EXPIRED') {
    return 'danger'
  }
  if (job.status === 'PENDING' || job.status === 'PROCESSING' || job.status === 'CANCELLED') {
    return 'warning'
  }
  return idleType
}

export function isJobRunning(job: ArchiveExportJob | null): boolean {
  return job?.status === 'PENDING' || job?.status === 'PROCESSING'
}

export function archiveDownloadLabel(job: ArchiveExportJob | null) {
  if (job?.status === 'PENDING' || job?.status === 'PROCESSING') {
    const total = Math.max(0, Number(job.plannedCount || 0))
    const completed = Math.min(total, Math.max(0, Number(job.processedCount || 0)))
    return total > 0
      ? `下载病案（后端生成 ${completed}/${total}）`
      : '下载病案（后端生成）'
  }
  if (job?.status === 'SUCCESS') {
    const imageCount = Math.max(0, Number(job.processedCount || job.plannedCount || 0))
    return `下载病案（${imageCount} 张，${formatBytes(job.outputBytes)}）`
  }
  return '下载病案（整份）'
}
/**
 * PDF 按钮文案跟随任务状态。原先始终显示「导出选中 PDF（N）」，而点击行为会随任务变成
 * 取消生成或下载已生成文件，文案与实际操作不一致。
 */
export function pdfExportLabel(job: ArchiveExportJob | null, selectedCount: number) {
  if (job && isJobRunning(job)) {
    const total = Math.max(0, Number(job.plannedCount || 0))
    const completed = Math.min(total, Math.max(0, Number(job.processedCount || 0)))
    return total > 0 ? `取消 PDF（后端生成 ${completed}/${total}）` : '取消 PDF（后端生成）'
  }
  if (job?.status === 'SUCCESS') {
    return '下载已生成的 PDF'
  }
  return `导出选中 PDF（${selectedCount}）`
}
export function pdfCompactLabel(job: ArchiveExportJob | null) {
  if (job && isJobRunning(job)) {
    return '取消 PDF'
  }
  return job?.status === 'SUCCESS' ? '下载 PDF' : 'PDF'
}
