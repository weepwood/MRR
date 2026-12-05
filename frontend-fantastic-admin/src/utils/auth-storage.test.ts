import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  AUTH_STORAGE_KEYS,
  AUTH_STORAGE_SCHEMA_VERSION,
  clearAuthSessionStorage,
  readAuthStorage,
  readRememberedAccount,
  writeRememberedAccount,
} from './auth-storage'

describe('auth storage migration and self-healing', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('migrates valid legacy session keys into the MRR namespace', () => {
    localStorage.setItem('token', 'legacy-token')
    localStorage.setItem('account', '旧用户')
    localStorage.setItem('avatar', '/legacy-avatar.png')
    localStorage.setItem('profile', JSON.stringify({ username: 'doctor', permissions: ['record:read'] }))
    localStorage.setItem('permissions', JSON.stringify(['record:read', 'record:read']))
    localStorage.setItem('login_account', 'doctor')

    const snapshot = readAuthStorage()

    expect(snapshot).toEqual({
      token: 'legacy-token',
      account: '旧用户',
      avatar: '/legacy-avatar.png',
      profile: { username: 'doctor', permissions: ['record:read'] },
      permissions: ['record:read'],
    })
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.token)).toBe('legacy-token')
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.schemaVersion)).toBe(AUTH_STORAGE_SCHEMA_VERSION)
    expect(localStorage.getItem('token')).toBeNull()
    expect(readRememberedAccount()).toBe('doctor')
    expect(localStorage.getItem('login_account')).toBeNull()
  })

  it('repairs malformed or wrongly typed JSON without dropping the token', () => {
    localStorage.setItem(AUTH_STORAGE_KEYS.schemaVersion, AUTH_STORAGE_SCHEMA_VERSION)
    localStorage.setItem(AUTH_STORAGE_KEYS.token, 'candidate-token')
    localStorage.setItem(AUTH_STORAGE_KEYS.profile, '{broken-json')
    localStorage.setItem(AUTH_STORAGE_KEYS.permissions, JSON.stringify({ admin: true }))
    localStorage.setItem('mrr:archive:preference', 'keep-me')

    const snapshot = readAuthStorage()

    expect(snapshot.token).toBe('candidate-token')
    expect(snapshot.profile).toEqual({})
    expect(snapshot.permissions).toEqual([])
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.profile)).toBeNull()
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.permissions)).toBeNull()
    expect(localStorage.getItem('mrr:archive:preference')).toBe('keep-me')
  })

  it.each([
    ['profile array', AUTH_STORAGE_KEYS.profile, JSON.stringify([])],
    ['profile string', AUTH_STORAGE_KEYS.profile, JSON.stringify('invalid')],
    ['profile null', AUTH_STORAGE_KEYS.profile, JSON.stringify(null)],
    ['permissions string', AUTH_STORAGE_KEYS.permissions, JSON.stringify('admin')],
    ['permissions object', AUTH_STORAGE_KEYS.permissions, JSON.stringify({ admin: true })],
    ['permissions null', AUTH_STORAGE_KEYS.permissions, JSON.stringify(null)],
  ])('falls back safely for %s', (_name, key, value) => {
    localStorage.setItem(AUTH_STORAGE_KEYS.schemaVersion, AUTH_STORAGE_SCHEMA_VERSION)
    localStorage.setItem(key, value)

    const snapshot = readAuthStorage()

    expect(snapshot.profile).toEqual({})
    expect(snapshot.permissions).toEqual([])
    expect(localStorage.getItem(key)).toBeNull()
  })

  it('clears incompatible auth schema without clearing business preferences or remembered account', () => {
    localStorage.setItem(AUTH_STORAGE_KEYS.schemaVersion, '999')
    localStorage.setItem(AUTH_STORAGE_KEYS.token, 'future-token')
    localStorage.setItem(AUTH_STORAGE_KEYS.profile, JSON.stringify({ username: 'future' }))
    localStorage.setItem(AUTH_STORAGE_KEYS.rememberedAccount, 'doctor')
    localStorage.setItem('mrr:archive:preference', 'keep-me')

    const snapshot = readAuthStorage()

    expect(snapshot.token).toBe('')
    expect(snapshot.profile).toEqual({})
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.token)).toBeNull()
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.schemaVersion)).toBe(AUTH_STORAGE_SCHEMA_VERSION)
    expect(readRememberedAccount()).toBe('doctor')
    expect(localStorage.getItem('mrr:archive:preference')).toBe('keep-me')
  })

  it('clears current and legacy auth keys while preserving remembered account and unrelated data', () => {
    localStorage.setItem(AUTH_STORAGE_KEYS.token, 'token')
    localStorage.setItem(AUTH_STORAGE_KEYS.profile, '{}')
    localStorage.setItem('token', 'legacy-token')
    writeRememberedAccount('doctor')
    localStorage.setItem('mrr:archive:preference', 'keep-me')

    clearAuthSessionStorage()

    expect(localStorage.getItem(AUTH_STORAGE_KEYS.token)).toBeNull()
    expect(localStorage.getItem(AUTH_STORAGE_KEYS.profile)).toBeNull()
    expect(localStorage.getItem('token')).toBeNull()
    expect(readRememberedAccount()).toBe('doctor')
    expect(localStorage.getItem('mrr:archive:preference')).toBe('keep-me')
  })

  it('removes remembered account only when the user disables the option', () => {
    writeRememberedAccount(' doctor ')
    expect(readRememberedAccount()).toBe('doctor')

    writeRememberedAccount('')
    expect(readRememberedAccount()).toBe('')
  })

  it('clears all archive case state without touching unrelated keys', () => {
    const selection = 'MRR-ADMIN:archive-selection:'
    localStorage.setItem(`${selection}synthetic-a`, '["1"]')
    localStorage.setItem(`${selection}synthetic-b`, '["2"]')
    localStorage.setItem('MRR-ADMIN:archive-image-versions', '{"synthetic-a":1}')
    localStorage.setItem('MRR-ADMIN:archive-search-history:v1', '["synthetic"]')
    localStorage.setItem('mrr:archive:preference', 'keep')

    clearAuthSessionStorage()

    expect(localStorage.getItem(`${selection}synthetic-a`)).toBeNull()
    expect(localStorage.getItem(`${selection}synthetic-b`)).toBeNull()
    expect(localStorage.getItem('MRR-ADMIN:archive-image-versions')).toBeNull()
    expect(localStorage.getItem('MRR-ADMIN:archive-search-history:v1')).toBeNull()
    expect(localStorage.getItem('mrr:archive:preference')).toBe('keep')
  })

  it('still clears fixed sensitive keys when storage cannot enumerate', () => {
    const removed: string[] = []
    const storage = {
      get length(): number { throw new Error('blocked') },
      getItem: () => null,
      setItem: () => {},
      removeItem: (key: string) => { removed.push(key) },
      key: () => null,
      clear: () => {},
    } satisfies Storage

    expect(() => clearAuthSessionStorage(storage)).not.toThrow()
    expect(removed).toContain('MRR-ADMIN:archive-image-versions')
    expect(removed).toContain('MRR-ADMIN:archive-search-history:v1')
  })

  it('does not block logout when removing a storage key fails', () => {
    const removeItem = vi.fn(() => { throw new Error('blocked') })
    const storage = { length: 1, getItem: () => null, setItem: () => {}, removeItem, key: () => 'MRR-ADMIN:archive-selection:synthetic', clear: () => {} } satisfies Storage

    expect(() => clearAuthSessionStorage(storage)).not.toThrow()
    expect(removeItem).toHaveBeenCalledWith('MRR-ADMIN:archive-image-versions')
  })

  it('continues cleaning other selected cases if one deletion fails', () => {
    const selection = 'MRR-ADMIN:archive-selection:'
    const keys = [`${selection}synthetic-a`, `${selection}synthetic-b`]
    const removed: string[] = []
    const storage = {
      length: keys.length,
      getItem: () => null,
      setItem: () => {},
      removeItem: (key: string) => {
        if (key === keys[0]) { throw new Error('blocked') }
        removed.push(key)
      },
      key: (index: number) => keys[index] ?? null,
      clear: () => {},
    } satisfies Storage

    expect(() => clearAuthSessionStorage(storage)).not.toThrow()
    expect(removed).toContain(keys[1])
  })
})
