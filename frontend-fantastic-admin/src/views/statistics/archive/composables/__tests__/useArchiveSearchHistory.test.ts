import { flushPromises } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AUTH_STORAGE_KEYS } from '@/utils/auth-storage'
import {
  addArchiveSearchHistory,
  ARCHIVE_SEARCH_HISTORY_STORAGE_KEY,
  clearArchiveSearchHistory,
  isArchiveSearchHistoryIncomplete,
  loadArchiveSearchHistory,
  readArchiveSearchHistory,
  removeArchiveSearchHistory,
  toggleArchiveSearchHistoryFavorite,
} from '../useArchiveSearchHistory'

const { user, api } = vi.hoisted(() => ({
  user: { token: 'synthetic-session-a', isSessionVerified: true, profile: { id: 1 }, permissions: ['record:read'], sessionEpoch: 0 },
  api: { getArchiveSearchHistory: vi.fn(), createArchiveSearchHistory: vi.fn(), updateArchiveSearchHistoryFavorite: vi.fn() },
}))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))
vi.mock('@/api/modules/archive-search-history', () => api)

beforeEach(() => {
  vi.resetAllMocks()
  Object.assign(user, { token: 'synthetic-session-a', isSessionVerified: true, profile: { id: 1 }, permissions: ['record:read'], sessionEpoch: 0 })
  localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
  api.getArchiveSearchHistory.mockResolvedValue({ data: [] })
  api.createArchiveSearchHistory.mockResolvedValue({ data: {} })
  api.updateArchiveSearchHistoryFavorite.mockResolvedValue({ data: '' })
  clearArchiveSearchHistory()
})

afterEach(() => {
  localStorage.clear()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('archive local search history', () => {
  it('stores successful archive lookups locally and moves repeated items to the front', () => {
    vi.useFakeTimers()

    vi.setSystemTime(1000)
    addArchiveSearchHistory({ bah: '12345678', sjh: '00000088', imageCount: 12 })
    vi.setSystemTime(2000)
    addArchiveSearchHistory({ bah: '87654321', sjh: '00000099', imageCount: 8 })
    vi.setSystemTime(3000)
    addArchiveSearchHistory({ bah: '12345678', sjh: '00000088', imageCount: 15 })

    expect(readArchiveSearchHistory()).toEqual([
      {
        key: '12345678:00000088:success',
        bah: '12345678',
        sjh: '00000088',
        imageCount: 15,
        queryCount: 2,
        searchedAt: 3000,
        status: 'success',
        failureReason: '',
        favorite: false,
      },
      {
        key: '87654321:00000099:success',
        bah: '87654321',
        sjh: '00000099',
        imageCount: 8,
        queryCount: 1,
        searchedAt: 2000,
        status: 'success',
        failureReason: '',
        favorite: false,
      },
    ])
  })

  it('keeps failed lookups separately from successful lookups', () => {
    addArchiveSearchHistory({ bah: '12345678', status: 'success', imageCount: 12 })
    addArchiveSearchHistory({ bah: '12345678', status: 'failure', failureReason: 'SYNTHETIC_PRIVATE_ERROR' })

    expect(readArchiveSearchHistory()).toMatchObject([
      { key: '12345678:none:failure', status: 'failure', failureReason: '查询失败' },
      { key: '12345678:none:success', status: 'success', imageCount: 12 },
    ])
  })

  it('caps the in-memory recent history at 100 records', () => {
    vi.spyOn(Date, 'now').mockImplementation(() => Number(localStorage.getItem('test-clock') || 0) + 1)

    for (let index = 0; index < 105; index += 1) {
      localStorage.setItem('test-clock', String(index))
      addArchiveSearchHistory({ bah: String(10000000 + index), imageCount: index })
    }

    const history = readArchiveSearchHistory()
    expect(history).toHaveLength(100)
    expect(history[0]?.bah).toBe('10000104')
    expect(history.at(-1)?.bah).toBe('10000005')
  })

  function pageRows(length: number, offset = 0, repeated = true) {
    const now = Date.now()
    return Array.from({ length }, (_, index) => ({
      id: 10000 - offset - index,
      bah: repeated ? 'SYNTHETIC-REPEATED' : `SYNTHETIC-${offset + index}`,
      success: true,
      searchedAt: new Date(now - (offset + index + 1) * 1000).toISOString(),
    }))
  }

  it('deduplicates across bounded pages without starving distinct recent lookups', async () => {
    const rows = [...pageRows(150), ...pageRows(99, 150, false)]
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: rows.slice(0, 100) })
      .mockResolvedValueOnce({ data: rows.slice(100, 200) })
      .mockResolvedValueOnce({ data: rows.slice(200) })
    const complete = await loadArchiveSearchHistory()
    expect(complete).toHaveLength(100)
    expect(complete[0]?.id).toBe(10000)
    expect(complete.at(-1)?.bah).toBe('SYNTHETIC-248')
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(3)
    expect(api.getArchiveSearchHistory).toHaveBeenNthCalledWith(1, user.token, { limit: 100 })
    expect(api.getArchiveSearchHistory).toHaveBeenNthCalledWith(2, user.token, {
      limit: 100,
      beforeId: rows[99].id,
      beforeSearchedAt: rows[99].searchedAt,
    })
    expect(isArchiveSearchHistoryIncomplete()).toBe(false)
  })

  it('stops at 100 unique items without fetching more rows', async () => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: pageRows(100, 0, false) })
    expect(await loadArchiveSearchHistory()).toHaveLength(100)
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(1)
    expect(isArchiveSearchHistoryIncomplete()).toBe(false)
  })

  it('marks a duplicate-dense 1000-row budget as incomplete and clears that state on fresh load', async () => {
    for (let i = 0; i < 10; i++) {
      api.getArchiveSearchHistory.mockResolvedValueOnce({ data: pageRows(100, i * 100) })
    }
    expect(await loadArchiveSearchHistory()).toHaveLength(1)
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(10)
    expect(isArchiveSearchHistoryIncomplete()).toBe(true)
    expect(await loadArchiveSearchHistory()).toEqual([])
    expect(isArchiveSearchHistoryIncomplete()).toBe(false)
  })

  it('stops a legacy oversized response or repeated cursor and reports partial history', async () => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: pageRows(101) })
    expect(await loadArchiveSearchHistory()).toHaveLength(1)
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(1)
    expect(isArchiveSearchHistoryIncomplete()).toBe(true)
    const rows = pageRows(100)
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: rows }).mockResolvedValueOnce({ data: rows })
    expect(await loadArchiveSearchHistory()).toHaveLength(1)
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(3)
    expect(isArchiveSearchHistoryIncomplete()).toBe(true)
  })

  it('does not publish a partial snapshot when a later page is denied', async () => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: pageRows(100) })
      .mockRejectedValueOnce({ response: { status: 403 } })
    expect(await loadArchiveSearchHistory()).toEqual([])
    expect(readArchiveSearchHistory()).toEqual([])
    expect(isArchiveSearchHistoryIncomplete()).toBe(false)
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(2)
  })

  it('abandons a late page after session change without publishing its rows', async () => {
    let resolvePage: (value: unknown) => void = () => {}
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: pageRows(100) })
      .mockImplementationOnce(() => new Promise((resolve) => { resolvePage = resolve }))
    const pending = loadArchiveSearchHistory()
    await flushPromises()
    expect(api.getArchiveSearchHistory).toHaveBeenCalledTimes(2)
    expect(readArchiveSearchHistory()).toEqual([])
    user.sessionEpoch++
    resolvePage({ data: pageRows(20, 100, false) })
    expect(await pending).toEqual([])
    expect(readArchiveSearchHistory()).toEqual([])
    expect(isArchiveSearchHistoryIncomplete()).toBe(false)
  })

  it('removes one record or clears all records', () => {
    addArchiveSearchHistory({ bah: '12345678', sjh: '00000088', imageCount: 12 })
    addArchiveSearchHistory({ bah: '87654321', sjh: '00000099', imageCount: 8 })

    const [first] = readArchiveSearchHistory()
    removeArchiveSearchHistory(first.key)
    expect(readArchiveSearchHistory()).toHaveLength(1)

    clearArchiveSearchHistory()
    expect(readArchiveSearchHistory()).toEqual([])
    expect(localStorage.getItem(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)).toBeNull()
  })

  it.each([false, true])('新查询等待生成的 ID 后再收藏，不重建或修改上一条记录，重复查询 %s', async (repeat) => {
    if (repeat) {
      api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 11, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
      await loadArchiveSearchHistory()
    }
    const created = Promise.withResolvers<unknown>()
    api.createArchiveSearchHistory.mockReturnValueOnce(created.promise)
    const [row] = addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    await flushPromises()
    toggleArchiveSearchHistoryFavorite(row.key)
    await flushPromises()
    expect(api.createArchiveSearchHistory).toHaveBeenCalledTimes(1)
    expect(api.updateArchiveSearchHistoryFavorite).not.toHaveBeenCalled()
    created.resolve({ data: { id: 22 } })
    await flushPromises()
    expect(api.updateArchiveSearchHistoryFavorite).toHaveBeenCalledExactlyOnceWith(22, true, user.token)
    expect(readArchiveSearchHistory()).toMatchObject([{ id: 22, favorite: true }])
  })

  it.each([true, false])('串行保存同条收藏，末次失败回到最后确认值，首次成功 %s', async (confirmed) => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 21, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
    const [row] = await loadArchiveSearchHistory()
    const first = Promise.withResolvers<unknown>()
    api.updateArchiveSearchHistoryFavorite.mockReturnValueOnce(first.promise).mockRejectedValueOnce(new Error('second'))
    toggleArchiveSearchHistoryFavorite(row.key)
    await flushPromises()
    toggleArchiveSearchHistoryFavorite(row.key)
    await flushPromises()
    expect(api.updateArchiveSearchHistoryFavorite).toHaveBeenCalledTimes(1)
    if (confirmed) { first.resolve({ data: '' }) }
    else { first.reject(new Error('first')) }
    await flushPromises()
    expect(api.updateArchiveSearchHistoryFavorite).toHaveBeenNthCalledWith(2, 21, false, user.token)
    expect(readArchiveSearchHistory()[0].favorite).toBe(confirmed)
  })

  it('收藏在途时旧列表不能覆盖乐观值，确认后允许重新加载', async () => {
    const original = { id: 21, bah: 'SYNTHETIC-A', favorite: false, searchedAt: new Date().toISOString() }
    api.getArchiveSearchHistory.mockResolvedValue({ data: [original] })
    const [row] = await loadArchiveSearchHistory()
    const saved = Promise.withResolvers<unknown>()
    api.updateArchiveSearchHistoryFavorite.mockReturnValueOnce(saved.promise)
    toggleArchiveSearchHistoryFavorite(row.key)
    await flushPromises()
    await loadArchiveSearchHistory()
    expect(readArchiveSearchHistory()[0].favorite).toBe(true)
    saved.resolve({ data: '' })
    await flushPromises()
    expect((await loadArchiveSearchHistory())[0].favorite).toBe(false)
  })

  it('保存中的收藏不影响其他历史的刷新，换号后不发送排队的更新', async () => {
    const original = { id: 31, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [original] })
      .mockResolvedValueOnce({ data: [original, { ...original, id: 32, bah: 'SYNTHETIC-B' }] })
    const [row] = await loadArchiveSearchHistory()
    const saved = Promise.withResolvers<unknown>()
    api.updateArchiveSearchHistoryFavorite.mockReturnValueOnce(saved.promise)
    toggleArchiveSearchHistoryFavorite(row.key)
    await flushPromises()
    const refreshed = await loadArchiveSearchHistory()
    expect(refreshed.find(item => item.id === 31)?.favorite).toBe(true)
    expect(refreshed.some(item => item.id === 32)).toBe(true)
    toggleArchiveSearchHistoryFavorite(row.key)
    user.sessionEpoch++
    saved.resolve({ data: '' })
    await flushPromises()
    expect(api.updateArchiveSearchHistoryFavorite).toHaveBeenCalledTimes(1)
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it('创建未获有效 ID 时不重复创建或借用旧 ID', async () => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 44, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
    await loadArchiveSearchHistory()
    api.createArchiveSearchHistory.mockResolvedValueOnce({ data: { id: 0 } })
    const [row] = addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    toggleArchiveSearchHistoryFavorite(row.key)
    await flushPromises()
    expect(api.createArchiveSearchHistory).toHaveBeenCalledTimes(1)
    expect(api.updateArchiveSearchHistoryFavorite).not.toHaveBeenCalled()
    expect(readArchiveSearchHistory()[0].id).toBeUndefined()
    expect(readArchiveSearchHistory()[0].favorite).toBe(false)
  })

  it('persists a record favorite state', () => {
    addArchiveSearchHistory({ bah: '12345678', imageCount: 12 })
    const [historyItem] = readArchiveSearchHistory()

    toggleArchiveSearchHistoryFavorite(historyItem.key)
    expect(readArchiveSearchHistory()[0]?.favorite).toBe(true)

    toggleArchiveSearchHistoryFavorite(historyItem.key)
    expect(readArchiveSearchHistory()[0]?.favorite).toBe(false)
  })

  it('removes legacy shared storage without reading or adopting it', () => {
    localStorage.setItem(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY, JSON.stringify([{ bah: 'SYNTHETIC-LEGACY', searchedAt: Date.now() }]))
    expect(readArchiveSearchHistory()).toEqual([])
    expect(localStorage.getItem(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)).toBeNull()
  })

  it('never stores medical history in localStorage and sanitizes API failure text', async () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A', status: 'failure', failureReason: 'SYNTHETIC_PRIVATE_ERROR' })
    await flushPromises()
    expect(localStorage.getItem(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)).toBeNull()
    expect(JSON.stringify(api.createArchiveSearchHistory.mock.calls)).not.toContain('SYNTHETIC_PRIVATE_ERROR')
  })

  it('does not reuse A history when B has no server records', async () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    user.token = 'synthetic-session-b'
    user.profile = { id: 2 }
    localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
    expect(await loadArchiveSearchHistory()).toEqual([])
  })

  it('rejects unverified or missing identities without sending history requests', async () => {
    user.isSessionVerified = false
    addArchiveSearchHistory({ bah: 'SYNTHETIC-UNVERIFIED' })
    expect(await loadArchiveSearchHistory()).toEqual([])
    await flushPromises()
    expect(api.createArchiveSearchHistory).not.toHaveBeenCalled()
    expect(api.getArchiveSearchHistory).not.toHaveBeenCalled()
    user.isSessionVerified = true
    user.profile = { id: 0 }
    addArchiveSearchHistory({ bah: 'SYNTHETIC-NO-ID' })
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it('invalidates cached records when the same user receives a new token', () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    user.token = 'synthetic-session-a-next'
    localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it('ignores a late server response from a previous session', async () => {
    let finish: (value: unknown) => void = () => {}
    api.getArchiveSearchHistory.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
    const old = loadArchiveSearchHistory()
    await flushPromises()
    user.token = 'synthetic-session-b'
    user.profile = { id: 2 }
    localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
    finish({ data: [{ id: 1, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
    expect(await old).toEqual([])
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it('does not send a queued A creation using the next session token', async () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    user.token = 'synthetic-session-b'
    user.profile = { id: 2 }
    localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
    await flushPromises()
    expect(api.createArchiveSearchHistory).not.toHaveBeenCalled()
  })

  it('does not roll back B history when an A favorite update fails late', async () => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 1, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
    await loadArchiveSearchHistory()
    let reject: (error: Error) => void = () => {}
    api.updateArchiveSearchHistoryFavorite.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
    toggleArchiveSearchHistoryFavorite(readArchiveSearchHistory()[0].key)
    await flushPromises()
    user.token = 'synthetic-session-b'
    user.profile = { id: 2 }
    localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
    addArchiveSearchHistory({ bah: 'SYNTHETIC-B' })
    reject(new Error('synthetic failure'))
    await flushPromises()
    expect(readArchiveSearchHistory().map(item => item.bah)).toEqual(['SYNTHETIC-B'])
  })

  it('expires memory records at 30 days and tolerates unavailable localStorage', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-10-01T00:00:00Z'))
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    vi.setSystemTime(new Date('2026-10-31T00:00:00Z'))
    expect(readArchiveSearchHistory()).toEqual([])
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => { throw new Error('blocked') })
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked') })
    addArchiveSearchHistory({ bah: 'SYNTHETIC-MEMORY' })
    expect(readArchiveSearchHistory()[0]?.bah).toBe('SYNTHETIC-MEMORY')
  })

  it('rolls back only the failed favorite even when unrelated history was added', async () => {
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 1, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
    await loadArchiveSearchHistory()
    let reject: (error: Error) => void = () => {}
    api.updateArchiveSearchHistoryFavorite.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
    toggleArchiveSearchHistoryFavorite(readArchiveSearchHistory()[0].key)
    await flushPromises()
    addArchiveSearchHistory({ bah: 'SYNTHETIC-NEW' })
    reject(new Error('synthetic failure'))
    await flushPromises()
    expect(readArchiveSearchHistory().map(item => item.bah)).toEqual(['SYNTHETIC-NEW', 'SYNTHETIC-A'])
    expect(readArchiveSearchHistory().find(item => item.bah === 'SYNTHETIC-A')?.favorite).toBe(false)
  })

  it('clears memory and blocks history when the verified profile loses record permission', async () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    await flushPromises()
    api.createArchiveSearchHistory.mockClear()
    user.permissions = []
    expect(readArchiveSearchHistory()).toEqual([])
    expect(addArchiveSearchHistory({ bah: 'SYNTHETIC-DENIED' })).toEqual([])
    expect(await loadArchiveSearchHistory()).toEqual([])
    await flushPromises()
    expect(api.createArchiveSearchHistory).not.toHaveBeenCalled()
    expect(api.getArchiveSearchHistory).not.toHaveBeenCalled()
  })

  it('does not reuse a session with the same token after its epoch changes', () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    user.sessionEpoch++
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it.each([401, 403])('clears history on HTTP %i, blocks optimistic writes until a fresh authorized load', async (status) => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    await flushPromises()
    api.createArchiveSearchHistory.mockClear()
    api.getArchiveSearchHistory.mockRejectedValueOnce({ response: { status } })
    expect(await loadArchiveSearchHistory()).toEqual([])
    expect(readArchiveSearchHistory()).toEqual([])
    expect(addArchiveSearchHistory({ bah: 'SYNTHETIC-DENIED' })).toEqual([])
    await flushPromises()
    expect(api.createArchiveSearchHistory).not.toHaveBeenCalled()
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 2, bah: 'SYNTHETIC-RESTORED', searchedAt: new Date().toISOString() }] })
    expect((await loadArchiveSearchHistory()).map(item => item.bah)).toEqual(['SYNTHETIC-RESTORED'])
    expect(addArchiveSearchHistory({ bah: 'SYNTHETIC-NEW' })[0]?.bah).toBe('SYNTHETIC-NEW')
  })

  it('preserves current memory on ordinary transport failures', async () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    api.getArchiveSearchHistory.mockRejectedValueOnce(new Error('synthetic network error'))
    expect((await loadArchiveSearchHistory()).map(item => item.bah)).toEqual(['SYNTHETIC-A'])
  })

  it('clears history on creation or favorite authorization denial, including business codes', async () => {
    api.createArchiveSearchHistory.mockRejectedValueOnce({ code: 403 })
    addArchiveSearchHistory({ bah: 'SYNTHETIC-DENIED' })
    await flushPromises()
    expect(readArchiveSearchHistory()).toEqual([])
    api.getArchiveSearchHistory.mockResolvedValueOnce({ data: [{ id: 1, bah: 'SYNTHETIC-A', searchedAt: new Date().toISOString() }] })
    await loadArchiveSearchHistory()
    api.updateArchiveSearchHistoryFavorite.mockRejectedValueOnce({ response: { status: 403 } })
    toggleArchiveSearchHistoryFavorite(readArchiveSearchHistory()[0].key)
    await flushPromises()
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it('does not repopulate memory from a read that started before access denial', async () => {
    let finish!: (value: unknown) => void
    api.getArchiveSearchHistory.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
    const old = loadArchiveSearchHistory()
    await flushPromises()
    api.getArchiveSearchHistory.mockRejectedValueOnce({ response: { status: 403 } })
    expect(await loadArchiveSearchHistory()).toEqual([])
    finish({ data: [{ id: 1, bah: 'SYNTHETIC-STALE', searchedAt: new Date().toISOString() }] })
    expect(await old).toEqual([])
    expect(readArchiveSearchHistory()).toEqual([])
  })

  it('does not clear B history on a late A authorization denial', async () => {
    let reject!: (error: unknown) => void
    api.getArchiveSearchHistory.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
    const old = loadArchiveSearchHistory()
    await flushPromises()
    user.token = 'synthetic-session-b'
    user.profile = { id: 2 }
    localStorage.setItem(AUTH_STORAGE_KEYS.token, user.token)
    addArchiveSearchHistory({ bah: 'SYNTHETIC-B' })
    reject({ response: { status: 403 } })
    expect(await old).toEqual([])
    expect(readArchiveSearchHistory().map(item => item.bah)).toEqual(['SYNTHETIC-B'])
  })

  it('drops old history when another tab changes or removes the stored auth token', () => {
    addArchiveSearchHistory({ bah: 'SYNTHETIC-A' })
    localStorage.removeItem(AUTH_STORAGE_KEYS.token)
    expect(readArchiveSearchHistory()).toEqual([])
  })
})

it('清理历史旧键失败时仍检查已更换的共享令牌', () => {
  addArchiveSearchHistory({ bah: 'SYN-A', sjh: 'SYN-1', imageCount: 1 })
  expect(readArchiveSearchHistory()).toHaveLength(1)
  localStorage.setItem(AUTH_STORAGE_KEYS.token, 'synthetic-session-b')
  vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => { throw new Error('read-only storage') })
  expect(readArchiveSearchHistory()).toEqual([])
})
