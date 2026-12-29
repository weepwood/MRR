import type { BAHRecord } from '../types'
import { getRequest, postRequest } from '../index'

export interface PatientSearchRecord extends BAHRecord {
  admissiontime?: string | null
  sjh?: string
  ruyuan?: string
  bingqu?: string
  chuangwei?: string
}

export interface IdCardArchiveCase {
  patientRecordId?: number
  relationState?: 'LINKED' | 'LEGACY_LOW' | 'REVIEW_REQUIRED'
  archiveId?: string
  bah?: string
  sjh?: string
  name?: string
  ruyuan?: string
  admissionTime?: string
  department?: string
  bingqu?: string
  chuangwei?: string
}

/** 已核实的同证件住院。首项为传入上架号，原始证件号始终留在服务端。 */
export function getArchiveHistory(sjh: string, signal?: AbortSignal) {
  return postRequest<IdCardArchiveCase[]>('/api/v1/search/archive-history', { sjh }, { signal, skipGlobalError: true })
}

export interface IdCardArchiveSearchResponse {
  token: string
  maskedIdCard: string
  cases: IdCardArchiveCase[]
}

/** POST /api/v1/search/getBAHByID — 身份证原文仅进入请求体 */
export function getBAHByIdCard(idCard: string, signal?: AbortSignal) {
  return postRequest<PatientSearchRecord[]>('/api/v1/search/getBAHByID', { idCard }, { signal })
}

/** POST /api/v1/search/archive-cases — 查询身份证对应全部影像档案并生成 URL 令牌 */
export function getArchiveCasesByIdCard(idCard: string, signal?: AbortSignal) {
  return postRequest<IdCardArchiveSearchResponse>('/api/v1/search/archive-cases', { idCard }, { signal })
}

/** GET /api/v1/search/archive-cases?id=... — 从混淆 URL 令牌恢复身份证查询 */
export function getArchiveCasesByToken(token: string, signal?: AbortSignal) {
  return getRequest<IdCardArchiveSearchResponse>('/api/v1/search/archive-cases', {
    signal,
    params: { id: token },
  })
}

/** GET /api/v1/search/patient/{bah} — 根据病案号查询患者信息 */
export function getPatientByBah(bah: string, signal?: AbortSignal) {
  return getRequest<PatientSearchRecord[]>(`/api/v1/search/patient/${bah}`, { signal })
}

export interface ArchivePatientReadResponse {
  archiveId: string
  state: 'LINKED' | 'UNLINKED' | 'REVIEW_REQUIRED'
  patient: (BAHRecord & { sjh: string }) | null
}

/** Exact read after image lookup. Optional metadata must never interrupt image viewing. */
export function getPatientByArchive(archiveId: string, bah: string, sjh: string, signal?: AbortSignal) {
  return getRequest<ArchivePatientReadResponse>(`/api/v1/search/archive-patient/${archiveId}`, {
    signal,
    params: { bah, sjh },
    skipGlobalError: true,
  })
}
