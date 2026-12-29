import type { InjectionKey } from 'vue'
import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { computed, inject, onBeforeUnmount, onMounted, provide, ref } from 'vue'
import { INLINE_TOOLBAR_POSITION_KEY, normalizeToolbarPreferences, TOOLBAR_POSITION_KEY } from './floating-toolbar'
import { preferenceKey } from './preference-key'
import { canUseReaderTool } from './reader-access'
import { normalizeToolbarItems } from './toolbar-registry'

export type ReadingSettingsTab = 'display' | 'image' | 'toolbar' | 'workflow' | 'feedback' | 'shortcuts'
export const TOOLBAR_ITEMS_KEY = 'MRR-ADMIN:archive-viewer-toolbar-items'
export const TOOLBAR_AUTO_HIDE_KEY = 'MRR-ADMIN:archive-toolbar-auto-hide'
export const TOOLBAR_APPEARANCE_KEY = 'MRR-ADMIN:archive-toolbar-appearance'
export interface ToolbarAppearance {
  glass: boolean
  opacity: number
  blur: number
}
export const DEFAULT_TOOLBAR_APPEARANCE: Readonly<ToolbarAppearance> = { glass: true, opacity: 82, blur: 14 }
export function normalizeToolbarAppearance(value: unknown): ToolbarAppearance {
  const source = value && typeof value === 'object' ? value as Partial<ToolbarAppearance> : {}
  const bounded = (value: unknown, min: number, max: number, fallback: number) =>
    typeof value === 'number' && Number.isFinite(value) ? Math.round(Math.min(max, Math.max(min, value))) : fallback
  return {
    glass: typeof source.glass === 'boolean' ? source.glass : DEFAULT_TOOLBAR_APPEARANCE.glass,
    opacity: bounded(source.opacity, 70, 100, DEFAULT_TOOLBAR_APPEARANCE.opacity),
    blur: bounded(source.blur, 0, 24, DEFAULT_TOOLBAR_APPEARANCE.blur),
  }
}
export const FULLSCREEN_MODE_KEY = 'MRR-ADMIN:archive-fullscreen-auto-long'
export const READER_PREFERENCES_CHANGED = 'mrr-reader-preferences-changed'
export const readingSettingsOpen = ref(false)

export function openReadingSettings() {
  readingSettingsOpen.value = true
}
function read(key: string): unknown {
  try { return JSON.parse(localStorage.getItem(preferenceKey(key)) || 'null') }
  catch { return null }
}
export function readReaderPreferences() {
  return {
    autoHide: read(TOOLBAR_AUTO_HIDE_KEY) !== false,
    autoLong: read(FULLSCREEN_MODE_KEY) === true,
    appearance: normalizeToolbarAppearance(read(TOOLBAR_APPEARANCE_KEY)),
    toolbar: normalizeToolbarPreferences(read(TOOLBAR_POSITION_KEY)),
    inlineToolbar: normalizeToolbarPreferences(read(INLINE_TOOLBAR_POSITION_KEY)),
    items: normalizeToolbarItems(read(TOOLBAR_ITEMS_KEY)).filter(canUseReaderTool),
  }
}
export function writeReaderPreferences(patch: Partial<ReturnType<typeof readReaderPreferences>>) {
  try {
    if (patch.autoHide !== undefined) {
      localStorage.setItem(preferenceKey(TOOLBAR_AUTO_HIDE_KEY), String(patch.autoHide))
      // 从自动隐藏切回常显时，清除旧的手动收起状态，保留两套位置。
      if (!patch.autoHide) {
        const { toolbar, inlineToolbar } = readReaderPreferences()
        if (toolbar.collapsed) { localStorage.setItem(preferenceKey(TOOLBAR_POSITION_KEY), JSON.stringify({ ...toolbar, collapsed: false })) }
        if (inlineToolbar.collapsed) { localStorage.setItem(preferenceKey(INLINE_TOOLBAR_POSITION_KEY), JSON.stringify({ ...inlineToolbar, collapsed: false })) }
      }
    }
    if (patch.appearance) { localStorage.setItem(preferenceKey(TOOLBAR_APPEARANCE_KEY), JSON.stringify(normalizeToolbarAppearance(patch.appearance))) }
    if (patch.autoLong !== undefined) { localStorage.setItem(preferenceKey(FULLSCREEN_MODE_KEY), String(patch.autoLong)) }
    if (patch.toolbar) { localStorage.setItem(preferenceKey(TOOLBAR_POSITION_KEY), JSON.stringify(patch.toolbar)) }
    if (patch.inlineToolbar) { localStorage.setItem(preferenceKey(INLINE_TOOLBAR_POSITION_KEY), JSON.stringify(patch.inlineToolbar)) }
    if (patch.items) { localStorage.setItem(preferenceKey(TOOLBAR_ITEMS_KEY), JSON.stringify(normalizeToolbarItems(patch.items).filter(canUseReaderTool))) }
  }
  catch { /* live event still carries the preference */ }
  window.dispatchEvent(new CustomEvent(READER_PREFERENCES_CHANGED, { detail: patch }))
}

type BehaviorDefaults = Pick<EffectiveSystemSettings, 'archiveToolbarAutoHide' | 'archiveFullscreenAutoLong'>
const behaviorKey: InjectionKey<ReturnType<typeof provideReaderBehavior>> = Symbol('readerBehavior')

function localBoolean(key: string) {
  const value = read(key)
  return typeof value === 'boolean' ? value : undefined
}

/** 阅读器挂载时读取一次，翻页和图像缩放时不访问本地存储。 */
export function provideReaderBehavior(settings: BehaviorDefaults) {
  const hideOverride = ref(localBoolean(TOOLBAR_AUTO_HIDE_KEY))
  const longOverride = ref(localBoolean(FULLSCREEN_MODE_KEY))
  const behavior = {
    hideOverride,
    longOverride,
    autoHide: computed(() => hideOverride.value ?? settings.archiveToolbarAutoHide),
    autoLong: computed(() => longOverride.value ?? settings.archiveFullscreenAutoLong),
    follow(key: 'autoHide' | 'autoLong') {
      const hide = key === 'autoHide'
      const override = hide ? hideOverride : longOverride
      override.value = undefined
      try { localStorage.removeItem(preferenceKey(hide ? TOOLBAR_AUTO_HIDE_KEY : FULLSCREEN_MODE_KEY)) }
      catch { /* 仅本次跟随 */ }
    },
  }
  function sync(event: Event) {
    const patch = (event as CustomEvent<Partial<ReturnType<typeof readReaderPreferences>>>).detail
    if (patch.autoHide !== undefined) { hideOverride.value = patch.autoHide }
    if (patch.autoLong !== undefined) { longOverride.value = patch.autoLong }
  }
  function storage(event: StorageEvent) {
    if (event.key === null || event.key === preferenceKey(TOOLBAR_AUTO_HIDE_KEY)) { hideOverride.value = localBoolean(TOOLBAR_AUTO_HIDE_KEY) }
    if (event.key === null || event.key === preferenceKey(FULLSCREEN_MODE_KEY)) { longOverride.value = localBoolean(FULLSCREEN_MODE_KEY) }
  }
  onMounted(() => {
    window.addEventListener(READER_PREFERENCES_CHANGED, sync)
    window.addEventListener('storage', storage)
  })
  onBeforeUnmount(() => {
    window.removeEventListener(READER_PREFERENCES_CHANGED, sync)
    window.removeEventListener('storage', storage)
  })
  provide(behaviorKey, behavior)
  return behavior
}

export function useReaderBehavior() {
  return inject(behaviorKey, null) ?? provideReaderBehavior({ archiveToolbarAutoHide: true, archiveFullscreenAutoLong: false })
}

/** Teleported menus receive their own style variables; no global theme mutation. */
export function useToolbarAppearance() {
  const appearance = ref(readReaderPreferences().appearance)
  function sync(event: Event) {
    const patch = (event as CustomEvent<{ appearance?: ToolbarAppearance }>).detail
    if (patch?.appearance) { appearance.value = normalizeToolbarAppearance(patch.appearance) }
  }
  function storage(event: StorageEvent) {
    if (event.key === preferenceKey(TOOLBAR_APPEARANCE_KEY) || event.key === null) { appearance.value = readReaderPreferences().appearance }
  }
  onMounted(() => {
    window.addEventListener(READER_PREFERENCES_CHANGED, sync)
    window.addEventListener('storage', storage)
  })
  onBeforeUnmount(() => {
    window.removeEventListener(READER_PREFERENCES_CHANGED, sync)
    window.removeEventListener('storage', storage)
  })
  const surfaceStyle = computed(() => ({
    '--reader-surface-alpha': appearance.value.glass ? String(appearance.value.opacity / 100) : '1',
    '--reader-surface-filter': appearance.value.glass && appearance.value.blur > 0 ? `blur(${appearance.value.blur}px)` : 'none',
  }))
  return { surfaceStyle }
}
