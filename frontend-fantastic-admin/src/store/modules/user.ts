import type { LoginResponse } from '@/api/types'
import type { AuthProfile } from '@/utils/auth-storage'
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import apiUser from '@/api/modules/user'
import { clearListFilterCache } from '@/composables/useListFilterCache'
import router from '@/router'
import { clearArchiveCaseLocalState } from '@/utils/archive-local-state'
import {
  AUTH_STORAGE_KEYS,
  clearAuthSessionStorage,
  readAuthStorage,
  writeAuthProfile,
  writeAuthSession,
  writeDemoLoggedOut,
} from '@/utils/auth-storage'
import { checkSessionPermission } from '@/utils/permission'
import { getRequestErrorStatus } from '@/utils/request-error-message'
import { useMenuStore } from './menu'
import { useRouteStore } from './route'
import { useSettingsStore } from './settings'
import { useTabbarStore } from './tabbar'

export type AuthSessionStatus = 'anonymous' | 'candidate' | 'verifying' | 'verified' | 'unavailable'

const isDemoMode = import.meta.env.VITE_APP_DEMO_MODE

export const useUserStore = defineStore('user', () => {
  const settingsStore = useSettingsStore()
  const routeStore = useRouteStore()
  const menuStore = useMenuStore()
  const tabbarStore = useTabbarStore()
  const initialSession = readAuthStorage()

  const account = ref(initialSession.account)
  const token = ref(initialSession.token)
  const avatar = ref(initialSession.avatar)
  const permissions = ref<string[]>(initialSession.permissions)
  const profile = ref<AuthProfile>(initialSession.profile)
  const sessionStatus = ref<AuthSessionStatus>(initialSession.token ? 'candidate' : 'anonymous')

  const sessionEpoch = ref(0)
  let sessionGeneration = 0
  let profileGeneration = 0
  // Storage events arrive asynchronously; check ownership before applying a response.
  // A session that could not persist its token keeps the existing in-memory behavior.
  let sharedTokenTracked = Boolean(initialSession.token)

  function sharedSessionIsCurrent() {
    try {
      const stored = window.localStorage.getItem(AUTH_STORAGE_KEYS.token)
      return stored === token.value || (!sharedTokenTracked && stored === null)
    }
    catch { return true }
  }

  const isLogin = computed(() => Boolean(token.value))
  const isSessionVerified = computed(() => isLogin.value && sessionStatus.value === 'verified')
  const mustChangePassword = computed(() => isSessionVerified.value && Boolean(profile.value.mustChangePassword))

  function persistProfile(nextProfile: AuthProfile) {
    if (['record:read', 'search:read'].some(key =>
      checkSessionPermission(profile.value.roleCode, permissions.value, key)
      && !checkSessionPermission(nextProfile.roleCode, nextProfile.permissions, key))) {
      clearArchiveCaseLocalState()
    }
    profile.value = nextProfile
    permissions.value = Array.isArray(nextProfile.permissions) ? nextProfile.permissions : []
    account.value = nextProfile.displayName || nextProfile.username || account.value || ''
    avatar.value = typeof nextProfile.avatar === 'string' ? nextProfile.avatar : avatar.value
    writeAuthProfile(nextProfile, account.value, permissions.value)
  }

  function setSession(session: { token: string, user: AuthProfile }) {
    const nextToken = session.token?.trim() || ''
    if (!nextToken) {
      clearSession()
      return
    }
    clearArchiveCaseLocalState()
    sessionGeneration++
    profileGeneration++
    clearListFilterCache()
    sessionEpoch.value++
    sessionStatus.value = 'candidate'
    const user = session.user || {}
    token.value = nextToken
    avatar.value = typeof user.avatar === 'string' ? user.avatar : ''
    account.value = user.displayName || user.username || ''
    profile.value = user
    permissions.value = Array.isArray(user.permissions) ? user.permissions : []
    sessionStatus.value = 'verified'
    if (isDemoMode) {
      // 任何显式写入的会话（含登录表单直调 setSession 的路径）都视为重新登录，
      // 解除「已退出登录」标记。守卫的自动注入发生在标记检查之后，不会走到这里。
      writeDemoLoggedOut(false)
    }
    writeAuthSession({
      token: token.value,
      account: account.value,
      avatar: avatar.value,
      profile: profile.value,
      permissions: permissions.value,
    })
    try { sharedTokenTracked = window.localStorage.getItem(AUTH_STORAGE_KEYS.token) === nextToken }
    catch { sharedTokenTracked = false }
  }

  async function login(data: { account: string, password: string }) {
    const generation = ++sessionGeneration
    const res = await apiUser.login(data)
    if (generation !== sessionGeneration || !sharedSessionIsCurrent()) { throw new Error('登录请求已失效') }
    const payload: LoginResponse = res.data || {}
    const loginData: LoginResponse = payload.data || payload
    const returnedUser: AuthProfile = { ...(loginData.user || loginData.profile || payload.user) }
    const user = returnedUser.displayName || returnedUser.username
      ? returnedUser
      : { ...returnedUser, username: data.account }
    setSession({ token: loginData.token || loginData.accessToken || loginData.jwt || '', user })
    return loginData.nextAction || (user.mustChangePassword ? 'CHANGE_PASSWORD' : 'NONE')
  }

  async function logout(redirect = router.currentRoute.value.fullPath) {
    // 退出后不将原账号的查询、片段或旧身份证深链带入登录页。
    const path = redirect.split(/[?#]/, 1)[0]
    const redirectTarget = /^\/idcard(?:\/|$)/i.test(path) ? '/idcard' : path
    const originalToken = token.value
    clearSession()
    const revocation = !isDemoMode && originalToken
      ? apiUser.logout(originalToken).catch(() => {})
      : Promise.resolve()
    if (isDemoMode) {
      // 演示模式的守卫会给匿名访客自动注入 Dev User 会话；不打标记的话
      // 「退出登录」跳到 /login 的瞬间就会被重新登录，永远退不出去。
      writeDemoLoggedOut(true)
    }
    await router.push({
      name: 'login',
      query: {
        ...(redirectTarget !== settingsStore.settings.home.fullPath && router.currentRoute.value.name !== 'login' && { redirect: redirectTarget }),
      },
    }).catch(() => {})
    await revocation
  }

  async function requestLogout() {
    clearSession()
    if (isDemoMode) {
      writeDemoLoggedOut(true)
    }
    await router.push({ name: 'login' }).catch(() => {})
  }

  /** Another tab owns the shared storage now; never delete its replacement token. */
  async function invalidateExternalSession(storedToken: string) {
    if (!token.value || storedToken === token.value) { return }
    clearSession({ preserveStorage: true })
    if (isDemoMode) { writeDemoLoggedOut(true) }
    await router.push({ name: 'login' }).catch(() => {})
  }

  function clearSession(options?: { preserveStorage?: boolean }) {
    clearListFilterCache()
    sessionEpoch.value++
    sessionGeneration++
    profileGeneration++
    // storage 事件可能晚于退出操作，先确认共享令牌仍属于本页。
    if (!options?.preserveStorage && sharedSessionIsCurrent()) { clearAuthSessionStorage() }
    sharedTokenTracked = false
    token.value = ''
    account.value = ''
    avatar.value = ''
    permissions.value = []
    profile.value = {}
    sessionStatus.value = 'anonymous'
    settingsStore.updateSettings({}, true)
    tabbarStore.clean()
    routeStore.removeRoutes()
    menuStore.setActived(0)
  }

  async function refreshProfile(forOutput = false) {
    if (forOutput && !isSessionVerified.value) { return false }
    const generation = sessionGeneration
    const request = ++profileGeneration
    const originalToken = token.value
    if (!originalToken) { return false }
    const isCurrent = () => generation === sessionGeneration && request === profileGeneration && originalToken === token.value && sharedSessionIsCurrent()
    const res = await apiUser.permission(originalToken).catch((error) => {
      if (!isCurrent()) { return undefined }
      throw error
    })
    if (!res || !isCurrent()) { return false }
    const nextProfile: AuthProfile = (res.data || {}) as AuthProfile
    if (forOutput && (!isSessionVerified.value || !profile.value.id || nextProfile.id !== profile.value.id
      || !profile.value.username || nextProfile.username !== profile.value.username)) {
      return false
    }
    persistProfile(nextProfile)
    sessionStatus.value = 'verified'
    return !forOutput || (!mustChangePassword.value && (!nextProfile.status || nextProfile.status.toLowerCase() === 'active'))
  }

  async function verifySession() {
    if (!token.value) {
      sessionStatus.value = 'anonymous'
      return false
    }
    if (sessionStatus.value === 'verified') {
      return true
    }

    const generation = sessionGeneration
    sessionStatus.value = 'verifying'
    try {
      return await refreshProfile()
    }
    catch (error: unknown) {
      if (generation !== sessionGeneration) { return false }
      if (!token.value || getRequestErrorStatus(error) === 401) {
        sessionStatus.value = 'anonymous'
      }
      else {
        sessionStatus.value = 'unavailable'
      }
      throw error
    }
  }

  async function getPermissions() {
    await refreshProfile()
  }

  function markSessionVerified() {
    if (token.value) {
      sessionStatus.value = 'verified'
    }
  }

  function markPasswordChangeRequired() {
    if (!sharedSessionIsCurrent()) { return }
    const nextProfile = { ...profile.value, mustChangePassword: true }
    sessionStatus.value = isLogin.value ? 'verified' : 'anonymous'
    persistProfile(nextProfile)
  }

  async function editPassword(data: { password: string, newPassword: string }) {
    await apiUser.passwordEdit(data)
  }

  return {
    account,
    token,
    avatar,
    permissions,
    profile,
    sessionStatus,
    sessionEpoch,
    sharedSessionIsCurrent,
    isLogin,
    isSessionVerified,
    mustChangePassword,
    login,
    setSession,
    logout,
    requestLogout,
    invalidateExternalSession,
    clearSession,
    verifySession,
    getPermissions,
    refreshOutputPermissions: () => refreshProfile(true),
    markSessionVerified,
    markPasswordChangeRequired,
    editPassword,
  }
})
