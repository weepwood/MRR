import type { ViewMode } from '../types'
import type { LocalPrintLayout } from '@/utils/archive-print-template'
import type { ArchivePreviewMode, EffectiveSystemSettings } from '@/utils/system-settings'
import { preferenceKey } from '../utils/preference-key'

export const ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY = 'MRR-ADMIN:archive-local-preferences'

export type ArchiveTypeDisplayMode = 'double-column' | 'single-column'
export type ArchiveFitMode = 'height' | 'width'
export type ArchiveScrollbarMode = 'hidden' | 'semi-hidden' | 'visible'
export type ArchiveLayoutMode = 'standard' | 'wall'
export type ArchiveWallArrangement = 'uniform' | 'adaptive'
export type ArchiveWallDensity = 'compact' | 'comfortable' | 'spacious'

export interface ArchiveLocalPreferences {
  archivePrintLayout?: LocalPrintLayout
  archiveSearchFocus?: 'bah' | 'sjh' | 'idCard'
  archiveRecentCollapsed?: boolean
  archiveCompactExport?: boolean
  archiveViewMode?: ViewMode
  archivePreviewMode?: ArchivePreviewMode
  archiveTypeDisplayMode?: ArchiveTypeDisplayMode
  archiveThumbnailSize?: number
  archiveFitMode?: ArchiveFitMode
  archivePreviewScale?: number
  archiveScrollbarMode?: ArchiveScrollbarMode
  archiveDepartmentColorsEnabled?: boolean
  archiveLayoutMode?: ArchiveLayoutMode
  archiveWallCardWidth?: number
  archiveWallArrangement?: ArchiveWallArrangement
  archiveWallDensity?: ArchiveWallDensity
  archiveWallShowMeta?: boolean
  archiveShowTypeCode?: boolean
  archiveNotifySelected?: boolean
  archiveNotifyDeselected?: boolean
}

export interface ArchiveDisplayPreferences {
  archivePreviewMode: ArchivePreviewMode
  archiveTypeDisplayMode: ArchiveTypeDisplayMode
  archiveThumbnailSize: number
  archiveFitMode: ArchiveFitMode
  archivePreviewScale: number
  archiveScrollbarMode: ArchiveScrollbarMode
  archiveDepartmentColorsEnabled: boolean
  archiveLayoutMode: ArchiveLayoutMode
  archiveWallCardWidth: number
  archiveWallArrangement: ArchiveWallArrangement
  archiveWallDensity: ArchiveWallDensity
  archiveWallShowMeta: boolean
  archiveShowTypeCode: boolean
  archiveNotifySelected: boolean
  archiveNotifyDeselected: boolean
}

function parsePreferences(value: unknown): ArchiveLocalPreferences {
  if (!value || typeof value !== 'object') {
    return {}
  }

  const source = value as Record<string, unknown>
  const thumbnailSize = Number(source.archiveThumbnailSize)
  const previewScale = Number(source.archivePreviewScale)
  const wallCardWidth = Number(source.archiveWallCardWidth)
  const legacyAutoFit = typeof source.archiveAutoFit === 'boolean' ? source.archiveAutoFit : undefined
  return {
    archivePrintLayout: source.archivePrintLayout === 'single' || source.archivePrintLayout === 'double' || source.archivePrintLayout === 'four' ? source.archivePrintLayout : undefined,
    archiveSearchFocus: source.archiveSearchFocus === 'bah' || source.archiveSearchFocus === 'sjh' || source.archiveSearchFocus === 'idCard' ? source.archiveSearchFocus : undefined,
    archiveRecentCollapsed: source.archiveRecentCollapsed === true || undefined,
    archiveCompactExport: source.archiveCompactExport === true || undefined,
    archiveViewMode: source.archiveViewMode === 'thumb' || source.archiveViewMode === 'list' ? source.archiveViewMode : undefined,
    archivePreviewMode: source.archivePreviewMode === 'scroll' || source.archivePreviewMode === 'single'
      ? source.archivePreviewMode
      : undefined,
    archiveTypeDisplayMode: source.archiveTypeDisplayMode === 'single-column' || source.archiveTypeDisplayMode === 'tree'
      ? 'single-column'
      : source.archiveTypeDisplayMode === 'double-column' || source.archiveTypeDisplayMode === 'buttons'
        ? 'double-column'
        : undefined,
    archiveThumbnailSize: Number.isFinite(thumbnailSize)
      ? Math.min(480, Math.max(160, thumbnailSize))
      : undefined,
    archiveFitMode: source.archiveFitMode === 'width' || source.archiveFitMode === 'height'
      ? source.archiveFitMode
      : legacyAutoFit === undefined ? undefined : legacyAutoFit ? 'height' : 'width',
    archivePreviewScale: Number.isFinite(previewScale)
      ? Math.min(150, Math.max(50, previewScale))
      : undefined,
    archiveScrollbarMode: source.archiveScrollbarMode === 'hidden'
      || source.archiveScrollbarMode === 'semi-hidden'
      || source.archiveScrollbarMode === 'visible'
      ? source.archiveScrollbarMode
      : source.archiveHideScrollbars === true
        ? 'hidden'
        : source.archiveHideScrollbars === false
          ? 'visible'
          : undefined,
    archiveDepartmentColorsEnabled: typeof source.archiveDepartmentColorsEnabled === 'boolean'
      ? source.archiveDepartmentColorsEnabled
      : undefined,
    archiveLayoutMode: source.archiveLayoutMode === 'wall' || source.archiveLayoutMode === 'standard'
      ? source.archiveLayoutMode
      : undefined,
    archiveWallCardWidth: Number.isFinite(wallCardWidth)
      ? Math.min(420, Math.max(160, wallCardWidth))
      : undefined,
    archiveWallArrangement: source.archiveWallArrangement === 'uniform' || source.archiveWallArrangement === 'adaptive' ? source.archiveWallArrangement : undefined,
    archiveWallDensity: source.archiveWallDensity === 'compact'
      || source.archiveWallDensity === 'comfortable'
      || source.archiveWallDensity === 'spacious'
      ? source.archiveWallDensity
      : undefined,
    archiveNotifySelected: typeof source.archiveNotifySelected === 'boolean' ? source.archiveNotifySelected : undefined,
    archiveNotifyDeselected: typeof source.archiveNotifyDeselected === 'boolean' ? source.archiveNotifyDeselected : undefined,
    archiveShowTypeCode: typeof source.archiveShowTypeCode === 'boolean' ? source.archiveShowTypeCode : undefined,
    archiveWallShowMeta: typeof source.archiveWallShowMeta === 'boolean'
      ? source.archiveWallShowMeta
      : undefined,
  }
}

export function readArchiveLocalPreferences(): ArchiveLocalPreferences {
  try {
    const raw = localStorage.getItem(preferenceKey(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY))
    return raw ? parsePreferences(JSON.parse(raw)) : {}
  }
  catch {
    return {}
  }
}

export function writeArchiveLocalPreferences(preferences: ArchiveLocalPreferences): void {
  try {
    localStorage.setItem(preferenceKey(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY), JSON.stringify(parsePreferences(preferences)))
  }
  catch {
    // 浏览器禁用本地存储时，仍可在本次打开期间调整显示方式。
  }
}

export function clearArchiveLocalPreferences(): void {
  try {
    localStorage.removeItem(preferenceKey(ARCHIVE_LOCAL_PREFERENCES_STORAGE_KEY))
  }
  catch {
    // 忽略受限浏览器环境中的本地存储异常。
  }
}

export function resolveArchiveDisplayPreferences(
  settings: EffectiveSystemSettings,
  local: ArchiveLocalPreferences,
): ArchiveDisplayPreferences {
  const preferences = parsePreferences(local)
  return {
    archivePreviewMode: preferences.archivePreviewMode ?? settings.archivePreviewMode,
    archiveTypeDisplayMode: preferences.archiveTypeDisplayMode ?? 'double-column',
    archiveThumbnailSize: preferences.archiveThumbnailSize ?? settings.archiveThumbnailSize,
    archiveFitMode: preferences.archiveFitMode ?? (settings.archiveAutoFit ? 'height' : 'width'),
    archivePreviewScale: preferences.archivePreviewScale ?? 100,
    archiveScrollbarMode: preferences.archiveScrollbarMode ?? 'hidden',
    archiveDepartmentColorsEnabled: preferences.archiveDepartmentColorsEnabled ?? false,
    archiveLayoutMode: preferences.archiveLayoutMode ?? settings.archiveLayoutMode,
    archiveWallCardWidth: preferences.archiveWallCardWidth ?? 240,
    archiveWallArrangement: preferences.archiveWallArrangement ?? 'adaptive',
    archiveWallDensity: preferences.archiveWallDensity ?? 'comfortable',
    archiveWallShowMeta: preferences.archiveWallShowMeta ?? true,
    archiveShowTypeCode: preferences.archiveShowTypeCode ?? false,
    archiveNotifySelected: preferences.archiveNotifySelected ?? false,
    archiveNotifyDeselected: preferences.archiveNotifyDeselected ?? false,
  }
}
