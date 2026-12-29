import type { Router, RouteRecordRaw } from 'vue-router'
import { isNavigationFailure, NavigationFailureType } from 'vue-router'
import { canUseArchiveLegacyRoute, getRuntimeDeveloperModeStatus } from '@/api/modules/developer-mode'
import {
  clearExternalArchiveSession,
  getExternalArchiveContext,
  setExternalArchiveSession,
} from '@/api/modules/external-archive'
import { beginArchiveEntry, firstQueryValue, isExternalTicketArchiveRoute, setArchiveAccessMode } from '@/utils/archive-access-mode'
import { chooseArchiveCase } from '@/utils/archive-case-selection'
import { readDemoLoggedOut } from '@/utils/auth-storage'
import { getRequestErrorStatus } from '@/utils/request-error-message'
import setupProgress from './progress'
import { asyncRoutes } from './routes'
import '@/assets/styles/nprogress.css'
import '@/assets/styles/archive-legacy-mode.css'

const isDemoMode = import.meta.env.VITE_APP_DEMO_MODE
const PASSWORD_CHANGE_ROUTE_NAME = 'passwordChangeRequired'
const EXTERNAL_TICKET_ACCESS_MODE = 'external-ticket'
const EXTERNAL_CONTEXT_TIMEOUT = 5_000

export function setupRoutes(router: Router) {
  let navigation: AbortController | undefined
  // 重复导航会取消挂起的跳转，但 Vue Router 不再执行 beforeEach。
  router.afterEach((_to, _from, failure) => {
    if (isNavigationFailure(failure, NavigationFailureType.duplicated)) { navigation?.abort() }
  })
  router.beforeEach(async (to) => {
    navigation = beginArchiveEntry()
    const { signal } = navigation
    if (to.name === 'publicStatus' || to.name === 'externalArchive') {
      clearExternalArchiveSession()
      setArchiveAccessMode('internal')
      return true
    }

    if (isExternalTicketArchiveRoute(to.name, to.query)) {
      const bah = firstQueryValue(to.query.bah)
      const sjh = firstQueryValue(to.query.sjh)
      try {
        const response = await getExternalArchiveContext({ timeout: EXTERNAL_CONTEXT_TIMEOUT, signal })
        if (signal.aborted) { return false }
        const session = response.data
        if (!session?.cases?.length || !Number.isFinite(session.expiresIn) || session.expiresIn <= 0) {
          throw new Error('外部系统未授权任何可访问的影像病案')
        }
        if (!chooseArchiveCase(session.cases, bah, sjh, true)) {
          throw new Error('未能确认指定的住院记录')
        }
        setExternalArchiveSession(session)
        setArchiveAccessMode(EXTERNAL_TICKET_ACCESS_MODE)
        return true
      }
      catch {
        if (signal.aborted) { return false }
        clearExternalArchiveSession()
        setArchiveAccessMode('internal')
        return {
          name: 'externalArchive',
          replace: true,
          query: {
            ...(bah ? { bah } : {}),
            ...(sjh ? { sjh } : {}),
          },
        }
      }
    }

    clearExternalArchiveSession()
    if (to.name !== 'archive') {
      setArchiveAccessMode('internal')
    }

    const settingsStore = useSettingsStore()
    const userStore = useUserStore()
    const routeStore = useRouteStore()
    const menuStore = useMenuStore()
    // 嵌入页在登录后才动态注册，匿名访问时不能依赖路由名识别。
    const isArchive = /^\/archive(?:\/embed)?\/?$/i.test(to.path)
    const loginTarget = to.name === 'scanImg' || to.name === 'idcardSearch'
      ? '/idcard'
      : isArchive ? to.path : to.fullPath
    const loginRedirect = (reason?: string) => ({
      name: 'login',
      replace: true,
      query: {
        ...(loginTarget !== settingsStore.settings.home.fullPath ? { redirect: loginTarget } : {}),
        ...(reason ? { session: reason } : {}),
      },
    })

    if (userStore.isLogin && !userStore.isSessionVerified) {
      if (isDemoMode) {
        userStore.markSessionVerified()
      }
      else if (userStore.sessionStatus === 'unavailable' && to.name === 'login') {
        setArchiveAccessMode('internal')
        return true
      }
      else {
        try {
          await userStore.verifySession()
          if (signal.aborted) { return false }
        }
        catch (error) {
          if (signal.aborted) { return false }
          setArchiveAccessMode('internal')
          if (!userStore.isLogin || getRequestErrorStatus(error) === 401) {
            return loginRedirect('expired')
          }
          console.error('[Router Guard] Session verification unavailable:', getRequestErrorStatus(error) ?? 'network')
          if (to.name === 'login') {
            return true
          }
          return loginRedirect('unavailable')
        }
      }
    }

    if (to.name === PASSWORD_CHANGE_ROUTE_NAME) {
      setArchiveAccessMode('internal')
      if (!userStore.isSessionVerified) {
        return loginRedirect()
      }
      if (!userStore.mustChangePassword) {
        return { path: settingsStore.settings.home.fullPath, replace: true }
      }
      return true
    }

    if (userStore.isSessionVerified && userStore.mustChangePassword) {
      setArchiveAccessMode('internal')
      return { name: PASSWORD_CHANGE_ROUTE_NAME, replace: true }
    }

    if (userStore.isSessionVerified) {
      setArchiveAccessMode('internal')
      if (routeStore.isGenerate) {
        if (settingsStore.settings.menu.mode !== 'single') {
          menuStore.setActived(to.path)
        }
        if (to.name === 'login') {
          return { path: settingsStore.settings.home.fullPath, replace: true }
        }
        if (!settingsStore.settings.home.enable && to.fullPath === settingsStore.settings.home.fullPath) {
          if (menuStore.sidebarMenus.length > 0) {
            return { path: menuStore.sidebarMenusFirstDeepestPath, replace: true }
          }
        }
      }
      else {
        try {
          routeStore.generateRoutesAtFront(asyncRoutes)

          const removeRoutes: (() => void)[] = []
          routeStore.routes.forEach((route) => {
            if (!/^(?:https?:|mailto:|tel:)/.test(route.path)) {
              const childRoute = { ...route } as RouteRecordRaw
              if (childRoute.path.startsWith('/')) {
                childRoute.path = childRoute.path.slice(1)
              }
              removeRoutes.push(router.addRoute('layout', childRoute))
            }
          })
          routeStore.setCurrentRemoveRoutes(removeRoutes)
          return { path: to.path, query: to.query, hash: to.hash, replace: true }
        }
        catch {
          console.error('[Router Guard] Failed to generate routes')
          void userStore.logout()
          return loginRedirect()
        }
      }
    }
    else if (isDemoMode) {
      setArchiveAccessMode('internal')
      // 访客显式退出过登录：不再自动注入演示会话，让登录页可以驻留
      // （详见 auth-storage 的 DEMO_LOGGED_OUT_KEY 注释）。
      if (readDemoLoggedOut()) {
        if (to.name === 'login') {
          return true
        }
        return loginRedirect()
      }
      userStore.setSession({
        token: 'dev-token',
        user: {
          username: 'dev',
          displayName: 'Dev User',
          roleCode: 'ADMIN',
          roleName: 'Administrator',
          status: 'active',
          mustChangePassword: false,
          passwordVersion: 1,
          permissions: [],
        },
      })
      return { path: to.path, query: to.query, hash: to.hash, replace: true }
    }
    else {
      const developerModeStatus = await getRuntimeDeveloperModeStatus()
      if (signal.aborted) { return false }
      if (canUseArchiveLegacyRoute(to.name, developerModeStatus)) {
        setArchiveAccessMode('archive-legacy')
        return true
      }

      setArchiveAccessMode('internal')
      if (to.name === 'login') {
        return true
      }
      return loginRedirect()
    }
  })
}

function setupRedirectAuthChildrenRoute(router: Router) {
  router.beforeEach((to) => {
    const { auth } = useAuth()
    const currentRoute = router.getRoutes().find(route => route.path === (to.matched.at(-1)?.path ?? ''))
    if (!currentRoute?.redirect) {
      const findAuthRoute = currentRoute?.children?.find(route => route.meta?.menu !== false && auth(route.meta?.auth ?? ''))
      if (findAuthRoute) {
        return findAuthRoute
      }
    }
  })
}

function setupTitle(router: Router) {
  router.afterEach((to) => {
    const settingsStore = useSettingsStore()
    if (settingsStore.settings.app.routeBaseOn !== 'filesystem') {
      settingsStore.setTitle(to.matched?.at(-1)?.meta?.title ?? to.meta.title)
    }
    else {
      settingsStore.setTitle(to.meta.title)
    }
  })
}

function setupKeepAlive(router: Router) {
  router.afterEach(async (to, from) => {
    const keepAliveStore = useKeepAliveStore()
    if (to.fullPath !== from.fullPath && to.meta.cache) {
      const componentName = to.matched.at(-1)?.components?.default.name
      if (componentName) {
        let shouldClearCache = false
        if (typeof to.meta.cache === 'boolean') {
          shouldClearCache = !to.meta.cache
        }
        else if (typeof to.meta.cache === 'string') {
          shouldClearCache = to.meta.cache !== from.name
        }
        else if (Array.isArray(to.meta.cache)) {
          shouldClearCache = !to.meta.cache.includes(from.name as string)
        }
        if (to.meta.noCache) {
          if (typeof to.meta.noCache === 'string') {
            shouldClearCache = to.meta.noCache === from.name
          }
          else if (Array.isArray(to.meta.noCache)) {
            shouldClearCache = to.meta.noCache.includes(from.name as string)
          }
        }
        if (from.name === 'reload') {
          shouldClearCache = true
        }
        if (shouldClearCache) {
          keepAliveStore.remove(componentName)
          await nextTick()
        }
        keepAliveStore.add(componentName)
      }
      else {
        console.warn('[MRR] 该页面组件未设置组件名，会导致缓存失效，请检查')
      }
    }
  })
}

function setupOther(router: Router) {
  router.afterEach(() => {
    document.documentElement.scrollTop = 0
  })
}

export default function setupGuards(router: Router) {
  setupRoutes(router)
  setupRedirectAuthChildrenRoute(router)
  setupProgress(router)
  setupTitle(router)
  setupKeepAlive(router)
  setupOther(router)
}
