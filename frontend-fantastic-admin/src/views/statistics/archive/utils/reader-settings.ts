import type { ToolbarPreferences } from './floating-toolbar'
import type { ToolbarItemId } from './toolbar-registry'
import { ref } from 'vue'
import { normalizeToolbarPreferences, TOOLBAR_POSITION_KEY } from './floating-toolbar'
import { normalizeToolbarItems } from './toolbar-registry'

export type ReadingSettingsTab = 'display' | 'image' | 'toolbar' | 'feedback' | 'shortcuts'
export const TOOLBAR_ITEMS_KEY = 'MRR-ADMIN:archive-viewer-toolbar-items'
export const FULLSCREEN_MODE_KEY = 'MRR-ADMIN:archive-fullscreen-auto-long'
const TAB_KEY = 'MRR-ADMIN:archive-reading-settings-tab'
export const READER_PREFERENCES_CHANGED = 'mrr-reader-preferences-changed'
const tabs: ReadingSettingsTab[] = ['display', 'image', 'toolbar', 'feedback', 'shortcuts']
export const readingSettingsOpen = ref(false)
export const readingSettingsTab = ref<ReadingSettingsTab>('display')

export function openReadingSettings(tab?: ReadingSettingsTab) {
  if (!tab) {
    try {
      const saved = localStorage.getItem(TAB_KEY) as ReadingSettingsTab
      tab = tabs.includes(saved) ? saved : 'display'
    }
    catch { tab = 'display' }
  }
  readingSettingsTab.value = tab
  readingSettingsOpen.value = true
}
export function saveReadingSettingsTab(tab: ReadingSettingsTab) {
  readingSettingsTab.value = tab
  try { localStorage.setItem(TAB_KEY, tab) }
  catch { /* storage unavailable */ }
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
