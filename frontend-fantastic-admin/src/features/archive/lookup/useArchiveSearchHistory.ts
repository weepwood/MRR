import type { ArchiveHistoryPage } from '@/api/modules/archive-search-history'
import { useUserStore } from '@/store/modules/user'
import { ARCHIVE_SEARCH_HISTORY_STORAGE_KEY } from '@/utils/archive-local-state'
import { AUTH_STORAGE_KEYS } from '@/utils/auth-storage'
import { normalizeMedicalRecordCode } from '@/utils/medical-record-code'
import { checkSessionPermission } from '@/utils/permission'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

/** Legacy shared storage is deleted, never read or migrated to an arbitrary user. */
export { ARCHIVE_SEARCH_HISTORY_STORAGE_KEY }
export const ARCHIVE_SEARCH_HISTORY_UPDATED_EVENT = 'mrr:archive-search-history-updated'
export const ARCHIVE_SEARCH_HISTORY_DISPLAY_LIMIT = 20
const MEMORY_LIMIT = 100
const HISTORY_PAGE_SIZE = 100
const HISTORY_MAX_PAGES = 10
const MEMORY_MAX_AGE = 30 * 24 * 60 * 60 * 1000
export type ArchiveSearchHistoryStatus = 'success' | 'failure'

export interface ArchiveSearchHistoryItem {
  id?: number
  key: string
  bah: string
  sjh: string
  imageCount: number
  queryCount: number
  searchedAt: number
  status: ArchiveSearchHistoryStatus
  failureReason: string
  favorite: boolean
}

export interface AddArchiveSearchHistoryInput {
  bah?: string | null
  sjh?: string | null
  imageCount?: number | null
  status?: ArchiveSearchHistoryStatus
  failureReason?: string | null
}

interface SavedHistory {
  id?: number
  favorite: boolean
}

interface HistorySession {
  userId: number
  token: string
  epoch: number
  accessDenied: boolean
  incomplete: boolean
  items: ArchiveSearchHistoryItem[]
  revision: number
  writes: Map<string, Promise<SavedHistory>>
}
let activeSession: HistorySession | null = null

export function captureArchiveSearchHistorySession(): HistorySession | null {
  let storedToken: string | null | undefined
  try {
    localStorage.removeItem(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)
  }
  catch {
    // 删除旧键失败不影响读取共享会话。
  }
  try {
    storedToken = localStorage.getItem(AUTH_STORAGE_KEYS.token)
  }
  catch {
    // Verified in-memory sessions remain usable when browser storage is blocked.
  }
  const user = useUserStore()
  const userId = Number(user.profile.id)
  if (!user.isSessionVerified || !user.token || !Number.isSafeInteger(userId) || userId <= 0
    || !checkSessionPermission(user.profile.roleCode, user.permissions, 'record:read')
    || (storedToken !== undefined && storedToken !== user.token)) {
    activeSession = null
    return null
  }
  if (activeSession?.userId !== userId || activeSession.token !== user.token || activeSession.epoch !== user.sessionEpoch) {
    activeSession = { userId, token: user.token, epoch: user.sessionEpoch, accessDenied: false, incomplete: false, items: [], revision: 0, writes: new Map() }
  }
  return activeSession
}

function isCurrent(session: HistorySession | null): session is HistorySession {
  return session !== null && captureArchiveSearchHistorySession() === session
}

function createHistoryKey(bah: string, sjh: string, status: ArchiveSearchHistoryStatus): string {
  return `${bah || 'none'}:${sjh || 'none'}:${status}`
}

function normalizeHistoryItem(value: unknown): ArchiveSearchHistoryItem | null {
  if (!value || typeof value !== 'object') { return null }
  const source = value as Record<string, unknown>
  const bah = normalizeMedicalRecordCode(source.bah)
  const sjh = normalizeMedicalRecordCode(source.sjh)
  const searchedAt = Number(source.searchedAt)
  const imageCount = Number(source.imageCount)
  const queryCount = Number(source.queryCount)
  const status = source.status === 'failure' ? 'failure' : 'success'
  if ((!bah && !sjh) || !Number.isSafeInteger(searchedAt) || searchedAt <= 0
    || searchedAt <= Date.now() - MEMORY_MAX_AGE || searchedAt > Date.now()) {
    return null
  }
  const id = Number(source.id)
  return {
    ...(Number.isSafeInteger(id) && id > 0 ? { id } : {}),
    key: createHistoryKey(bah, sjh, status),
    bah,
    sjh,
    imageCount: Number.isFinite(imageCount) ? Math.max(0, Math.floor(imageCount)) : 0,
    queryCount: status === 'success' && Number.isFinite(queryCount) ? Math.max(1, Math.floor(queryCount)) : 0,
    searchedAt,
    status,
    failureReason: status === 'failure' ? '查询失败' : '',
    favorite: source.favorite === true,
  }
}

function normalizeItems(items: ArchiveSearchHistoryItem[]): ArchiveSearchHistoryItem[] {
  const seen = new Set<string>()
  return items.map(normalizeHistoryItem).filter((item): item is ArchiveSearchHistoryItem => {
    if (!item || seen.has(item.key)) { return false }
    seen.add(item.key)
    return true
  }).slice(0, MEMORY_LIMIT)
}

function notifyUpdated() {
  // Consumers re-read the current session; events never carry another session's data.
  if (typeof window !== 'undefined') { window.dispatchEvent(new Event(ARCHIVE_SEARCH_HISTORY_UPDATED_EVENT)) }
}

// Replace the session object so every request captured before denial becomes stale.
// A later authorized list response may re-enable history for this same identity.
function denyHistoryAccess(session: HistorySession) {
  if (!isCurrent(session)) { return }
  activeSession = { ...session, accessDenied: true, incomplete: false, items: [], revision: 0, writes: new Map() }
  notifyUpdated()
}

function writeHistory(session: HistorySession, items: ArchiveSearchHistoryItem[]): ArchiveSearchHistoryItem[] {
  if (!isCurrent(session) || session.accessDenied) { return [] }
  session.items = normalizeItems(items)
  session.revision++
  notifyUpdated()
  return session.items.map(item => ({ ...item }))
}

export function isArchiveSearchHistoryIncomplete(): boolean {
  const session = captureArchiveSearchHistorySession()
  return Boolean(session && !session.accessDenied && session.incomplete)
}

export function readArchiveSearchHistory(): ArchiveSearchHistoryItem[] {
  const session = captureArchiveSearchHistorySession()
  if (!session || session.accessDenied) { return [] }
  session.items = normalizeItems(session.items)
  return session.items.map(item => ({ ...item }))
}

// 同一次查询只创建一条记录。收藏跟随创建回执，按键串行，并保留最后确认的值。
function persistHistory(session: HistorySession, item: ArchiveSearchHistoryItem, previous?: ArchiveSearchHistoryItem): void {
  const key = item.key
  const pending = session.writes.get(key)
  const initial = { id: previous?.id, favorite: previous?.favorite ?? item.favorite }
  const operation: Promise<SavedHistory> = (pending ?? Promise.resolve(initial)).then(async (saved) => {
    const baseline = previous ? saved : initial
    try {
      if (!isCurrent(session) || session.accessDenied) { return baseline }
      const api = await import('@/api/modules/archive-search-history')
      if (!isCurrent(session) || session.accessDenied) { return baseline }
      if (previous) {
        if (!saved.id || session.writes.get(key) !== operation) { return saved }
        await api.updateArchiveSearchHistoryFavorite(saved.id, item.favorite, session.token)
        return { id: saved.id, favorite: item.favorite }
      }
      const { data } = await api.createArchiveSearchHistory({
        bah: item.bah,
        sjh: item.sjh,
        success: item.status === 'success',
        imageCount: item.imageCount,
        queryCount: item.queryCount,
        failureReason: item.failureReason,
        favorite: item.favorite,
        searchedAt: new Date(item.searchedAt).toISOString().slice(0, 19),
      }, session.token)
      const id = Number(data?.id)
      return Number.isSafeInteger(id) && id > 0 ? { id, favorite: item.favorite } : baseline
    }
    catch (error: unknown) {
      if (isSessionAccessDenied(error)) { denyHistoryAccess(session) }
      return baseline
    }
  })
  session.writes.set(key, operation)
  void operation.then((saved) => {
    if (session.writes.get(key) !== operation) { return }
    session.writes.delete(key)
    if (!isCurrent(session)) { return }
    writeHistory(session, session.items.map(row => row.key === key ? { ...row, ...saved } : row))
  })
}

export async function loadArchiveSearchHistory(): Promise<ArchiveSearchHistoryItem[]> {
  const session = captureArchiveSearchHistorySession()
  if (!session) { return [] }
  const revision = session.revision
  try {
    const { getArchiveSearchHistory } = await import('@/api/modules/archive-search-history')
    if (!isCurrent(session)) { return [] }
    let items: ArchiveSearchHistoryItem[] = []
    let page: ArchiveHistoryPage = { limit: HISTORY_PAGE_SIZE }
    let incomplete = false
    const cursors = new Set<string>()
    for (let index = 0; index < HISTORY_MAX_PAGES; index++) {
      if (!isCurrent(session)) { return [] }
      if (session.revision !== revision) { return readArchiveSearchHistory() }
      const { data } = await getArchiveSearchHistory(session.token, page)
      if (!isCurrent(session)) { return [] }
      if (session.revision !== revision || !Array.isArray(data)) { return readArchiveSearchHistory() }
      const rows = data.slice(0, HISTORY_PAGE_SIZE)
      const normalized = rows.map(record => normalizeHistoryItem({
        ...record,
        status: record.success === false ? 'failure' : 'success',
        searchedAt: new Date(String(record.searchedAt || '')).getTime(),
      })).filter((item): item is ArchiveSearchHistoryItem => Boolean(item))
      items = normalizeItems([...items, ...normalized].sort((left, right) => right.searchedAt - left.searchedAt))
      // Older servers may ignore the opt-in limit. Never keep reading an oversized response.
      if (data.length > HISTORY_PAGE_SIZE) { incomplete = true; break }
      if (items.length >= MEMORY_LIMIT || rows.length < HISTORY_PAGE_SIZE) { break }
      const last = rows.at(-1)
      const beforeId = Number(last?.id)
      const beforeSearchedAt = last?.searchedAt
      if (!Number.isSafeInteger(beforeId) || beforeId <= 0 || typeof beforeSearchedAt !== 'string'
        || !Number.isFinite(Date.parse(beforeSearchedAt))) { incomplete = true; break }
      const key = JSON.stringify([beforeSearchedAt, beforeId])
      if (cursors.has(key) || index === HISTORY_MAX_PAGES - 1) { incomplete = true; break }
      cursors.add(key)
      // Preserve the server's raw timestamp, including sub-millisecond precision.
      page = { limit: HISTORY_PAGE_SIZE, beforeSearchedAt, beforeId }
    }
    if (session.writes.size) {
      // 保留正在保存的记录，其他查询仍按服务端结果刷新。
      const pending = session.items.filter(item => session.writes.has(item.key))
      items = [...pending, ...items.filter(item => !session.writes.has(item.key))]
        .sort((left, right) => right.searchedAt - left.searchedAt)
    }
    session.accessDenied = false
    session.incomplete = incomplete
    return writeHistory(session, items)
  }
  catch (error: unknown) {
    if (isSessionAccessDenied(error)) {
      denyHistoryAccess(session)
      return []
    }
    return isCurrent(session) ? readArchiveSearchHistory() : []
  }
}

export function addArchiveSearchHistory(input: AddArchiveSearchHistoryInput, session = captureArchiveSearchHistorySession()): ArchiveSearchHistoryItem[] {
  if (!isCurrent(session) || session.accessDenied) { return [] }
  const bah = normalizeMedicalRecordCode(input.bah)
  const sjh = normalizeMedicalRecordCode(input.sjh)
  if (!bah && !sjh) { return readArchiveSearchHistory() }
  const status = input.status === 'failure' ? 'failure' : 'success'
  const key = createHistoryKey(bah, sjh, status)
  const existing = session.items.find(item => item.key === key)
  const item: ArchiveSearchHistoryItem = {
    key,
    bah,
    sjh,
    status,
    searchedAt: Date.now(),
    imageCount: Number.isFinite(Number(input.imageCount)) ? Math.max(0, Math.floor(Number(input.imageCount))) : 0,
    queryCount: status === 'success' ? (existing?.queryCount ?? 0) + 1 : 0,
    failureReason: status === 'failure' ? '查询失败' : '',
    favorite: existing?.favorite ?? false,
  }
  const items = writeHistory(session, [item, ...session.items.filter(history => history.key !== key)])
  persistHistory(session, item)
  return items
}

export function removeArchiveSearchHistory(key: string): ArchiveSearchHistoryItem[] {
  const session = captureArchiveSearchHistorySession()
  return session ? writeHistory(session, session.items.filter(item => item.key !== key)) : []
}

export function toggleArchiveSearchHistoryFavorite(key: string): ArchiveSearchHistoryItem[] {
  const session = captureArchiveSearchHistorySession()
  if (!session || session.accessDenied) { return [] }
  const previous = readArchiveSearchHistory()
  const items = writeHistory(session, previous.map(item => item.key === key ? { ...item, favorite: !item.favorite } : item))
  const changed = items.find(item => item.key === key)
  const original = previous.find(item => item.key === key)
  if (changed && original) { persistHistory(session, changed, original) }
  return items
}

export function clearArchiveSearchHistory(): void {
  activeSession = null
  try { localStorage.removeItem(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY) }
  catch { /* Storage may be unavailable. */ }
  notifyUpdated()
}
