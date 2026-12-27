import type { PaginatedResult } from './types'

export function hasRecordRows(list: unknown) {
  return Array.isArray(list) && list.every(item => item !== null && typeof item === 'object' && !Array.isArray(item))
}

/** 有总数的记录列表。缺页或无效总数应由页面进入重试流程，避免显示为“没有记录”。 */
export function requirePageResult<T extends object>(data: PaginatedResult<T> | null | undefined, label: string) {
  if (!data || !hasRecordRows(data.list) || !Number.isSafeInteger(data.total) || data.total < 0) {
    throw new TypeError(`未取得有效${label}`)
  }
  return data
}
