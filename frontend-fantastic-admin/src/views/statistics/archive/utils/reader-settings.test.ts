import { afterEach, describe, expect, it, vi } from 'vitest'
import { TOOLBAR_POSITION_KEY } from './floating-toolbar'
import { FULLSCREEN_MODE_KEY, openReadingSettings, READER_PREFERENCES_CHANGED, readingSettingsOpen, readingSettingsTab, readReaderPreferences, saveReadingSettingsTab, TOOLBAR_ITEMS_KEY, writeReaderPreferences } from './reader-settings'
import { TOOLBAR_PRESETS } from './toolbar-registry'

afterEach(() => {
  localStorage.clear()
  readingSettingsOpen.value = false
  readingSettingsTab.value = 'display'
})

describe('reading settings preferences', () => {
  it('remembers a valid category and rejects an unknown stored category', () => {
    saveReadingSettingsTab('feedback')
    openReadingSettings()
    expect(readingSettingsOpen.value).toBe(true)
    expect(readingSettingsTab.value).toBe('feedback')
    localStorage.setItem('MRR-ADMIN:archive-reading-settings-tab', 'invalid')
    openReadingSettings()
    expect(readingSettingsTab.value).toBe('display')
  })
  it('reads existing fullscreen keys and migrates legacy coordinates', () => {
    localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify({ x: 0.4, y: 0.8 }))
    localStorage.setItem(TOOLBAR_ITEMS_KEY, JSON.stringify(['rotate', 'invalid', 'rotate']))
    localStorage.setItem(FULLSCREEN_MODE_KEY, 'true')
    expect(readReaderPreferences()).toEqual({
      autoLong: true,
      items: ['rotate'],
      toolbar: { position: { x: 0.4, y: 0.8 }, direction: 'horizontal', collapsed: false },
    })
  })
  it('preserves untouched preferences, dispatches the live update, and retains explicit empty tool layouts', () => {
    const listener = vi.fn()
    window.addEventListener(READER_PREFERENCES_CHANGED, listener)
    try {
      writeReaderPreferences({ autoLong: true, items: [] })
      writeReaderPreferences({ toolbar: { position: null, direction: 'vertical', collapsed: false } })
      expect(readReaderPreferences()).toEqual({
        autoLong: true,
        items: [],
        toolbar: { position: null, direction: 'vertical', collapsed: false },
      })
      expect(listener).toHaveBeenCalledTimes(2)
      localStorage.setItem(TOOLBAR_ITEMS_KEY, 'malformed')
      expect(readReaderPreferences().items).toEqual(TOOLBAR_PRESETS[0].items)
    }
    finally { window.removeEventListener(READER_PREFERENCES_CHANGED, listener) }
  })
})
