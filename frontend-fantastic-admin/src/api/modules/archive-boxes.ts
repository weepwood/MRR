import type { PaginatedResult } from '../types'
import { deleteRequest, getRequest, postRequest, putRequest } from '../index'
import { sessionOrigin } from '../session-origin'

export type ArchiveBoxStatus = 'NORMAL' | 'MISSING' | 'MISPLACED' | 'CONFLICT' | 'OTHER'

export interface ArchiveBoxRecord {
  id?: number
  editVersion?: string
  bah?: string
  suggestedBah?: string
  sjh?: string
  boxNo?: string
  expectedBoxNo?: string
  status: ArchiveBoxStatus
  remark?: string
  createdAt?: string
  updatedAt?: string
}

export interface ArchiveBoxRecordPayload {
  originalDetails?: Pick<ArchiveBoxRecord, 'boxNo' | 'expectedBoxNo' | 'status' | 'remark'>
  originalCodes?: { bah?: string, sjh?: string }
  bah?: string
  sjh?: string
  boxNo?: string
  expectedBoxNo?: string
  status: ArchiveBoxStatus
  remark?: string
}

export interface ArchiveBoxSummary {
  totalRecords: number
  totalBoxes: number
  missingCount: number
  abnormalCount: number
}

export interface ArchiveBoxGroup {
  boxNo: string
  recordCount: number
  abnormalCount: number
  updatedAt?: string
}

export interface ArchiveBoxQuery {
  page: number
  size: number
  keyword?: string
  bah?: string
  sjh?: string
  boxNo?: string
  status?: ArchiveBoxStatus | ''
  sortBy?: 'bah' | 'sjh' | 'boxNo' | 'status' | 'createdAt' | 'updatedAt'
  sortOrder?: 'asc' | 'desc'
}

export function getArchiveBoxRecords(params: ArchiveBoxQuery, signal?: AbortSignal) {
  return getRequest<PaginatedResult<ArchiveBoxRecord>>('/api/v1/archive-box-records', { ...sessionOrigin(), params, signal })
}

export function getArchiveBoxRecord(id: number) {
  return getRequest<ArchiveBoxRecord>(`/api/v1/archive-box-records/${id}`, sessionOrigin())
}

export function getArchiveBoxRecordsByCode(code: string) {
  return getRequest<ArchiveBoxRecord[]>(`/api/v1/archive-box-records/record/${encodeURIComponent(code)}`, sessionOrigin())
}

export function getArchiveBoxRecordsByBox(boxNo: string) {
  return getRequest<ArchiveBoxRecord[]>(`/api/v1/archive-box-records/box/${encodeURIComponent(boxNo)}`, sessionOrigin())
}

export function getArchiveBoxSummary(signal?: AbortSignal) {
  return getRequest<ArchiveBoxSummary>('/api/v1/archive-box-records/summary', { ...sessionOrigin(), signal })
}

export function getArchiveBoxGroups(params: { page: number, size: number, keyword?: string }, signal?: AbortSignal) {
  return getRequest<PaginatedResult<ArchiveBoxGroup>>('/api/v1/archive-box-records/boxes', { ...sessionOrigin(), params, signal })
}

export function createArchiveBoxRecord(payload: ArchiveBoxRecordPayload) {
  return postRequest<ArchiveBoxRecord>('/api/v1/archive-box-records', payload, sessionOrigin())
}

export function updateArchiveBoxRecord(id: number, payload: ArchiveBoxRecordPayload) {
  return putRequest<ArchiveBoxRecord>(`/api/v1/archive-box-records/${id}`, payload, sessionOrigin())
}

export function deleteArchiveBoxRecord(id: number, expectedVersion: string) {
  return deleteRequest<string>(`/api/v1/archive-box-records/${id}`, { ...sessionOrigin(), headers: { 'X-Record-Version': expectedVersion } })
}

export interface ArchiveBoxLookupItem {
  sjh: string
  bah?: string
}
export interface ArchiveBoxLookupRow {
  sjh: string
  bah?: string | null
  boxNo?: string | null
  status: ArchiveBoxStatus | 'NOT_FOUND' | 'MISMATCH' | 'AMBIGUOUS'
}

export function lookupArchiveBoxes(items: ArchiveBoxLookupItem[], output: boolean, signal: AbortSignal) {
  const config = { ...sessionOrigin(), signal, retry: false, skipGlobalError: true }
  return output
    ? postRequest<ArchiveBoxLookupRow[]>('/api/v1/archive-box-records/batch-lookup/export', { items }, config)
    : postRequest<ArchiveBoxLookupRow[]>('/api/v1/archive-box-records/batch-lookup', { items }, config)
}
