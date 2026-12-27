import type { SystemStatusSummary } from '@/api/modules/system-status'
import { isObservedCount } from '@/utils/display-format'
import { statusTime } from './timeline'

function knownState(value: unknown) {
  return value === 'UP' || value === 'DOWN' || value === 'NO_DATA'
}

type SummaryFields = Partial<Omit<SystemStatusSummary, 'currentStatus'>> & { currentStatus: string }

export function isStatusSummary(data?: SummaryFields | null) {
  if (!data || !knownState(data.currentStatus)) { return false }
  try {
    return statusTime(data.rangeEndedAt ?? Date.now(), data.zoneId).isValid()
  }
  catch { return false }
}

// 保留已观测的 0，不用未采样时段计算可用率，也不从四舍五入后的百分比反推中断时长。
export function observedAvailability(data?: Pick<SystemStatusSummary, 'monitoredSeconds' | 'downtimeSeconds' | 'uptimePercentage'> | null) {
  const { monitoredSeconds, downtimeSeconds, uptimePercentage: rate } = data ?? {}
  const monitored = isObservedCount(monitoredSeconds) && monitoredSeconds > 0 ? monitoredSeconds : undefined
  const downtime = monitored && isObservedCount(downtimeSeconds) && downtimeSeconds <= monitored ? downtimeSeconds : undefined
  const uptime = monitored && typeof rate === 'number' && rate >= 0 && rate <= 100 ? `${rate.toFixed(3)}%` : '暂无数据'
  return { monitored, downtime, uptime }
}

export function validDailyHistory(days: unknown) {
  if (!Array.isArray(days)) { return false }
  const dates = new Set<string>()
  return days.every((item) => {
    const date = item?.date
    if (!knownState(item?.status) || typeof date !== 'string' || dates.has(date)
      || !/^\d{4}-\d{2}-\d{2}$/.test(date) || statusTime(date).format('YYYY-MM-DD') !== date) { return false }
    dates.add(date)
    return true
  })
}

function validStart(value: unknown) {
  return typeof value === 'string' && Number.isFinite(Date.parse(value))
}

export function validIncidents(rows: unknown) {
  return Array.isArray(rows) && rows.every(row => validStart(row?.startedAt))
}

export function validMinuteSamples(rows: unknown) {
  return Array.isArray(rows) && rows.every(row => knownState(row?.status) && validStart(row.startedAt))
}
