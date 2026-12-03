import { getRequest, postRequest } from '../index'

export interface OssProbeSettings {
  configured: boolean
  writeEnabled: boolean
  loadedGeneration: number
  conditionalCreate: boolean
  pathStyleAccess: boolean
}
export interface OssProbeCheck {
  id: string
  status: 'passed' | 'failed' | 'unknown' | 'skipped'
  message: string
  elapsedMs: number
}
export interface OssProbeReport {
  mode: 'read' | 'write'
  checkedAt: string
  loadedGeneration: number
  checks: OssProbeCheck[]
  cleanup: 'not_applicable' | 'not_needed' | 'current_objects_absent' | 'unconfirmed' | 'unknown'
  probePrefix?: string | null
  payloadBytes: number
}
const path = '/api/v1/system/oss-capabilities'
export function getOssProbeSettings() {
  return getRequest<OssProbeSettings>(path, { skipGlobalError: true, retry: false, timeout: 5000 })
}
export function runOssProbe(mode: 'read' | 'write') {
  return postRequest<OssProbeReport>(path, { mode, confirmed: mode === 'write' }, { skipGlobalError: true, retry: false, timeout: 120000 })
}
