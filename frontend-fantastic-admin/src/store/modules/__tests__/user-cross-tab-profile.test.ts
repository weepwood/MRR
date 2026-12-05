import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AUTH_STORAGE_KEYS } from '@/utils/auth-storage'
import { useUserStore } from '../user'

const api = vi.hoisted(() => ({ login: vi.fn(), permission: vi.fn(), logout: vi.fn() }))
vi.mock('@/api/modules/user', () => ({ default: api }))
vi.mock('@/router', () => ({ default: { currentRoute: { value: { fullPath: '/', name: 'home' } }, push: vi.fn() } }))
vi.mock('../settings', () => ({ useSettingsStore: () => ({ settings: { home: { fullPath: '/' } }, updateSettings: vi.fn() }) }))
vi.mock('../route', () => ({ useRouteStore: () => ({ removeRoutes: vi.fn() }) }))
vi.mock('../menu', () => ({ useMenuStore: () => ({ setActived: vi.fn() }) }))
vi.mock('../tabbar', () => ({ useTabbarStore: () => ({ clean: vi.fn() }) }))

beforeEach(() => {
  localStorage.clear()
  vi.clearAllMocks()
  setActivePinia(createPinia())
})

describe('跨标签页资料请求归属', () => {
  it.each(['logout', 'replacement'])('共享会话发生 %s 后，迟到的旧资料不写回存储', async (change) => {
    const store = useUserStore()
    store.setSession({ token: 'old-token', user: { username: 'old-user' } })
    let resolve!: (value: { data: { username: string } }) => void
    api.permission.mockReturnValueOnce(new Promise((done) => { resolve = done }))
    const request = store.getPermissions()
    if (change === 'logout') {
      localStorage.removeItem(AUTH_STORAGE_KEYS.token)
      localStorage.removeItem(AUTH_STORAGE_KEYS.profile)
    }
    else {
      localStorage.setItem(AUTH_STORAGE_KEYS.token, 'new-token')
      localStorage.setItem(AUTH_STORAGE_KEYS.profile, JSON.stringify({ username: 'new-user' }))
    }
    resolve({ data: { username: 'old-user' } })
    await request
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.profile)).toBe(change === 'logout' ? null : JSON.stringify({ username: 'new-user' }))
    expect(store.profile.username).toBe('old-user')
    store.markPasswordChangeRequired()
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.profile)).toBe(change === 'logout' ? null : JSON.stringify({ username: 'new-user' }))
  })

  it('正常会话继续更新资料', async () => {
    const store = useUserStore()
    store.setSession({ token: 'token', user: { username: 'old-user' } })
    api.permission.mockResolvedValueOnce({ data: { username: 'updated-user' } })
    await store.getPermissions()
    expect(store.profile.username).toBe('updated-user')
    expect(JSON.parse(localStorage.getItem(AUTH_STORAGE_KEYS.profile)!)).toEqual({ username: 'updated-user' })
  })

  it('浏览器禁止存储时仍可更新内存会话', async () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked') })
    try {
      const store = useUserStore()
      store.setSession({ token: 'token', user: { username: 'old-user' } })
      api.permission.mockResolvedValueOnce({ data: { username: 'updated-user' } })
      await store.getPermissions()
      expect(store.profile.username).toBe('updated-user')
    }
    finally { setItem.mockRestore() }
  })
})
