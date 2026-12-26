import type { PaginatedResult, ScanRecord, ScanRequest } from '../types'
import { isDemoFileMode } from '../demo-file'
import api, { deleteRequest, getRequest, postRequest, putRequest } from '../index'

/** GET /api/v1/scan/page — 分页获取扫描记录 */
export function getScanList(params: { page: number, size: number }) {
  return getRequest<PaginatedResult<ScanRecord>>('/api/v1/scan/page', { params })
}

/** POST /api/v1/scan/page/condition — 根据条件分页查询扫描记录 */
export function getScanByCondition(request: Partial<ScanRequest>, page: number = 1, size: number = 10) {
  return postRequest<PaginatedResult<ScanRecord>>('/api/v1/scan/page/condition', request, {
    params: { page, size },
  })
}

/** GET /api/v1/scan/bah/{bah} — 根据病案号查询扫描记录 */
export function getScanByBah(bah: string) {
  return getRequest<ScanRecord[]>(`/api/v1/scan/bah/${bah}`)
}

/** GET /api/v1/scan/brxh/{brxh} — 根据病人序号查询扫描记录 */
export function getScanByBrxh(brxh: string) {
  return getRequest<ScanRecord[]>(`/api/v1/scan/brxh/${brxh}`)
}

/** GET /api/v1/scan/{id} — 根据ID查询扫描记录 */
export function getScanById(id: string | number) {
  return getRequest<ScanRecord>(`/api/v1/scan/${id}`)
}

/** POST /api/v1/scan — 创建新的扫描记录 */
export function createScan(data: ScanRequest) {
  return postRequest<ScanRecord>('/api/v1/scan', data)
}

/** PUT /api/v1/scan/{id} — 更新扫描记录 */
export function updateScan(id: string | number, data: Partial<ScanRequest>) {
  return putRequest<ScanRecord>(`/api/v1/scan/${id}`, data)
}

/** DELETE /api/v1/scan/{id} — 删除扫描记录 */
export function deleteScan(id: string | number) {
  return deleteRequest(`/api/v1/scan/${id}`)
}

/** POST /api/v1/scan/batch-download — 批量打包下载 */
export async function batchDownloadRecords(ids: (string | number)[], signal?: AbortSignal): Promise<Blob> {
  const url = '/api/v1/scan/batch-download'
  if (isDemoFileMode) {
    const { data } = await postRequest<{ base64: string }>(url, { ids }, { signal })
    if (typeof data?.base64 !== 'string' || data.base64.length > 256 * 1024) {
      throw new Error('演示下载包无效')
    }
    return new Blob([Uint8Array.from(atob(data.base64), c => c.charCodeAt(0))], { type: 'application/zip' })
  }
  return api.post<Blob, Blob>(url, { ids }, { signal, responseType: 'blob' })
}

/** POST /api/v1/scan/condition — 根据条件查询(无分页) */
export function findByCondition(request: ScanRequest) {
  return postRequest<ScanRecord[]>('/api/v1/scan/condition', request)
}

export interface ScanCursorPage { list: ScanRecord[], nextCursorId?: number, hasMore: boolean, size: number }
/** 编号按完整值（兼容前导零）筛选，避免大表 OFFSET 与同步 COUNT。 */
export function getScanCursor(request: Partial<ScanRequest>, afterId = 0, size = 20, legacyContains = false, signal?: AbortSignal) {
  return postRequest<ScanCursorPage>('/api/v1/scan/cursor/condition', request, { params: { afterId, size, legacyContains }, signal })
}
