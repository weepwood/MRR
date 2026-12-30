import type { PatientImportWarnings } from './patients'
import { demoCsvResponse, isDemoFileMode } from '../demo-file'
import { getRequest, postRequest } from '../index'
import { getRawRequest, postRawRequest } from '../raw-response'
import { sessionOrigin } from '../session-origin'

export type DataExchangeDataset = 'patients' | 'statistics' | 'archive-boxes' | 'scan'
export type DataExchangeExportDataset = DataExchangeDataset | 'archives'

export interface DataExchangeImportError {
  rowNumber: number
  field: string
  message: string
  value: string
}

export interface DataExchangeImportResult {
  dataset: 'MR_PATIENT' | 'MR_STATISTICS' | 'MR_ARCHIVE_BOX_RECORD' | 'MR_SCAN'
  fileName: string
  encoding: string
  dryRun: boolean
  canImport: boolean
  patientWarnings?: PatientImportWarnings | null
  totalRows: number
  validRows: number
  insertedRows: number
  /** 旧版统计回执中为按上架号匹配的登记数，含未变化行。 */
  updatedRows: number
  matchedRows?: number
  changedRows?: number
  duplicateRows: number
  errorRows: number
  errorsTruncated: boolean
  errors: DataExchangeImportError[]
}

export interface PatientExchangeFilters {
  keyword?: string
}

export interface StatisticsExchangeFilters {
  keyword?: string
  bah?: string
  sjh?: string
  type?: string
  startDate?: string
  endDate?: string
}

export interface ArchiveExchangeFilters {
  keyword?: string
  bah?: string
  sjh?: string
  patientId?: string
  type?: string
  startDate?: string
  endDate?: string
}

export interface ArchiveBoxExchangeFilters {
  keyword?: string
  bah?: string
  sjh?: string
  boxNo?: string
  status?: string
}

export interface ScanExchangeFilters {
  bah?: string
  sjh?: string
  brxh?: string
  folder?: string
  filename?: string
  btype?: number
  afterId?: number
}

export function importDataExchangeFile(dataset: DataExchangeDataset, file: File, dryRun: boolean) {
  const formData = new FormData()
  formData.append('file', file)
  formData.append('dryRun', String(dryRun))
  return postRequest<DataExchangeImportResult>(`/api/v1/data-exchange/${dataset}/import`, formData, {
    timeout: 10 * 60 * 1000,
  })
}

export function downloadDataExchangeTemplate(dataset: DataExchangeDataset) {
  if (isDemoFileMode) { return getRequest<{ text: string, name: string }>(`/api/v1/data-exchange/${dataset}/template`).then(r => demoCsvResponse(r.data)) }
  return getRawRequest<Blob>(`/api/v1/data-exchange/${dataset}/template`, {
    responseType: 'blob',
  })
}

export function exportDataExchangeCsv(
  dataset: DataExchangeExportDataset,
  params: Record<string, string | number | undefined>,
  signal?: AbortSignal,
) {
  const options = { ...sessionOrigin(), signal, skipGlobalError: true, timeout: 5 * 60 * 1000 }
  if (dataset === 'patients') {
    const patientCsv = '/api/v1/data-exchange/patients/export/csv'
    if (isDemoFileMode) { return postRequest<{ text: string, name: string }>(patientCsv, params, options).then(r => demoCsvResponse(r.data)) }
    return postRawRequest<Blob>(patientCsv, params, { ...options, responseType: 'blob' })
  }
  if (isDemoFileMode) { return getRequest<{ text: string, name: string }>(`/api/v1/data-exchange/${dataset}/export/csv`, { ...options, params }).then(r => demoCsvResponse(r.data)) }
  return getRawRequest<Blob>(`/api/v1/data-exchange/${dataset}/export/csv`, { ...options, params, responseType: 'blob' })
}
