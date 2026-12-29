import type { BAHStatistics, DashboardData, DateStatistics, PaginatedResult, StatisticsRecord, StatisticsSummary, TypeStatistics } from '../types'
import api, { getRequest, postRequest } from '../index'
import { sessionOrigin } from '../session-origin'

export interface StatisticsBatchItem {
  bah?: string
  sjh?: string
}

export interface StatisticsFilters {
  batch?: StatisticsBatchItem[]
  keyword?: string
  bah?: string
  sjh?: string
  type?: string
  startDate?: string
  endDate?: string
}

/** GET /api/v1/statistics — 获取所有统计数据(分页+条件) */
export function getStatisticsList(params: StatisticsFilters & {
  page: number
  size: number
  sortBy?: string
  sortOrder?: string
}, signal?: AbortSignal) {
  if (params.batch) {
    return postRequest<PaginatedResult<StatisticsRecord>>('/api/v1/statistics/batch-query', params, { ...sessionOrigin(), signal, retry: false })
  }
  return getRequest<PaginatedResult<StatisticsRecord>>('/api/v1/statistics', { ...sessionOrigin(), params, signal })
}

/** GET /api/v1/statistics/summary — 获取总体统计信息 */
export function getStatisticsSummary(signal?: AbortSignal) {
  return getRequest<StatisticsSummary>('/api/v1/statistics/summary', { signal })
}

/** GET /api/v1/statistics/date-summary — 统计每个日期的记录数和总页数 */
export function getStatisticsDateSummary(signal?: AbortSignal) {
  return getRequest<DateStatistics[]>('/api/v1/statistics/date-summary', { signal })
}

/** GET /api/v1/statistics/dashboard — 获取综合统计面板数据 */
export function getDashboardData() {
  return getRequest<DashboardData>('/api/v1/statistics/dashboard')
}

/** GET /api/v1/statistics/bah/{bah} — 根据病案号查询统计数据 */
export function getStatisticsByBah(bah: string) {
  return getRequest<StatisticsRecord[]>(`/api/v1/statistics/bah/${bah}`)
}

/** GET /api/v1/statistics/date/{date} — 根据日期查询统计数据 */
export function getStatisticsByDate(date: string) {
  return getRequest<StatisticsRecord[]>(`/api/v1/statistics/date/${date}`)
}

/** GET /api/v1/statistics/bah-summary — 统计每个病案号的记录数和总页数 */
export function getBAHStatistics(params?: { page: number, size: number }, signal?: AbortSignal) {
  const url = '/api/v1/statistics/bah-summary'
  if (!params && !signal) { return getRequest<BAHStatistics[]>(url) }
  return getRequest<BAHStatistics[]>(url, { params, signal })
}

/** GET /api/v1/statistics/type-summary — 按类型统计 */
export function getTypeStatistics(signal?: AbortSignal) {
  return getRequest<TypeStatistics[]>('/api/v1/statistics/type-summary', { signal })
}

/** GET /api/v1/statistics/date-summary/condition — 按条件统计每日数据 */
export function getDateSummaryByCondition(params?: {
  startDate?: string
  endDate?: string
  type?: string
}) {
  return getRequest<DateStatistics[]>('/api/v1/statistics/date-summary/condition', { params })
}

/** GET /api/v1/statistics/export/csv — 导出统计明细 CSV（blob 下载，不走 Result 包装） */
export function exportStatisticsCsv(params: StatisticsFilters) {
  if (params.batch) {
    return api.post<Blob>('/api/v1/statistics/batch-query/export/csv', params, { ...sessionOrigin(), responseType: 'blob', retry: false })
  }
  return api.get<Blob>('/api/v1/statistics/export/csv', {
    ...sessionOrigin(),
    params,
    responseType: 'blob',
  })
}

/** GET /api/v1/statistics/departments — 获取所有住院科室列表 */
export function getDepartments() {
  return getRequest<string[]>('/api/v1/statistics/departments')
}
