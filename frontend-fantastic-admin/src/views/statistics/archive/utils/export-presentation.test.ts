import type { ArchiveExportControl } from './export-presentation'
import type { ArchiveExportJob, ArchiveExportJobStatus } from '@/api/modules/archive-export'
import { expect, it, vi } from 'vitest'
import { archiveDownloadLabel, exportProgress, isExportActive, isJobRunning, pdfCompactLabel, pdfExportLabel, resolveExportButtonType } from './export-presentation'

function job(status: ArchiveExportJobStatus, overrides: Partial<ArchiveExportJob> = {}): ArchiveExportJob {
  return {
    status,
    id: 'synthetic',
    plannedCount: 4,
    processedCount: 3,
    failedCount: 0,
    scope: 'WHOLE_ARCHIVE',
    format: 'ZIP',
    estimatedBytes: 0,
    outputBytes: 0,
    cancelRequested: false,
    ...overrides,
  }
}

function control(input: Partial<ArchiveExportControl>): ArchiveExportControl {
  return {
    name: 'ZIP',
    requiresSelection: false,
    job: null,
    busy: false,
    issue: null,
    start: vi.fn(),
    cancel: vi.fn(),
    dismiss: vi.fn(),
    download: vi.fn(),
    retryStatus: vi.fn(),
    ...input,
  }
}

it.each([
  ['PENDING', 'warning', true],
  ['PROCESSING', 'warning', true],
  ['CANCELLED', 'warning', false],
  ['FAILED', 'danger', false],
  ['EXPIRED', 'danger', false],
  ['SUCCESS', 'success', false],
] as const)('keeps ZIP and PDF actions consistent with %s', (status, style, running) => {
  const value = job(status)
  expect(resolveExportButtonType(value, '')).toBe(style)
  expect(isJobRunning(value)).toBe(running)
  expect(isExportActive(control({ job: value }))).toBe(running)
  expect(pdfCompactLabel(value)).toBe(running ? '取消 PDF' : status === 'SUCCESS' ? '下载 PDF' : 'PDF')
  expect(pdfExportLabel(value, 8)).toBe(running ? '取消 PDF' : status === 'SUCCESS' ? '下载已生成的 PDF' : '导出选中 PDF（8）')
  if (running) { expect(archiveDownloadLabel(value)).toBe('取消整档 ZIP') }
})

it('prioritizes polling issues, cancellation and active downloads over stale counts', () => {
  const failed = { id: 'synthetic', retryable: false }
  const pending = { job: job('PENDING'), busy: true }
  expect(exportProgress(control({ ...pending, issue: failed }))).toBe('状态待核实')
  expect(exportProgress(control({ ...pending, issue: { ...failed, retryable: true } }))).toBe('进度更新中断')
  expect(exportProgress(control({ ...pending, issue: { ...failed, checking: true } }))).toBe('正在查询进度')
  expect(exportProgress(control(pending))).toBe('正在取消')
  expect(exportProgress(control({ job: job('PROCESSING', { cancelRequested: true }) }))).toBe('正在取消')
  expect(exportProgress(control({ job: job('SUCCESS'), busy: true }))).toBe('文件已生成，正在下载')
  expect(isExportActive(control({ busy: true }))).toBe(true)
})

it('prevents impossible counts while preparing and generating files', () => {
  expect(exportProgress(control({}))).toBe('正在准备文件')
  expect(resolveExportButtonType(null, 'primary')).toBe('primary')
  expect(archiveDownloadLabel(null)).toBe('下载病案（整份）')
  expect(exportProgress(control({ job: job('PENDING') }))).toBe('准备中，预计 4 张')
  expect(exportProgress(control({ job: job('PROCESSING', { plannedCount: -1 }) }))).toBe('正在生成')
  expect(exportProgress(control({ job: job('PROCESSING', { processedCount: -1 }) }))).toBe('正在生成 0/4')
  expect(exportProgress(control({ job: job('PROCESSING', { processedCount: 10 }) }))).toBe('正在生成 4/4')
})

it.each([
  [0, '大小未知'],
  [Number.POSITIVE_INFINITY, '大小未知'],
  [123, '123 B'],
  [1536, '1.5 KB'],
  [12 * 1024 ** 2, '12 MB'],
  [1024 ** 4, '1.0 TB'],
] as const)('displays a bounded download size for %s bytes', (outputBytes, label) => {
  expect(archiveDownloadLabel(job('SUCCESS', { processedCount: 0, outputBytes }))).toBe(`下载病案（4 张，${label}）`)
})
