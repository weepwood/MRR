import { afterEach, describe, expect, it } from 'vitest'
import { createDefaultSystemSettings } from '@/utils/system-settings'
import {
  ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY,
  readArchiveLocalPreferences,
  resolveArchiveDisplayPreferences,
  writeArchiveLocalPreferences,
} from '../useArchiveLocalPreferences'

afterEach(() => localStorage.clear())

describe('archive local preferences', () => {
  it('uses local display preferences without changing the remaining system settings', () => {
    const settings = createDefaultSystemSettings()
    const result = resolveArchiveDisplayPreferences(settings, {
      archivePreviewMode: 'scroll',
      archiveTypeDisplayMode: 'double-column',
      archiveThumbnailSize: 260,
      archiveFitMode: 'width',
      archivePreviewScale: 125,
      archiveScrollbarMode: 'semi-hidden',
      archiveLayoutMode: 'wall',
      archiveWallCardWidth: 280,
      archiveWallArrangement: 'uniform',
      archiveWallDensity: 'spacious',
      archiveWallShowMeta: false,
    })

    expect(result).toEqual({
      archivePreviewMode: 'scroll',
      archiveTypeDisplayMode: 'double-column',
      archiveThumbnailSize: 260,
      archiveFitMode: 'width',
      archivePreviewScale: 125,
      archiveScrollbarMode: 'semi-hidden',
      archiveDepartmentColorsEnabled: false,
      archiveLayoutMode: 'wall',
      archiveWallCardWidth: 280,
      archiveWallArrangement: 'uniform',
      archiveWallDensity: 'spacious',
      archiveWallShowMeta: false,
      archiveShowTypeCode: false,
      archiveNotifySelected: false,
      archiveNotifyDeselected: false,
    })
  })

  it('persists only valid local preferences', () => {
    writeArchiveLocalPreferences({
      archivePreviewMode: 'scroll',
      archiveTypeDisplayMode: 'single-column',
      archiveThumbnailSize: 999,
      archiveScrollbarMode: 'hidden',
      archiveLayoutMode: 'wall',
      archiveWallCardWidth: 999,
      archiveWallArrangement: 'adaptive',
      archiveWallDensity: 'compact',
      archiveWallShowMeta: true,
    })

    expect(readArchiveLocalPreferences()).toEqual({
      archivePreviewMode: 'scroll',
      archiveTypeDisplayMode: 'single-column',
      archiveThumbnailSize: 480,
      archiveScrollbarMode: 'hidden',
      archiveLayoutMode: 'wall',
      archiveWallCardWidth: 420,
      archiveWallArrangement: 'adaptive',
      archiveWallDensity: 'compact',
      archiveWallShowMeta: true,
    })
    expect(localStorage.getItem(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY)).toContain('wall')
  })

  it('migrates legacy button and tree display preferences to column layouts', () => {
    localStorage.setItem(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY, JSON.stringify({ archiveTypeDisplayMode: 'tree' }))
    expect(readArchiveLocalPreferences().archiveTypeDisplayMode).toBe('single-column')

    localStorage.setItem(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY, JSON.stringify({ archiveTypeDisplayMode: 'buttons' }))
    expect(readArchiveLocalPreferences().archiveTypeDisplayMode).toBe('double-column')
  })

  it('migrates the legacy scrollbar toggle to the matching visibility mode', () => {
    localStorage.setItem(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY, JSON.stringify({ archiveHideScrollbars: true }))
    expect(readArchiveLocalPreferences().archiveScrollbarMode).toBe('hidden')

    localStorage.setItem(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY, JSON.stringify({ archiveHideScrollbars: false }))
    expect(readArchiveLocalPreferences().archiveScrollbarMode).toBe('visible')
  })

  it('uses stable wall defaults', () => {
    const result = resolveArchiveDisplayPreferences(createDefaultSystemSettings(), {})
    expect(result.archiveLayoutMode).toBe('standard')
    expect(result.archiveWallCardWidth).toBe(240)
    expect(result.archiveWallDensity).toBe('comfortable')
    expect(result.archiveWallArrangement).toBe('adaptive')
    expect(result.archiveWallShowMeta).toBe(true)
  })

  it('hides scrollbars by default', () => {
    expect(resolveArchiveDisplayPreferences(createDefaultSystemSettings(), {}).archiveScrollbarMode).toBe('hidden')
  })

  it('clamps the scroll preview scale and wall card width', () => {
    expect(resolveArchiveDisplayPreferences(createDefaultSystemSettings(), { archivePreviewScale: 999 }).archivePreviewScale).toBe(150)
    expect(resolveArchiveDisplayPreferences(createDefaultSystemSettings(), { archivePreviewScale: 1 }).archivePreviewScale).toBe(50)
    expect(resolveArchiveDisplayPreferences(createDefaultSystemSettings(), { archiveWallCardWidth: 999 }).archiveWallCardWidth).toBe(420)
    expect(resolveArchiveDisplayPreferences(createDefaultSystemSettings(), { archiveWallCardWidth: 1 }).archiveWallCardWidth).toBe(160)
  })
  it('defaults to names only and persists an explicit type-code preference', () => {
    const settings = createDefaultSystemSettings()
    expect(resolveArchiveDisplayPreferences(settings, {}).archiveShowTypeCode).toBe(false)
    writeArchiveLocalPreferences({ archiveShowTypeCode: true })
    expect(resolveArchiveDisplayPreferences(settings, readArchiveLocalPreferences()).archiveShowTypeCode).toBe(true)
    writeArchiveLocalPreferences({ archiveShowTypeCode: false })
    expect(readArchiveLocalPreferences().archiveShowTypeCode).toBe(false)
  })
  it('persists separate opt-in selection feedback preferences, rejecting non-booleans', () => {
    const settings = createDefaultSystemSettings()
    expect(resolveArchiveDisplayPreferences(settings, {}).archiveNotifySelected).toBe(false)
    expect(resolveArchiveDisplayPreferences(settings, {}).archiveNotifyDeselected).toBe(false)
    writeArchiveLocalPreferences({ archiveNotifySelected: true, archiveNotifyDeselected: false })
    expect(readArchiveLocalPreferences()).toMatchObject({ archiveNotifySelected: true, archiveNotifyDeselected: false })
    localStorage.setItem(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY, JSON.stringify({ archiveNotifySelected: 'true', archiveNotifyDeselected: 1 }))
    expect(resolveArchiveDisplayPreferences(settings, readArchiveLocalPreferences())).toMatchObject({ archiveNotifySelected: false, archiveNotifyDeselected: false })
  })
})
