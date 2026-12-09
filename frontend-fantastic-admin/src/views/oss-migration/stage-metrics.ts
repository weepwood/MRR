import type { MigrationJob } from '@/api/modules/oss'

function valid(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0
}

export function stageMetrics(job?: MigrationJob) {
  if (!valid(job?.observedAttempts) || job.observedAttempts === 0) { return undefined }
  const stages = [
    { label: '源影像下载与校验', value: job.sourceReadNanos },
    { label: 'OSS 存在性与内容核对', value: job.objectCheckNanos },
    { label: 'OSS PUT 调用', value: job.putNanos },
    { label: '图片数据库处理', value: job.databaseNanos },
    { label: '领取限速等待', value: job.rateWaitNanos },
  ]
  if (!stages.every(item => valid(item.value))) { return undefined }
  const sum = stages.reduce((total, item) => total + item.value!, 0)
  const rows = stages.map(item => ({
    label: item.label,
    ms: item.value! / 1e6,
    share: sum > 0 ? item.value! / sum * 100 : 0,
  }))
  const max = rows.reduce((a, b) => a.ms >= b.ms ? a : b)
  return {
    rows,
    observed: job.observedAttempts,
    completeCoverage: job.processedImages === job.observedAttempts,
    largest: sum > 0 ? max.label : undefined,
    payloads: [
      { label: '完整读取源数据', bytes: job.sourceBytes },
      { label: '提交 PUT 载荷', bytes: job.putRequestedBytes },
      { label: 'PUT 已确认写入', bytes: job.putConfirmedBytes },
      { label: '内容一致复用', bytes: job.reusedBytes },
    ],
  }
}

export function formatStageDuration(ms: number) {
  if (ms === 0) { return '0 ms' }
  if (ms < 1000) { return `${ms < 0.1 ? '<0.1' : ms.toFixed(1)} ms` }
  if (ms < 60000) { return `${(ms / 1000).toFixed(1)} 秒` }
  const seconds = Math.floor(ms / 1000)
  if (seconds < 3600) { return `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒` }
  return `${Math.floor(seconds / 3600)} 时 ${Math.floor(seconds % 3600 / 60)} 分`
}

export function formatStageBytes(bytes?: number | null) {
  if (!valid(bytes)) { return '—' }
  if (bytes < 1024) { return `${bytes} B` }
  const units = ['KiB', 'MiB', 'GiB', 'TiB']
  let size = bytes / 1024
  let unit = 0
  while (size >= 1024 && unit < units.length - 1) { size /= 1024; unit++ }
  return `${size.toFixed(2)} ${units[unit]}`
}
