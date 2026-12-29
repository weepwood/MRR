import type { Pinia } from 'pinia'
import type { Router } from 'vue-router'
import type { EffectiveSystemSettings } from './system-settings'
import { externalArchiveSession } from '@/api/modules/external-archive'
import { Z_INDEX } from '@/constants/z-index'
import { useUserStore } from '@/store/modules/user'
import { archiveAccessMode } from './archive-access-mode'
import {
  ARCHIVE_WATERMARK_BACKGROUND_SIZE,
  createArchiveWatermarkDataUrl,
  formatArchiveWatermarkTime,
  resolveArchiveWatermarkUserId,
} from './archive-watermark'
import {
  createDefaultSystemSettings,
  loadEffectiveSystemSettings,
  readLocalSystemSettings,
  SYSTEM_SETTINGS_STORAGE_KEY,
  SYSTEM_SETTINGS_UPDATED_EVENT,
} from './system-settings'

const WATERMARK_REFRESH_INTERVAL = 60_000
const WATERMARK_Z_INDEX = String(Z_INDEX.watermark)

function isArchiveRoute(path: string): boolean {
  return path === '/archive' || path.startsWith('/archive/')
}

function routeUserId(router: Router): string {
  const value = router.currentRoute.value.query.userid
  const text = Array.isArray(value) ? value[0] : value
  return String(text ?? '').trim()
}

export function installArchiveWatermark(router: Router, pinia: Pinia): void {
  const userStore = useUserStore(pinia)
  let watermarkElement: HTMLDivElement | null = null
  let refreshTimer: number | null = null
  let syncVersion = 0
  let currentOpacity = 14
  let pageRefresh: number | undefined
  let sessionEpoch = userStore.sessionEpoch
  let previousMode = archiveAccessMode.value

  function cancelPageRefresh() {
    window.clearTimeout(pageRefresh)
    pageRefresh = undefined
  }

  function stopRefreshTimer() {
    if (refreshTimer !== null) {
      window.clearInterval(refreshTimer)
      refreshTimer = null
    }
  }

  function removeWatermark() {
    stopRefreshTimer()
    watermarkElement?.remove()
    watermarkElement = null
  }

  function ensureWatermarkElement(): HTMLDivElement {
    if (watermarkElement) {
      return watermarkElement
    }

    watermarkElement = document.createElement('div')
    watermarkElement.setAttribute('aria-hidden', 'true')
    watermarkElement.dataset.archiveWatermark = 'true'
    Object.assign(watermarkElement.style, {
      position: 'fixed',
      top: '0',
      right: '0',
      bottom: '0',
      left: '0',
      zIndex: WATERMARK_Z_INDEX,
      pointerEvents: 'none',
      backgroundRepeat: 'repeat',
      backgroundPosition: '0 0',
      backgroundSize: ARCHIVE_WATERMARK_BACKGROUND_SIZE,
    })
    document.body.appendChild(watermarkElement)
    return watermarkElement
  }

  function refreshWatermark() {
    if (!watermarkElement) {
      return
    }

    // A ticket belongs to the signed HIS operator, independent of URL fields and local accounts.
    const userId = archiveAccessMode.value === 'external-ticket'
      ? externalArchiveSession.value?.externalUserId?.trim() || '外部调阅'
      : routeUserId(router) || resolveArchiveWatermarkUserId(userStore.profile, userStore.account)
    const time = formatArchiveWatermarkTime(new Date())
    const darkMode = document.documentElement.classList.contains('dark')
    const dataUrl = createArchiveWatermarkDataUrl(userId, time, darkMode, currentOpacity)
    watermarkElement.style.backgroundImage = dataUrl ? `url("${dataUrl}")` : 'none'
  }

  function applyWatermarkSettings(path: string, settings: EffectiveSystemSettings) {
    if (!isArchiveRoute(path) || !settings.archiveWatermarkEnabled) {
      removeWatermark()
      return
    }

    currentOpacity = settings.archiveWatermarkOpacity
    ensureWatermarkElement()
    refreshWatermark()
    stopRefreshTimer()
    refreshTimer = window.setInterval(refreshWatermark, WATERMARK_REFRESH_INTERVAL)
  }

  async function syncWatermark(path: string) {
    const version = ++syncVersion
    if (!isArchiveRoute(path)) {
      removeWatermark()
      return
    }

    // HIS 身份只来自票据。外调不读取内部账号的系统设置，也不继承本机关闭水印的偏好。
    if (archiveAccessMode.value === 'external-ticket') {
      applyWatermarkSettings(path, createDefaultSystemSettings())
      return
    }
    const { settings } = await loadEffectiveSystemSettings()
    if (version !== syncVersion || !isArchiveRoute(router.currentRoute.value.path)) {
      return
    }
    applyWatermarkSettings(path, settings)
  }

  router.afterEach((to, from, failure) => {
    if (failure) { return }
    // 仅合并同一内部病案的页码变化。不延后首次显示、切换身份或病案的同步。
    const internal = previousMode === 'internal' && archiveAccessMode.value === 'internal'
    previousMode = archiveAccessMode.value
    if (internal && to.path === '/archive' && from.path === to.path && to.hash === from.hash
      && sessionEpoch === userStore.sessionEpoch
      && watermarkElement?.isConnected && to.query.page !== from.query.page) {
      const keys = new Set([...Object.keys(to.query), ...Object.keys(from.query)])
      keys.delete('page')
      if ([...keys].every(key => to.query[key] === from.query[key])) {
        // 固定窗口，持续翻页也会同步。最后一页不必再触发一次导航。
        pageRefresh ??= window.setTimeout(() => {
          pageRefresh = undefined
          void syncWatermark(router.currentRoute.value.path)
        }, 1000)
        return
      }
    }
    cancelPageRefresh()
    sessionEpoch = userStore.sessionEpoch
    void syncWatermark(to.path)
  })

  window.addEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, (event) => {
    if (archiveAccessMode.value === 'external-ticket') { return }
    const settings = (event as CustomEvent<EffectiveSystemSettings>).detail
    if (settings) {
      applyWatermarkSettings(router.currentRoute.value.path, settings)
    }
  })

  window.addEventListener('storage', (event) => {
    if (archiveAccessMode.value === 'external-ticket' || event.key !== SYSTEM_SETTINGS_STORAGE_KEY) {
      return
    }
    const settings = readLocalSystemSettings()
    if (settings) {
      applyWatermarkSettings(router.currentRoute.value.path, settings)
    }
  })

  void syncWatermark(router.currentRoute.value.path)
}
