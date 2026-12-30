import { getRequest, postRequest } from '../index'

export interface BackendRestartStatus {
  databaseCheck?: string
  available: boolean
  bootId: string
  restarting: boolean
}

const path = '/api/v1/system/backend-restart'
export function getBackendRestartStatus() {
  return getRequest<BackendRestartStatus>(path, { skipGlobalError: true, retry: false, timeout: 4000, skipResponseMetrics: true })
}

export function requestBackendRestart(currentPassword: string) {
  return postRequest<{ bootId: string, accepted: boolean, uncertain: boolean }, { currentPassword: string, confirmed: boolean }>(
    path,
    { currentPassword, confirmed: true },
    { skipGlobalError: true, retry: false, timeout: 25000, skipResponseMetrics: true },
  )
}
