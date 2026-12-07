import type { ToolbarPreferences } from './floating-toolbar'
import type { ToolbarItemId } from './toolbar-registry'
import { ref } from 'vue'
import { normalizeToolbarPreferences, TOOLBAR_POSITION_KEY } from './floating-toolbar'
import { normalizeToolbarItems } from './toolbar-registry'

export type ReadingSettingsTab = 'display' | 'image' | 'toolbar' | 'feedback' | 'shortcuts'
export const TOOLBAR_ITEMS_KEY = 'MRR-ADMIN:archive-viewer-toolbar-items'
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
    autoLong: read(FULLSCREEN_MODE_KEY) === true,
    toolbar: normalizeToolbarPreferences(read(TOOLBAR_POSITION_KEY)),
    items: normalizeToolbarItems(read(TOOLBAR_ITEMS_KEY)),
  }
}
export function writeReaderPreferences(patch: { autoLong?: boolean, toolbar?: ToolbarPreferences, items?: ToolbarItemId[] }) {
  try {
    if (patch.autoLong !== undefined) { localStorage.setItem(FULLSCREEN_MODE_KEY, String(patch.autoLong)) }
    if (patch.toolbar) { localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify(patch.toolbar)) }
    if (patch.items) { localStorage.setItem(TOOLBAR_ITEMS_KEY, JSON.stringify(normalizeToolbarItems(patch.items))) }
  }
  catch { /* live event still carries the preference */ }
  window.dispatchEvent(new CustomEvent(READER_PREFERENCES_CHANGED, { detail: patch }))
}
