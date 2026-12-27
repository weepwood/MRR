import type { AxiosResponse } from 'axios'
import type { ApiResult, BAHImageData } from '../types'
import axios from 'axios'
import { readonly, shallowRef } from 'vue'

export interface ExternalArchiveCase {
  bah: string
  sjh?: string
  patientName?: string
  department?: string
  admissionTime?: string
}

export interface ExternalArchiveSession {
  clientId: string
  externalUserId: string
  allowDownload: boolean
  expiresIn: number
  cases: ExternalArchiveCase[]
}

export interface ExternalArchiveRequestOptions {
  timeout?: number
  signal?: AbortSignal
}

const externalArchiveSessionState = shallowRef<ExternalArchiveSession | null>(null)

export const externalArchiveSession = readonly(externalArchiveSessionState)

const LOGOUT_PATH = '/api/v1/external/archive/logout'
const logoutStatus = shallowRef<'idle' | 'pending' | 'failed' | 'done'>('idle')
export const externalLogoutStatus = readonly(logoutStatus)
let logoutGeneration = 0

export function setExternalArchiveSession(session: ExternalArchiveSession): void {
  logoutGeneration++
  logoutStatus.value = 'idle'
  externalArchiveSessionState.value = session
}

export function clearExternalArchiveSession(): void {
  externalArchiveSessionState.value = null
}

const externalApi = axios.create({
  baseURL: import.meta.env.DEV ? '/proxy/' : import.meta.env.VITE_APP_API_BASEURL,
  timeout: 1000 * 60,
  responseType: 'json',
  withCredentials: true,
})

externalApi.interceptors.response.use((response) => {
  if (response.config.responseType === 'blob') {
    return response
  }
  const payload = response.data
  if (payload?.code === 200) {
    return payload
  }
  // 注销发出前已清空旧会话，迟到的拒绝不能再次清理新会话。
  if (payload?.code === 401 && !response.config.signal?.aborted && response.config.url !== LOGOUT_PATH) {
    clearExternalArchiveSession()
  }
  const error = new Error(payload?.message || '外部影像访问失败')
  Object.assign(error, { response })
  return Promise.reject(error)
}, (error) => {
  if (error?.response?.status === 401 && !error.config?.signal?.aborted && error.config?.url !== LOGOUT_PATH) {
    clearExternalArchiveSession()
  }
  return Promise.reject(error)
})

export async function logoutExternalArchive() {
  if (!externalArchiveSessionState.value && logoutStatus.value !== 'failed') { return }
  const generation = ++logoutGeneration
  logoutStatus.value = 'pending'
  clearExternalArchiveSession()
  try {
    await externalApi.post(LOGOUT_PATH, null, { timeout: 15000 })
    if (generation === logoutGeneration) { logoutStatus.value = 'done' }
  }
  catch {
    if (generation === logoutGeneration) { logoutStatus.value = 'failed' }
  }
}

export function exchangeExternalArchiveTicket(ticket: string, options: ExternalArchiveRequestOptions = {}) {
  return externalApi.post<unknown, ApiResult<ExternalArchiveSession>>(
    '/api/v1/external/archive/session',
    { ticket },
    { timeout: options.timeout, signal: options.signal },
  )
}

export function getExternalArchiveContext(options: ExternalArchiveRequestOptions = {}) {
  return externalApi.get<unknown, ApiResult<ExternalArchiveSession>>('/api/v1/external/archive/context', {
    timeout: options.timeout,
    signal: options.signal,
  })
}

export function getExternalArchiveImages(bah: string, sjh?: string, forceRefresh = false) {
  return externalApi.get<unknown, ApiResult<BAHImageData[]>>('/api/v1/external/archive/images', {
    params: {
      bah,
      sjh: sjh || undefined,
      ...(forceRefresh ? { _: Date.now() } : {}),
    },
    headers: forceRefresh
      ? {
          'Cache-Control': 'no-cache',
          'Pragma': 'no-cache',
        }
      : undefined,
  })
}

export function downloadExternalArchive(bah: string, sjh?: string) {
  // Static demos cannot issue a real external archive session or return a real ZIP.
  if (import.meta.env.MODE === 'pages' || import.meta.env.MODE === 'mock') {
    return Promise.reject(new Error('静态演示不支持外部影像档案下载'))
  }
  return externalApi.get<Blob, AxiosResponse<Blob>>('/api/v1/external/archive/download', {
    params: {
      bah,
      sjh: sjh || undefined,
    },
    responseType: 'blob',
  })
}
