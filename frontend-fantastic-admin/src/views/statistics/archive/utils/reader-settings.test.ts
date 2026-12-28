import { afterEach, describe, expect, it, vi } from 'vitest'
import { TOOLBAR_POSITION_KEY } from './floating-toolbar'
import { DEFAULT_TOOLBAR_APPEARANCE, FULLSCREEN_MODE_KEY, normalizeToolbarAppearance, openReadingSettings, READER_PREFERENCES_CHANGED, readingSettingsOpen, readReaderPreferences, TOOLBAR_APPEARANCE_KEY, TOOLBAR_ITEMS_KEY, writeReaderPreferences } from './reader-settings'
import { TOOLBAR_PRESETS } from './toolbar-registry'

afterEach(() => {
  localStorage.clear()
  readingSettingsOpen.value = false
})

describe('reading settings preferences', () => {
  it('defaults to hover, and pinning clears old manual collapse without moving the toolbar', () => {
    expect(readReaderPreferences().autoHide).toBe(true)
    writeReaderPreferences({ toolbar: { position: { x: 0.2, y: 0.9 }, direction: 'vertical', collapsed: true } })
    writeReaderPreferences({ autoHide: false })
    expect(readReaderPreferences()).toMatchObject({ autoHide: false, toolbar: { position: { x: 0.2, y: 0.9 }, direction: 'vertical', collapsed: false } })
  })
  it('normalizes, persists and resets the shared material without altering layout', () => {
    expect(normalizeToolbarAppearance({ opacity: NaN, blur: Infinity, glass: 'false' })).toEqual(DEFAULT_TOOLBAR_APPEARANCE)
    expect(normalizeToolbarAppearance({ opacity: 1, blur: 99, glass: false })).toEqual({ glass: false, opacity: 70, blur: 24 })
    writeReaderPreferences({ items: ['rotate'], appearance: { glass: true, opacity: 91, blur: 8 } })
    expect(readReaderPreferences().appearance).toEqual({ glass: true, opacity: 91, blur: 8 })
    expect(readReaderPreferences().items).toEqual(['rotate'])
    localStorage.setItem(TOOLBAR_APPEARANCE_KEY, 'broken')
    expect(readReaderPreferences().appearance).toEqual(DEFAULT_TOOLBAR_APPEARANCE)
  })
  it('opens settings regardless of obsolete category preference', () => {
    localStorage.setItem('MRR-ADMIN:archive-reading-settings-tab', 'feedback')
    openReadingSettings()
    expect(readingSettingsOpen.value).toBe(true)
  })
  it('reads existing fullscreen keys and migrates legacy coordinates', () => {
    localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify({ x: 0.4, y: 0.8 }))
    localStorage.setItem(TOOLBAR_ITEMS_KEY, JSON.stringify(['rotate', 'invalid', 'rotate']))
    localStorage.setItem(FULLSCREEN_MODE_KEY, 'true')
    expect(readReaderPreferences()).toEqual({
      appearance: DEFAULT_TOOLBAR_APPEARANCE,
      autoHide: true,
      autoLong: true,
      inlineToolbar: { position: null, direction: 'horizontal', collapsed: false },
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
        appearance: DEFAULT_TOOLBAR_APPEARANCE,
        autoHide: true,
        autoLong: true,
        inlineToolbar: { position: null, direction: 'horizontal', collapsed: false },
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
