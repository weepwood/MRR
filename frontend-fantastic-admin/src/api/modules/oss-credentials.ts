import type { AxiosRequestConfig } from 'axios'
import { getRequest, postRequest } from '../index'

export interface OssStorageTarget {
  endpoint: string
  bucket: string
  region: string
  pathStyleAccess?: boolean
}

export interface OssCredentialStatus {
  enabled: boolean
  saved: boolean
  pendingRestart: boolean
  target?: OssStorageTarget
  targetLocked?: boolean
}

export interface OssCredentialWrite extends Partial<OssStorageTarget> {
  accessKeyId: string
  accessKeySecret: string
  currentPassword: string
}

export function getOssCredentialStatus(config?: AxiosRequestConfig) {
  return getRequest<OssCredentialStatus>('/api/v1/system/oss-credentials', { ...config, skipGlobalError: true })
}

export function saveOssCredentials(value: OssCredentialWrite) {
  return postRequest<void, OssCredentialWrite>('/api/v1/system/oss-credentials', value, { skipGlobalError: true })
}

export function resetOssStorageDemo() {
  return postRequest<void, Record<string, never>>('/api/v1/system/oss-credentials/mock-reset', {}, { skipGlobalError: true })
}
