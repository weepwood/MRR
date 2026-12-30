import { demoCsvResponse, isDemoFileMode } from '../demo-file'
import { getRequest, postRequest } from '../index'
import { getRawRequest } from '../raw-response'
import { sessionOrigin } from '../session-origin'

export interface DatabaseCheck {
  id?: string | null
  status: 'IDLE' | 'PREFLIGHT' | 'RUNNING' | 'CANCELLING' | 'CANCELLED' | 'FAILED' | 'SUCCESS'
  startedAt?: string | null
  completedAt?: string | null
  message?: string
  guards: { item: string, result: string }[]
  findings: { source: string, scope: string, item: string, detail: string, count: number }[]
}

const base = '/api/v1/system/data-quality/database-check'
const options = () => ({ ...sessionOrigin(), skipGlobalError: true })

export function getDatabaseCheck() {
  return getRequest<DatabaseCheck>(base, options())
}

export function startDatabaseCheck() {
  return postRequest<DatabaseCheck>(base, undefined, options())
}

export function cancelDatabaseCheck(id: string) {
  return postRequest<DatabaseCheck>(`${base}/${encodeURIComponent(id)}/cancel`, undefined, options())
}

export async function exportDatabaseCheck(id: string) {
  const response = isDemoFileMode
    ? demoCsvResponse((await getRequest<{ text: string, name: string }>(`${base}/${encodeURIComponent(id)}/export`, options())).data)
    : await getRawRequest<Blob>(`${base}/${encodeURIComponent(id)}/export`, { ...options(), responseType: 'blob' })
  const blob = response.data
  if (!(blob instanceof Blob) || !blob.size || blob.size > 512 * 1024 || !/^text\/csv(?:;|$)/i.test(blob.type)) {
    throw new Error('未收到有效的脱敏汇总')
  }
  return blob
}
