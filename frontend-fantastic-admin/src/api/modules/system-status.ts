import { getRequest } from '../index'

export type SystemAvailabilityState = 'UP' | 'DOWN' | 'NO_DATA'

export interface SystemStatusSummary {
  zoneId?: string
  heartbeatExpired?: boolean
  monitoringEnabled?: boolean
  frontendChecked?: boolean
  currentStatus: SystemAvailabilityState
  currentStatusSince?: string | null
  lastCheckedAt?: string | null
  rangeStartedAt: string
  rangeEndedAt: string
  days: number
  uptimePercentage?: number | null
  monitoredSeconds: number
  downtimeSeconds: number
}

export interface DailySystemAvailability {
  date: string
  status: SystemAvailabilityState
  uptimePercentage?: number | null
  monitoredSeconds: number
  downtimeSeconds: number
}

export interface MinuteSystemAvailability {
  startedAt: string
  status: SystemAvailabilityState
}

export interface SystemStatusIncident {
  startedAt: string
  endedAt?: string | null
  durationSeconds: number
  ongoing: boolean
  observationLost?: boolean
  reason: string
}

const publicRequestConfig = {
  skipGlobalError: true,
  skipResponseMetrics: true,
}

export function getSystemStatusSummary(days = 90) {
  return getRequest<SystemStatusSummary>('/api/v1/public/status/summary', {
    ...publicRequestConfig,
    params: { days },
  })
}

export function getDailySystemAvailability(days = 90) {
  return getRequest<DailySystemAvailability[]>('/api/v1/public/status/daily', {
    ...publicRequestConfig,
    params: { days },
  })
}

export function getMinuteSystemAvailability(date?: string) {
  return getRequest<MinuteSystemAvailability[]>('/api/v1/public/status/minutes', {
    ...publicRequestConfig,
    params: date ? { date } : undefined,
  })
}

export function getSystemStatusIncidents(days = 90) {
  return getRequest<SystemStatusIncident[]>('/api/v1/public/status/incidents', {
    ...publicRequestConfig,
    params: { days },
  })
}
