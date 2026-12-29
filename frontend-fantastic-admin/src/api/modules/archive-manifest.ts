import { getRequest, postRequest } from '../index'
import { sessionOrigin } from '../session-origin'

export interface ManifestObservation {
  version: number
  archiveId: number
  status: string
  processed: number
  verified: number
  anomalies: number
  completeDigestAvailable: boolean
  createdAt: string
  updatedAt: string
  snapshotCount?: number | null
  recoveryCount?: number
}

export interface ManifestIssue {
  cursor: number
  scanId: number
  status: string
  bytesRead: number
  digestAvailable: boolean
  checkedAt: string
}

const base = '/api/v1/operations/archive-manifests'

export function getLatestManifest(archiveId: number) {
  return getRequest<{ enabled: boolean, latest: ManifestObservation | null }>(base, { ...sessionOrigin(), params: { archiveId } })
}

export function startManifest(archiveId: number) {
  return postRequest<ManifestObservation>(base, undefined, { ...sessionOrigin(), params: { archiveId }, retry: false })
}

export function resumeManifest(archiveId: number, version: number) {
  return postRequest<ManifestObservation>(`${base}/${version}/resume`, undefined, { ...sessionOrigin(), params: { archiveId }, retry: false })
}

export function cancelManifest(version: number) {
  return postRequest<ManifestObservation>(`${base}/${version}/cancel`, undefined, { ...sessionOrigin(), retry: false })
}

export function getManifestIssues(version: number, after = 0) {
  return getRequest<ManifestIssue[]>(`${base}/${version}/anomalies`, { ...sessionOrigin(), params: { after } })
}

export function getManifestHistory(archiveId: number, before?: number) {
  return getRequest<ManifestObservation[]>(`${base}/history`, { ...sessionOrigin(), params: { archiveId, before } })
}

export function getManifestVersion(version: number) {
  return getRequest<ManifestObservation>(`${base}/${version}`, sessionOrigin())
}

export interface ManifestComparison {
  archiveId: number
  baseVersion: number
  targetVersion: number
  baseCount: number
  targetCount: number
  added: number
  removed: number
  changed: number
  unchanged: number
  digestComparison: 'SAME' | 'DIFFERENT' | 'UNAVAILABLE'
}

export function getManifestComparison(archiveId: number, baseVersion: number, targetVersion: number) {
  return getRequest<ManifestComparison>(`${base}/compare`, { ...sessionOrigin(), params: { archiveId, baseVersion, targetVersion } })
}

export interface ManifestSegment {
  number: number
  firstOrdinal: number
  lastOrdinal: number
  planned: number
  processed: number
  verified: number
  anomalies: number
}

export interface ManifestReport {
  version: number
  archiveId: number
  status: string
  snapshotCount: number
  processed: number
  verified: number
  anomalies: number
  completeDigestAvailable: boolean
  updatedAt: string
  segments: ManifestSegment[]
  anomalyCounts: Record<string, number>
}

export function getManifestReport(archiveId: number, version: number) {
  return getRequest<ManifestReport>(`${base}/${version}/report`, { ...sessionOrigin(), params: { archiveId } })
}
