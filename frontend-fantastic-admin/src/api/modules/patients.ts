import type { PaginatedResult } from '../types'
import { demoWorkbookBlob, isDemoFileMode } from '../demo-file'
import api, { getRequest, postRequest, putRequest } from '../index'
import { sessionOrigin } from '../session-origin'

export interface PatientRecord {
  editVersion?: string
  id?: number
  idCard?: string
  bah?: string
  sjh?: string | null
  name?: string
  ruyuan?: string
  admissiontime?: string
  department?: string
  bingqu?: string
  chuangwei?: string
}

export interface PatientUpdatePayload {
  expectedVersion?: string
  bah: string
  sjh?: string | null
  idCard?: string | null
  name?: string | null
  ruyuan?: string | null
  admissiontime?: string | null
  department?: string | null
  bingqu?: string | null
  chuangwei?: string | null
}

export interface PatientImportError {
  rowNumber: number
  field: string
  message: string
  value: string
}

export interface PatientImportWarnings {
  dateConflictRows: number
  sourceOnlyShelfRows: number
}

export interface PatientImportResult {
  fileName: string
  encoding: string
  dryRun: boolean
  canImport: boolean
  patientWarnings?: PatientImportWarnings | null
  totalRows: number
  validRows: number
  insertedRows: number
  duplicateRows: number
  errorRows: number
  errorsTruncated: boolean
  errors: PatientImportError[]
}

export interface PatientDateCount {
  date: string
  count: number
}

export interface PatientDepartmentCount {
  department: string
  count: number
}

export interface PatientAnalyticsSummary {
  year: number
  totalRecords: number
  totalArchives: number
  yearArchives: number
  missingIdCardRecords: number
  confirmedMultiRecordGroups: number
  suspectedMultiRecordGroups: number
  dateCounts: PatientDateCount[]
  departmentCounts: PatientDepartmentCount[]
}

export interface PatientMultiRecordGroup {
  matchType: 'IDCARD' | 'NAME_ONLY'
  confidence: 'HIGH' | 'LOW'
  patientName: string
  maskedIdCard?: string
  recordCount: number
  archiveCount: number
  archiveNumbers: string[]
  firstAdmissionDate?: string
  lastAdmissionDate?: string
}

/** POST /api/v1/patients/query — 关键词仅进入请求体 */
export function getPatients(params: { page: number, size: number, keyword?: string }, signal?: AbortSignal) {
  return postRequest<PaginatedResult<PatientRecord>>('/api/v1/patients/query', params, { ...sessionOrigin(), signal })
}

/** PUT /api/v1/patients/{id} — 更新患者信息 */
export function updatePatient(id: number, payload: PatientUpdatePayload) {
  return putRequest<PatientRecord, PatientUpdatePayload>(`/api/v1/patients/${id}`, payload)
}

/** GET /api/v1/patients/analytics/summary — 患者数据质量与年度统计 */
export function getPatientAnalyticsSummary(year: number, signal?: AbortSignal) {
  return getRequest<PatientAnalyticsSummary>('/api/v1/patients/analytics/summary', {
    params: { year },
    signal,
  })
}

/** GET /api/v1/patients/analytics/missing-idcard — 身份证号为空的病案 */
export function getMissingIdCardPatients(params: { page: number, size: number }, signal?: AbortSignal) {
  return getRequest<PaginatedResult<PatientRecord>>('/api/v1/patients/analytics/missing-idcard', { params, signal })
}

/** GET /api/v1/patients/analytics/multi-record-groups — 同一患者多病案分组 */
export function getPatientMultiRecordGroups(params: {
  page: number
  size: number
  includeSuspected: boolean
}, signal?: AbortSignal) {
  return getRequest<PaginatedResult<PatientMultiRecordGroup>>('/api/v1/patients/analytics/multi-record-groups', { params, signal })
}

/** POST /api/v1/patients/import — 校验或正式导入患者文件 */
export function importPatients(file: File, dryRun: boolean) {
  const formData = new FormData()
  formData.append('file', file)
  formData.append('dryRun', String(dryRun))
  return postRequest<PatientImportResult>('/api/v1/patients/import', formData, {
    timeout: 5 * 60 * 1000,
  })
}

/** POST /api/v1/patients/export/excel — 导出患者列表 */
export function exportPatientsExcel(keyword?: string) {
  if (isDemoFileMode) { return postRequest<{ base64: string, name: string }>('/api/v1/patients/export/excel', keyword ? { keyword } : {}).then(r => demoWorkbookBlob(r.data)) }
  return api.post<Blob>('/api/v1/patients/export/excel', keyword ? { keyword } : {}, {
    responseType: 'blob',
  })
}

/** GET /api/v1/patients/bah/{bah} — 根据病案号查询 */
export function getPatientByBah(bah: string) {
  return getRequest<PatientRecord[]>(`/api/v1/patients/bah/${bah}`)
}

/** POST /api/v1/patients/idcard — 根据身份证号查询 */
export function getPatientByIdCard(idCard: string) {
  return postRequest<PatientRecord[]>('/api/v1/patients/idcard', { idCard })
}
