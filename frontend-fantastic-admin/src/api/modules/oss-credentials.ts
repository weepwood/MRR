import { getRequest, postRequest } from '../index'

export interface OssCredentialStatus {
  enabled: boolean
  saved: boolean
  pendingRestart: boolean
}

export interface OssCredentialWrite {
  accessKeyId: string
  accessKeySecret: string
  currentPassword: string
}

export function getOssCredentialStatus() {
  return getRequest<OssCredentialStatus>('/api/v1/system/oss-credentials', { skipGlobalError: true })
}

export function saveOssCredentials(value: OssCredentialWrite) {
  return postRequest<void, OssCredentialWrite>('/api/v1/system/oss-credentials', value, { skipGlobalError: true })
}
