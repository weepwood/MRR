import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { useUserStore } from '../user'

const api = vi.hoisted(() => ({ login: vi.fn(), permission: vi.fn(), logout: vi.fn() }))
const push = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
const storage = vi.hoisted(() => ({ clear: vi.fn(), write: vi.fn(), profile: vi.fn() }))
vi.mock('@/api/modules/user', () => ({ default: api }))
vi.mock('@/router', () => ({ default: { currentRoute: { value: { fullPath: '/logs', name: 'logs' } }, push } }))
vi.mock('@/utils/auth-storage', () => ({
  AUTH_STORAGE_KEYS: { token: 'mrr:auth:token' },
  readAuthStorage: () => ({ account: '', token: '', avatar: '', permissions: [], profile: {} }),
  clearAuthSessionStorage: storage.clear,
  writeAuthSession: storage.write,
  writeAuthProfile: storage.profile,
  writeDemoLoggedOut: vi.fn(),
}))
vi.mock('../settings', () => ({ useSettingsStore: () => ({ settings: { home: { fullPath: '/' } }, updateSettings: vi.fn() }) }))
vi.mock('../route', () => ({ useRouteStore: () => ({ removeRoutes: vi.fn() }) }))
vi.mock('../menu', () => ({ useMenuStore: () => ({ setActived: vi.fn() }) }))
vi.mock('../tabbar', () => ({ useTabbarStore: () => ({ clean: vi.fn() }) }))

function pending<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}
const user = (username: string) => ({ username, roleCode: 'OPERATOR', permissions: ['log:read'] })

beforeEach(() => {
  vi.clearAllMocks()
  push.mockResolvedValue(undefined)
  setActivePinia(createPinia())
  api.logout.mockResolvedValue(undefined)
})

describe('会话代次与注销', () => {
  it('切换会话后旧资料响应不覆盖当前用户', async () => {
    const store = useUserStore()
    store.setSession({ token: 'a', user: user('alpha') })
    const old = pending<{ data: ReturnType<typeof user> }>()
    api.permission.mockReturnValueOnce(old.promise)
    const request = store.getPermissions()
    expect(api.permission).toHaveBeenLastCalledWith('a')
    store.setSession({ token: 'b', user: user('beta') })
    old.resolve({ data: user('alpha') })
    await request
    expect(store.profile.username).toBe('beta')
    expect(store.token).toBe('b')
    expect(storage.profile).not.toHaveBeenCalled()
  })

  it('同一会话的迟到资料不能覆盖更新权限', async () => {
    const store = useUserStore()
    store.setSession({ token: 'a', user: user('alpha') })
    const old = pending<{ data: ReturnType<typeof user> }>()
    api.permission.mockReturnValueOnce(old.promise).mockResolvedValueOnce({ data: { ...user('alpha'), permissions: [] } })
    const request = store.getPermissions()
    await store.getPermissions()
    old.resolve({ data: user('alpha') })
    await request
    expect(store.permissions).toEqual([])
  })

  it('本地注销同步完成，旧撤销请求不清除新会话', async () => {
    const store = useUserStore()
    store.setSession({ token: 'a', user: user('alpha') })
    const revoke = pending<void>()
    api.logout.mockReturnValueOnce(revoke.promise)
    const epoch = store.sessionEpoch
    const logout = store.logout()
    expect(store.sessionEpoch).toBeGreaterThan(epoch)
    expect(store.token).toBe('')
    expect(store.profile).toEqual({})
    expect(store.permissions).toEqual([])
    if (!import.meta.env.VITE_APP_DEMO_MODE) { expect(api.logout).toHaveBeenCalledWith('a') }
    store.setSession({ token: 'b', user: user('beta') })
    revoke.resolve()
    await logout
    expect(store.token).toBe('b')
    expect(store.profile.username).toBe('beta')
  })

  it('注销期间迟到的登录响应不能恢复会话', async () => {
    const store = useUserStore()
    const old = pending<{ data: { token: string, user: ReturnType<typeof user> } }>()
    api.login.mockReturnValueOnce(old.promise)
    const login = store.login({ account: 'alpha', password: 'synthetic' })
    store.clearSession()
    old.resolve({ data: { token: 'a', user: user('alpha') } })
    await expect(login).rejects.toThrow('已失效')
    expect(store.isLogin).toBe(false)
  })
})

it('另一标签页切换令牌时仅清除本页，不删除共享存储新令牌', async () => {
  setActivePinia(createPinia())
  push.mockResolvedValue(undefined)
  const store = useUserStore()
  store.setSession({ token: 'a', user: user('alpha') })
  storage.clear.mockClear()
  await store.invalidateExternalSession('a')
  expect(store.token).toBe('a')
  await store.invalidateExternalSession('b')
  expect(store.token).toBe('')
  expect(store.profile).toEqual({})
  expect(storage.clear).not.toHaveBeenCalled()
})

it('更换账号和注销清除筛选缓存，并拒绝旧页面迟到写入', () => {
  const store = useUserStore()
  store.setSession({ token: 'a', user: user('alpha') })
  const oldPage = useListFilterCache<{ keyword: string }>('patients')
  oldPage.save({ keyword: 'SYNTHETIC-A' })
  store.setSession({ token: 'b', user: user('beta') })
  expect(oldPage.restore()).toBeUndefined()
  oldPage.save({ keyword: 'SYNTHETIC-LATE-A' })
  const newPage = useListFilterCache<{ keyword: string }>('patients')
  expect(newPage.restore()).toBeUndefined()
  newPage.save({ keyword: 'SYNTHETIC-B' })
  store.clearSession()
  expect(newPage.restore()).toBeUndefined()
  expect(useListFilterCache('patients').restore()).toBeUndefined()
})

describe('登录响应解析', () => {
  it('解析嵌套 data 结构的登录响应并写入会话', async () => {
    api.login.mockResolvedValueOnce({
      data: { data: { token: 'nested-token', user: user('alpha'), nextAction: 'NONE' } },
    })
    const store = useUserStore()

    const next = await store.login({ account: 'alpha', password: 'synthetic' })

    expect(next).toBe('NONE')
    expect(store.token).toBe('nested-token')
    expect(store.profile.username).toBe('alpha')
    expect(store.permissions).toEqual(['log:read'])
    expect(storage.write).toHaveBeenCalled()
  })

  it('兼容扁平结构、accessToken 与 profile 字段', async () => {
    api.login.mockResolvedValueOnce({
      data: { accessToken: 'flat-token', profile: { username: 'beta', mustChangePassword: true } },
    })
    const store = useUserStore()

    const next = await store.login({ account: 'beta', password: 'synthetic' })

    expect(next).toBe('CHANGE_PASSWORD')
    expect(store.token).toBe('flat-token')
    expect(store.profile.username).toBe('beta')
  })

  it('响应缺少用户名时回退账号名，且不与响应对象共享引用', async () => {
    const responseUser = {}
    api.login.mockResolvedValueOnce({ data: { jwt: 'jwt-token', user: responseUser } })
    const store = useUserStore()

    const next = await store.login({ account: 'gamma', password: 'synthetic' })

    expect(next).toBe('NONE')
    expect(store.token).toBe('jwt-token')
    expect(store.profile.username).toBe('gamma')
    expect(store.profile).not.toBe(responseUser)
  })
})

describe('会话校验失败的状态归类', () => {
  async function verifyWithRejection(error: unknown) {
    const store = useUserStore()
    store.token = 'a'
    api.permission.mockRejectedValueOnce(error)
    await expect(store.verifySession()).rejects.toBeTruthy()
    return store
  }

  it('收到 HTTP 401 时回到匿名状态', async () => {
    const store = await verifyWithRejection({ response: { status: 401 } })
    expect(store.sessionStatus).toBe('anonymous')
  })

  it('服务端异常时标记暂不可用并保留令牌', async () => {
    const store = await verifyWithRejection({ response: { status: 500 } })
    expect(store.sessionStatus).toBe('unavailable')
    expect(store.token).toBe('a')
  })

  it('仅带 status 字段的业务对象不被误判为 HTTP 401', async () => {
    const store = await verifyWithRejection({ status: 401, message: '业务错误' })
    expect(store.sessionStatus).toBe('unavailable')
  })

  it('网络错误时标记暂不可用', async () => {
    const store = await verifyWithRejection(new Error('Network Error'))
    expect(store.sessionStatus).toBe('unavailable')
  })
})

it.each(['logout', 'requestLogout'] as const)('另一标签页已更换账号时 %s 不清除新账号', async (action) => {
  localStorage.setItem('mrr:auth:token', 'a')
  try {
    const store = useUserStore()
    store.setSession({ token: 'a', user: user('alpha') })
    localStorage.setItem('mrr:auth:token', 'b')
    await store[action]()
    expect(store.token).toBe('')
    expect(storage.clear).not.toHaveBeenCalled()
  }
  finally {
    localStorage.removeItem('mrr:auth:token')
  }
})

it.each([
  ['/idcard/SYNTHETIC-A', '/idcard'],
  ['/archive?bah=SYNTHETIC-A#private', '/archive'],
  ['/logs', '/logs'],
])('退出时登录地址不携带旧查询 %s', async (url, expected) => {
  const store = useUserStore()
  store.setSession({ token: 'a', user: user('alpha') })
  await store.logout(url)
  expect(push).toHaveBeenCalledWith({ name: 'login', query: { redirect: expected } })
})

it('仅在内存登录的页面也不能覆盖后来出现的其他账号', async () => {
  const store = useUserStore()
  store.setSession({ token: 'memory-a', user: user('alpha') })
  localStorage.setItem('mrr:auth:token', 'other-b')
  try {
    store.markPasswordChangeRequired()
    store.clearSession()
    expect(storage.profile).not.toHaveBeenCalled()
    expect(storage.clear).not.toHaveBeenCalled()
  }
  finally {
    localStorage.removeItem('mrr:auth:token')
  }
})

it('当前账号正常退出仍清除自己的共享会话', async () => {
  localStorage.setItem('mrr:auth:token', 'a')
  try {
    const store = useUserStore()
    store.setSession({ token: 'a', user: user('alpha') })
    await store.logout()
    expect(storage.clear).toHaveBeenCalledOnce()
  }
  finally {
    localStorage.removeItem('mrr:auth:token')
  }
})

describe('交付前的身份复核', () => {
  const actor = { ...user('alpha'), id: 11, permissions: ['record:read'] }
  it('没有已验证会话时不发起交付复核', async () => {
    expect(await useUserStore().refreshOutputPermissions()).toBe(false)
    expect(api.permission).not.toHaveBeenCalled()
  })

  it.each([{}, { ...actor, id: 12 }, { ...actor, username: 'beta' }])('身份不完整或不符时不采纳新资料 %#', async (data) => {
    const store = useUserStore()
    store.setSession({ token: 'a', user: actor })
    api.permission.mockResolvedValueOnce({ data })
    expect(await store.refreshOutputPermissions()).toBe(false)
    expect(storage.profile).not.toHaveBeenCalled()
  })

  it.each([['active', false, true], ['disabled', false, false], ['active', true, false]] as const)('复核账号状态 %s 和强制改密 %s', async (status, mustChangePassword, accepted) => {
    const store = useUserStore()
    store.setSession({ token: 'a', user: actor })
    api.permission.mockResolvedValueOnce({ data: { ...actor, permissions: [], status, mustChangePassword } })
    expect(await store.refreshOutputPermissions()).toBe(accepted)
    expect(store.permissions).toEqual([])
  })

  it('交付前发生二次登录，即使回到同账号也拒绝旧响应', async () => {
    const store = useUserStore()
    store.setSession({ token: 'a', user: actor })
    const old = pending<{ data: typeof actor }>()
    api.permission.mockReturnValueOnce(old.promise)
    const result = store.refreshOutputPermissions()
    store.setSession({ token: 'b', user: actor })
    old.resolve({ data: actor })
    expect(await result).toBe(false)
    expect(storage.profile).not.toHaveBeenCalled()
  })
})
