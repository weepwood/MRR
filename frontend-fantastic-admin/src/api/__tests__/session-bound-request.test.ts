import axios, { AxiosError, AxiosHeaders } from 'axios'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import api, { revokeAuthSession } from '../index'
import { cancelArchiveExportJob, createArchiveExportJob, getArchiveExportJob } from '../modules/archive-export'
import apiUser from '../modules/user'

const { user } = vi.hoisted(() => ({ user: { isLogin: true, isSessionVerified: true, token: 'synthetic-a', sessionEpoch: 0, requestLogout: vi.fn(), sharedSessionIsCurrent: vi.fn(() => true), markPasswordChangeRequired: vi.fn() } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))

describe('session-bound history requests', () => {
  beforeEach(() => { Object.assign(user, { isLogin: true, isSessionVerified: true, token: 'synthetic-a' }) })

  it('cancels a queued request before the adapter when the token changes', async () => {
    const adapter = vi.fn()
    const response = api.post('/api/v1/archive-search-history', { bah: 'SYNTHETIC-A' }, {
      authSessionToken: 'synthetic-a',
      skipGlobalError: true,
      skipResponseMetrics: true,
      adapter,
    })
    user.token = 'synthetic-b'
    await expect(response).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(adapter).not.toHaveBeenCalled()
  })

  it('sends matching verified requests through the existing adapter and auth header', async () => {
    const adapter = vi.fn(async config => ({ config, status: 200, statusText: 'OK', headers: new AxiosHeaders(), data: { code: 200, data: [] } }))
    await api.get('/api/v1/archive-search-history', {
      authSessionToken: 'synthetic-a',
      skipResponseMetrics: true,
      adapter,
    })
    expect(adapter).toHaveBeenCalledOnce()
    expect(adapter.mock.calls[0][0].headers.get('Authorization')).toBe('Bearer synthetic-a')
  })

  it('rejects a session that is no longer verified', async () => {
    user.isSessionVerified = false
    const adapter = vi.fn()
    await expect(api.get('/api/v1/archive-search-history', {
      authSessionToken: 'synthetic-a',
      skipGlobalError: true,
      skipResponseMetrics: true,
      adapter,
    })).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(adapter).not.toHaveBeenCalled()
  })

  it.each([401, 428])('does not apply late session A auth failures (%s) to B', async (status) => {
    let fail: (reason: unknown) => void = () => {}
    const adapter = vi.fn(config => new Promise((_, reject) => {
      fail = () => reject(new AxiosError('synthetic failure', 'ERR_BAD_REQUEST', config, {}, {
        config,
        status,
        statusText: 'Denied',
        headers: new AxiosHeaders(),
        data: {},
      }))
    }))
    const response = api.get('/api/v1/archive-search-history', {
      authSessionToken: 'synthetic-a',
      skipResponseMetrics: true,
      adapter,
    })
    await vi.waitFor(() => expect(adapter).toHaveBeenCalled())
    user.token = 'synthetic-b'
    fail(undefined)
    await expect(response).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(user.requestLogout).not.toHaveBeenCalled()
  })
})

it('candidate verification permits only matching auth/me token', async () => {
  user.token = 'synthetic-a'
  user.isSessionVerified = false
  const adapter = vi.fn(async config => ({ config, status: 200, statusText: 'OK', headers: new AxiosHeaders(), data: { code: 200, data: {} } }))
  await api.get('/api/v1/auth/me', { authSessionToken: 'synthetic-a', skipResponseMetrics: true, adapter })
  expect(adapter.mock.calls[0][0].headers.get('Authorization')).toBe('Bearer synthetic-a')
  await expect(api.get('/api/v1/auth/me', { authSessionToken: 'synthetic-b', adapter })).rejects.toMatchObject({ code: 'ERR_CANCELED' })
  expect(adapter).toHaveBeenCalledOnce()
})

it('revokes captured token without reading replacement account token', async () => {
  user.token = 'synthetic-b'
  const post = vi.spyOn(axios, 'post').mockResolvedValue({ status: 200 })
  await revokeAuthSession('synthetic-a')
  expect(post).toHaveBeenCalledExactlyOnceWith('/api/v1/auth/logout', undefined, expect.objectContaining({
    timeout: 5000,
    headers: { Authorization: 'Bearer synthetic-a' },
  }))
})

describe('ordinary dispatched request session identity', () => {
  beforeEach(() => {
    Object.assign(user, { token: 'synthetic-a', sessionEpoch: 1, isLogin: true, isSessionVerified: true })
    user.requestLogout.mockClear()
  })

  it.each([401, 428, 200])('late ordinary response %s cannot affect the replacement session', async (status) => {
    let finish!: () => void
    const adapter = vi.fn(config => new Promise((resolve, reject) => {
      finish = () => {
        const response = { config, status, statusText: 'synthetic', headers: new AxiosHeaders(), data: { code: status, data: [] } }
        if (status === 200) {
          resolve(response)
        }
        else { reject(new AxiosError('synthetic', 'ERR_BAD_REQUEST', config, {}, response)) }
      }
    }))
    const request = api.get('/api/v1/logs/search', { adapter, skipResponseMetrics: true })
    await vi.waitFor(() => expect(adapter).toHaveBeenCalledOnce())
    user.token = 'synthetic-b'
    user.sessionEpoch++
    finish()
    await expect(request).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(user.requestLogout).not.toHaveBeenCalled()
  })

  it('same token with a new session epoch rejects the old success', async () => {
    let finish!: () => void
    const adapter = vi.fn(config => new Promise((resolve) => {
      finish = () => resolve({ config, status: 200, statusText: 'OK', headers: new AxiosHeaders(), data: { code: 200, data: [] } })
    }))
    const request = api.get('/api/v1/logs/search', { adapter, skipResponseMetrics: true })
    await vi.waitFor(() => expect(adapter).toHaveBeenCalledOnce())
    user.sessionEpoch++
    finish()
    await expect(request).rejects.toMatchObject({ code: 'ERR_CANCELED' })
  })
})

describe('storage event delivery gap', () => {
  beforeEach(() => {
    Object.assign(user, { token: 'synthetic-a', sessionEpoch: 1, isLogin: true, isSessionVerified: true })
    user.requestLogout.mockClear()
    user.sharedSessionIsCurrent.mockReturnValue(true)
    user.markPasswordChangeRequired.mockClear()
  })

  it.each([401, 428, 200])('rejects stale response %s before the storage event arrives', async (status) => {
    let finish!: () => void
    const adapter = vi.fn(config => new Promise((resolve, reject) => {
      finish = () => {
        const response = { config, status, statusText: 'synthetic', headers: new AxiosHeaders(), data: { code: status, data: [] } }
        if (status === 200) { resolve(response) }
        else { reject(new AxiosError('synthetic', 'ERR_BAD_REQUEST', config, {}, response)) }
      }
    }))
    const request = api.get('/api/v1/logs/search', { adapter, skipResponseMetrics: true })
    await vi.waitFor(() => expect(adapter).toHaveBeenCalledOnce())
    user.sharedSessionIsCurrent.mockReturnValue(false)
    finish()
    await expect(request).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(user.requestLogout).not.toHaveBeenCalled()
    expect(user.markPasswordChangeRequired).not.toHaveBeenCalled()
  })

  it('rejects outgoing work from a stale shared session', async () => {
    user.sharedSessionIsCurrent.mockReturnValue(false)
    const adapter = vi.fn(async config => ({ config, status: 200, statusText: 'OK', headers: new AxiosHeaders(), data: { code: 200, data: [] } }))
    await expect(api.get('/api/v1/logs/search', { adapter, skipResponseMetrics: true })).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(adapter).not.toHaveBeenCalled()
  })
})

describe('export job queued ownership', () => {
  it.each([
    () => createArchiveExportJob({ format: 'ZIP', ids: [1] }),
    () => getArchiveExportJob('synthetic-job'),
    () => cancelArchiveExportJob('synthetic-job'),
  ])('rejects queued export operation after same-token epoch change', async (operation) => {
    Object.assign(user, { token: 'synthetic-a', sessionEpoch: 1, isLogin: true, isSessionVerified: true })
    user.sharedSessionIsCurrent.mockReturnValue(true)
    const previous = api.defaults.adapter
    const adapter = vi.fn(async config => ({ config, status: 200, statusText: 'OK', headers: new AxiosHeaders(), data: { code: 200, data: {} } }))
    api.defaults.adapter = adapter
    try {
      const request = operation()
      user.sessionEpoch++
      await expect(request).rejects.toMatchObject({ code: 'ERR_CANCELED' })
      expect(adapter).not.toHaveBeenCalled()
    }
    finally { api.defaults.adapter = previous }
  })
})

describe('administrator queued ownership', () => {
  it.each([
    () => apiUser.updateRole('DOCTOR', { expectedVersion: 'a'.repeat(64), permissions: '' }),
    () => apiUser.resetUserPassword(7, { administratorPassword: 'synthetic', temporaryPasswordValidHours: 1 }),
    () => apiUser.disableUser(7),
    () => apiUser.getUsers(),
  ])('rejects queued administrative work after same-token epoch change', async (operation) => {
    Object.assign(user, { token: 'synthetic-a', sessionEpoch: 1, isLogin: true, isSessionVerified: true })
    user.sharedSessionIsCurrent.mockReturnValue(true)
    const previous = api.defaults.adapter
    const adapter = vi.fn(async config => ({ config, status: 200, statusText: 'OK', headers: new AxiosHeaders(), data: { code: 200, data: {} } }))
    api.defaults.adapter = adapter
    try {
      const request = operation()
      user.sessionEpoch++
      await expect(request).rejects.toMatchObject({ code: 'ERR_CANCELED' })
      expect(adapter).not.toHaveBeenCalled()
    }
    finally { api.defaults.adapter = previous }
  })
})
