import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { INLINE_TOOLBAR_POSITION_KEY, normalizeToolbarPreferences, TOOLBAR_POSITION_KEY } from './floating-toolbar'
import { normalizeToolbarItems } from './toolbar-registry'

export type ReadingSettingsTab = 'display' | 'image' | 'toolbar' | 'feedback' | 'shortcuts'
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
  try { return JSON.parse(localStorage.getItem(key) || 'null') }
  catch { return null }
}
export function readReaderPreferences() {
  return {
    autoHide: read(TOOLBAR_AUTO_HIDE_KEY) !== false,
    autoLong: read(FULLSCREEN_MODE_KEY) === true,
    appearance: normalizeToolbarAppearance(read(TOOLBAR_APPEARANCE_KEY)),
    toolbar: normalizeToolbarPreferences(read(TOOLBAR_POSITION_KEY)),
    inlineToolbar: normalizeToolbarPreferences(read(INLINE_TOOLBAR_POSITION_KEY)),
    items: normalizeToolbarItems(read(TOOLBAR_ITEMS_KEY)),
  }
}
export function writeReaderPreferences(patch: Partial<ReturnType<typeof readReaderPreferences>>) {
  try {
    if (patch.autoHide !== undefined) {
      localStorage.setItem(TOOLBAR_AUTO_HIDE_KEY, String(patch.autoHide))
      // 从自动隐藏切回常显时，清除旧的手动收起状态，保留两套位置。
      if (!patch.autoHide) {
        const { toolbar, inlineToolbar } = readReaderPreferences()
        if (toolbar.collapsed) { localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify({ ...toolbar, collapsed: false })) }
        if (inlineToolbar.collapsed) { localStorage.setItem(INLINE_TOOLBAR_POSITION_KEY, JSON.stringify({ ...inlineToolbar, collapsed: false })) }
      }
    }
    if (patch.appearance) { localStorage.setItem(TOOLBAR_APPEARANCE_KEY, JSON.stringify(normalizeToolbarAppearance(patch.appearance))) }
    if (patch.autoLong !== undefined) { localStorage.setItem(FULLSCREEN_MODE_KEY, String(patch.autoLong)) }
    if (patch.toolbar) { localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify(patch.toolbar)) }
    if (patch.inlineToolbar) { localStorage.setItem(INLINE_TOOLBAR_POSITION_KEY, JSON.stringify(patch.inlineToolbar)) }
    if (patch.items) { localStorage.setItem(TOOLBAR_ITEMS_KEY, JSON.stringify(normalizeToolbarItems(patch.items))) }
  }
  catch { /* live event still carries the preference */ }
  window.dispatchEvent(new CustomEvent(READER_PREFERENCES_CHANGED, { detail: patch }))
}

/** Teleported menus receive their own style variables; no global theme mutation. */
export function useToolbarAppearance() {
  const appearance = ref(readReaderPreferences().appearance)
  function sync(event: Event) {
    const patch = (event as CustomEvent<{ appearance?: ToolbarAppearance }>).detail
    if (patch?.appearance) { appearance.value = normalizeToolbarAppearance(patch.appearance) }
  }
  function storage(event: StorageEvent) {
    if (event.key === TOOLBAR_APPEARANCE_KEY || event.key === null) { appearance.value = readReaderPreferences().appearance }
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
