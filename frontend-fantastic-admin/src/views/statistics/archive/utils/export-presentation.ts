import type { ArchivePollIssue } from '../types'
import type { ArchiveExportJob } from '@/api/modules/archive-export'

export interface ArchiveExportControl {
  name: string
  requiresSelection: boolean
  disabledReason?: string
  job: ArchiveExportJob | null
  issue: ArchivePollIssue | null
  busy: boolean
  start: () => Promise<void>
  cancel: (expectedId: string) => Promise<void>
  download: () => Promise<void>
  dismiss: () => void
  retryStatus: (expectedId: string) => Promise<void>
}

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

export function isExportActive(item: ArchiveExportControl) {
  return item.busy || isJobRunning(item.job)
}

export function exportProgress({ job, issue, busy }: ArchiveExportControl) {
  if (issue?.checking) { return '正在查询进度' }
  if (issue) { return issue.retryable ? '进度更新中断' : '状态待核实' }
  if (job?.status === 'SUCCESS' && busy) { return '文件已生成，正在下载' }
  if (!job) { return '正在准备文件' }
  if (busy || job.cancelRequested) { return '正在取消' }
  const total = Math.max(0, Number(job.plannedCount || 0))
  const completed = Math.min(total, Math.max(0, Number(job.processedCount || 0)))
  if (job.status === 'PENDING' && job.scope === 'WHOLE_ARCHIVE') { return `准备中，预计 ${total} 张` }
  return total > 0 ? `正在生成 ${completed}/${total}` : '正在生成'
}

export function archiveDownloadLabel(job: ArchiveExportJob | null) {
  if (isJobRunning(job)) { return '取消整档 ZIP' }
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
  if (isJobRunning(job)) { return '取消 PDF' }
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
