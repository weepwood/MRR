import type { ArchivePrintSettings } from '@/utils/archive-print-template'
import type { LoginBranding } from '@/utils/login-branding'
import { defaultPrintTemplates, parsePrintTemplates } from '@/utils/archive-print-template'
import { defaultLoginBranding } from '@/utils/login-branding'
import { hasKey } from '@/utils/object'

export const SYSTEM_SETTINGS_STORAGE_KEY = 'MRR-ADMIN:system-settings'
export const SYSTEM_SETTINGS_UPDATED_EVENT = 'mrr:system-settings-updated'

export type ArchiveDefaultView = 'thumb' | 'list'
export type ArchivePreviewMode = 'single' | 'scroll'
export type ImageSource = 'local' | 'oss'
export type SettingsSource = 'server' | 'local' | 'default'

export interface EffectiveSystemSettings extends LoginBranding, ArchivePrintSettings {
  systemAdminContactEnabled: boolean
  systemAdminPublicVisible: boolean
  systemAdminDisplayName: string
  systemAdminDepartment: string
  systemAdminPhone: string
  systemAdminExtension: string
  systemAdminEmail: string
  systemAdminServiceHours: string
  systemAdminDescription: string
  documentationUserGuideUrl: string
  documentationDeveloperUrl: string
  documentationOperationsUrl: string
  imageSource: ImageSource
  archiveLayoutMode: 'standard' | 'wall'
  archiveFullscreenAutoLong: boolean
  archiveToolbarAutoHide: boolean
  archiveDefaultView: ArchiveDefaultView
  archivePreviewMode: ArchivePreviewMode
  archiveThumbnailSize: number
  archivePreloadCount: number
  archiveAutoFit: boolean
  archiveRememberSelection: boolean
  archiveWatermarkEnabled: boolean
  archiveWatermarkOpacity: number
  archiveIpMaxChanges: number
  patientIdCardRevealEnabled: boolean
  patientIdCardCopyEnabled: boolean
  developerModeEnabled: boolean
  developerModeApiAccessEnabled: boolean
  developerModeAllowedSources: string
}

export function createDefaultSystemSettings(): EffectiveSystemSettings {
  return {
    ...defaultLoginBranding,
    ...defaultPrintTemplates,
    archiveLayoutMode: 'standard',
    archiveFullscreenAutoLong: false,
    archiveToolbarAutoHide: true,
    systemAdminContactEnabled: false,
    systemAdminPublicVisible: false,
    systemAdminDisplayName: '系统管理员',
    systemAdminDepartment: '信息科',
    systemAdminPhone: '',
    systemAdminExtension: '',
    systemAdminEmail: '',
    systemAdminServiceHours: '',
    systemAdminDescription: '',
    documentationUserGuideUrl: '/docs/',
    documentationDeveloperUrl: '/docs/internal/',
    documentationOperationsUrl: '/docs/internal/deployment.html',
    imageSource: 'local',
    archiveDefaultView: 'thumb',
    archivePreviewMode: 'single',
    archiveThumbnailSize: 200,
    archivePreloadCount: 20,
    archiveAutoFit: true,
    archiveRememberSelection: true,
    archiveWatermarkEnabled: true,
    archiveWatermarkOpacity: 14,
    archiveIpMaxChanges: 3,
    patientIdCardRevealEnabled: false,
    patientIdCardCopyEnabled: false,
    developerModeEnabled: false,
    developerModeApiAccessEnabled: false,
    developerModeAllowedSources: '127.0.0.1\n::1',
  }
}

function parseBoolean(value: unknown, fallback: boolean): boolean {
  if (typeof value === 'boolean') { return value }
  if (typeof value === 'number') { return value !== 0 }
  if (typeof value === 'string') {
    const normalized = value.trim().toLowerCase()
    if (['true', '1', 'yes', 'on', 'enabled'].includes(normalized)) { return true }
    if (['false', '0', 'no', 'off', 'disabled'].includes(normalized)) { return false }
  }
  return fallback
}

function parseNumber(value: unknown, fallback: number, min: number, max: number): number {
  const parsed = Number(value)
  if (!Number.isFinite(parsed)) { return fallback }
  return Math.min(max, Math.max(min, parsed))
}

function parseText(value: unknown, fallback = ''): string {
  const text = String(value ?? '').trim()
  return text || fallback
}

function parseOptionalText(value: unknown, fallback = ''): string {
  if (value === undefined || value === null) { return fallback }
  return String(value).trim()
}

export function isAllowedDocumentationUrl(value: string): boolean {
  const normalized = value.trim()
  if (!normalized) { return true }
  if (normalized.startsWith('/') && !normalized.startsWith('//')) {
    return !normalized.includes('\\')
  }
  try {
    const url = new URL(normalized)
    return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password
  }
  catch {
    return false
  }
}

export function parseSystemSettings(values?: Record<string, unknown> | null): EffectiveSystemSettings {
  const defaults = createDefaultSystemSettings()
  const source = values || {}
  const imageSource = String(source.imageSource ?? '').trim().toLowerCase() === 'oss' ? 'oss' : 'local'
  const archiveDefaultView = source.archiveDefaultView === 'list' ? 'list' : 'thumb'
  const archivePreviewMode = source.archivePreviewMode === 'scroll' ? 'scroll' : 'single'

  return {
    systemName: parseText(source.systemName, defaults.systemName),
    systemShortName: parseText(source.systemShortName, defaults.systemShortName),
    systemEnglishName: parseText(source.systemEnglishName, defaults.systemEnglishName),
    organizationName: parseText(source.organizationName),
    systemDescription: parseText(source.systemDescription, defaults.systemDescription),
    loginEnvironmentLabel: parseText(source.loginEnvironmentLabel, defaults.loginEnvironmentLabel),
    loginFormDescription: parseText(source.loginFormDescription, defaults.loginFormDescription),
    loginHelpText: parseText(source.loginHelpText, defaults.loginHelpText),
    loginFooterText: parseText(source.loginFooterText, defaults.loginFooterText),
    loginFeatureEnabled: parseBoolean(source.loginFeatureEnabled, defaults.loginFeatureEnabled),
    loginFeature1Title: parseText(source.loginFeature1Title, defaults.loginFeature1Title),
    loginFeature1Description: parseText(source.loginFeature1Description, defaults.loginFeature1Description),
    loginFeature2Title: parseText(source.loginFeature2Title, defaults.loginFeature2Title),
    loginFeature2Description: parseText(source.loginFeature2Description, defaults.loginFeature2Description),
    loginFeature3Title: parseText(source.loginFeature3Title, defaults.loginFeature3Title),
    loginFeature3Description: parseText(source.loginFeature3Description, defaults.loginFeature3Description),
    systemAdminContactEnabled: parseBoolean(source.systemAdminContactEnabled, defaults.systemAdminContactEnabled),
    systemAdminPublicVisible: parseBoolean(source.systemAdminPublicVisible, defaults.systemAdminPublicVisible),
    systemAdminDisplayName: parseText(source.systemAdminDisplayName, defaults.systemAdminDisplayName),
    systemAdminDepartment: parseText(source.systemAdminDepartment, defaults.systemAdminDepartment),
    systemAdminPhone: parseText(source.systemAdminPhone),
    systemAdminExtension: parseText(source.systemAdminExtension),
    systemAdminEmail: parseText(source.systemAdminEmail),
    systemAdminServiceHours: parseText(source.systemAdminServiceHours),
    systemAdminDescription: parseText(source.systemAdminDescription),
    documentationUserGuideUrl: parseOptionalText(
      source.documentationUserGuideUrl,
      defaults.documentationUserGuideUrl,
    ),
    documentationDeveloperUrl: parseOptionalText(
      source.documentationDeveloperUrl,
      defaults.documentationDeveloperUrl,
    ),
    documentationOperationsUrl: parseOptionalText(
      source.documentationOperationsUrl,
      defaults.documentationOperationsUrl,
    ),
    imageSource,
    ...parsePrintTemplates(source),
    archiveLayoutMode: source.archiveLayoutMode === 'wall' ? 'wall' : 'standard',
    archiveFullscreenAutoLong: parseBoolean(source.archiveFullscreenAutoLong, defaults.archiveFullscreenAutoLong),
    archiveToolbarAutoHide: parseBoolean(source.archiveToolbarAutoHide, defaults.archiveToolbarAutoHide),
    archiveDefaultView,
    archivePreviewMode,
    archiveThumbnailSize: parseNumber(source.archiveThumbnailSize, defaults.archiveThumbnailSize, 160, 320),
    archivePreloadCount: parseNumber(source.archivePreloadCount, defaults.archivePreloadCount, 10, 100),
    archiveAutoFit: parseBoolean(source.archiveAutoFit, defaults.archiveAutoFit),
    archiveRememberSelection: parseBoolean(source.archiveRememberSelection, defaults.archiveRememberSelection),
    archiveWatermarkEnabled: parseBoolean(source.archiveWatermarkEnabled, defaults.archiveWatermarkEnabled),
    archiveWatermarkOpacity: parseNumber(source.archiveWatermarkOpacity, defaults.archiveWatermarkOpacity, 5, 35),
    archiveIpMaxChanges: Math.round(parseNumber(source.archiveIpMaxChanges, defaults.archiveIpMaxChanges, 0, 20)),
    patientIdCardRevealEnabled: parseBoolean(source.patientIdCardRevealEnabled, defaults.patientIdCardRevealEnabled),
    patientIdCardCopyEnabled: parseBoolean(source.patientIdCardCopyEnabled, defaults.patientIdCardCopyEnabled),
    developerModeEnabled: parseBoolean(source.developerModeEnabled, defaults.developerModeEnabled),
    developerModeApiAccessEnabled: parseBoolean(
      source.developerModeApiAccessEnabled,
      defaults.developerModeApiAccessEnabled,
    ),
    developerModeAllowedSources: parseOptionalText(
      source.developerModeAllowedSources,
      defaults.developerModeAllowedSources,
    ),
  }
}

export function serializeSystemSettings(settings: EffectiveSystemSettings): Record<string, string> {
  return Object.fromEntries(
    Object.entries(settings).map(([key, value]) => [key, String(value ?? '').trim()]),
  )
}

export function readLocalSystemSettings(): EffectiveSystemSettings | null {
  try {
    const raw = localStorage.getItem(SYSTEM_SETTINGS_STORAGE_KEY)
    if (!raw) { return null }
    return parseSystemSettings(JSON.parse(raw) as Record<string, unknown>)
  }
  catch {
    return null
  }
}

// Distinguish explicit saved settings from background reads. A later-started read
// may supersede an earlier read, but no in-flight read may undo an explicit save.
let saveGeneration = 0
let readSequence = 0
let acceptedRead = 0
let lastPublishedRaw: string | null | undefined
let lastPublishedSettings: EffectiveSystemSettings | undefined
let publicationGeneration = 0

function readStoredRaw(): string | null | undefined {
  try { return localStorage.getItem(SYSTEM_SETTINGS_STORAGE_KEY) }
  catch { return undefined }
}

export function writeLocalSystemSettings(settings: EffectiveSystemSettings): void {
  saveGeneration++
  publishSystemSettings(settings)
}

function publishSystemSettings(settings: EffectiveSystemSettings): void {
  publicationGeneration++
  lastPublishedSettings = { ...settings }
  const raw = JSON.stringify(settings)
  lastPublishedRaw = readStoredRaw()
  try {
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, raw)
    lastPublishedRaw = raw
  }
  catch {
    // 浏览器禁用本地存储时仍允许服务端配置继续工作。
  }

  window.dispatchEvent(new CustomEvent<EffectiveSystemSettings>(SYSTEM_SETTINGS_UPDATED_EVENT, {
    detail: { ...settings },
  }))
}

/**
 * 读取当前生效的系统设置。
 *
 * 只读消费者（档案袋、水印、患者页、页面标题）只取 `settings`：服务器不可用时降级到本地缓存或默认值。
 * 可写配置页必须同时看 `serverReachable`：为 false 时 `settings` 只是回退值，不能作为可保存基线，
 * 否则一次保存会把缓存或默认值整批写回服务器（见设置页 useUnifiedSettings）。
 * 已被更新操作取代的读取仅返回最新回退值，serverReachable=false，不能作为可保存基线。
 * `serverReachable` 为 true 而 `source` 不是 server，表示服务器可达但还没有任何设置（全新部署）。
 */
export async function loadEffectiveSystemSettings(afterWrite = false): Promise<{
  settings: EffectiveSystemSettings
  source: SettingsSource
  serverReachable: boolean
  /** 仅用于比对，禁止缓存未规范化字段。缺键与空串语义不同。 */
  originals?: Record<string, string>
}> {
  const requestId = ++readSequence
  const startSave = saveGeneration
  const startAcceptedRead = acceptedRead
  const startPublication = publicationGeneration
  const startRaw = readStoredRaw()
  let serverReachable = false

  function superseded() {
    const raw = readStoredRaw()
    const ownEarlierRead = acceptedRead > startAcceptedRead && raw === lastPublishedRaw
    return startSave !== saveGeneration || requestId < acceptedRead
      || (raw !== startRaw && !ownEarlierRead)
  }

  function fallback(reachable: boolean) {
    const raw = readStoredRaw()
    const latestPublication = publicationGeneration !== startPublication && raw === lastPublishedRaw
      ? lastPublishedSettings
      : undefined
    const settings = latestPublication ?? readLocalSystemSettings()
    return settings
      ? { settings: { ...settings }, source: 'local' as const, serverReachable: reachable }
      : { settings: createDefaultSystemSettings(), source: 'default' as const, serverReachable: reachable }
  }

  try {
    const { getSystemSettings } = await import('@/api/modules/settings')
    const response = await getSystemSettings()
    if (superseded()) { return fallback(false) }
    serverReachable = true
    const serverSettings = response.data
    if (serverSettings && Object.keys(serverSettings).length > 0) {
      const settings = parseSystemSettings(serverSettings)
      acceptedRead = requestId
      if (afterWrite) { writeLocalSystemSettings(settings) }
      else { publishSystemSettings(settings) }
      const originals = Object.fromEntries(Object.entries(serverSettings).filter(([key]) => hasKey(settings, key)))
      return { settings, source: 'server', serverReachable, originals }
    }
  }
  catch {
    // 服务端不可用时回退到本地配置；serverReachable 保持 false，由可写调用方决定是否允许保存。
  }

  return fallback(serverReachable && !superseded())
}

const archiveDefaultKeys = [
  'archiveLayoutMode',
  'archiveFullscreenAutoLong',
  'archiveToolbarAutoHide',
  'archiveDefaultView',
  'archivePreviewMode',
  'archiveThumbnailSize',
  'archivePreloadCount',
  'archiveAutoFit',
  'archiveRememberSelection',
] as const

/** 普通阅片者只读阅片和打印默认值。局部响应不能发布成整份管理配置。 */
export async function loadArchiveDefaults(canReadSystem: boolean): Promise<{ settings: EffectiveSystemSettings, source: SettingsSource }> {
  if (canReadSystem) {
    const result = await loadEffectiveSystemSettings()
    if (!result.serverReachable) { return result }
    const stored = result.originals ?? {}
    if (archiveDefaultKeys.some(key => stored[key] !== undefined)) { return result }
    const defaults = createDefaultSystemSettings()
    return { settings: { ...result.settings, ...Object.fromEntries(archiveDefaultKeys.map(key => [key, defaults[key]])) }, source: 'default' }
  }
  const cached = readLocalSystemSettings()
  try {
    const { getArchiveSettings } = await import('@/api/modules/settings')
    const { data } = await getArchiveSettings()
    const parsed = parseSystemSettings(data)
    const display = Object.fromEntries(archiveDefaultKeys.map(key => [key, parsed[key]]))
    return {
      settings: { ...(cached ?? createDefaultSystemSettings()), ...display, ...parsePrintTemplates(data ?? {}) },
      source: archiveDefaultKeys.some(key => data?.[key] !== undefined) ? 'server' : 'default',
    }
  }
  catch {
    return { settings: cached ?? createDefaultSystemSettings(), source: cached ? 'local' : 'default' }
  }
}

function applyRuntimeSettings(settings: EffectiveSystemSettings): void {
  document.title = settings.systemName
}

export function installSystemSettingsRuntime(): void {
  void loadEffectiveSystemSettings().then(({ settings }) => applyRuntimeSettings(settings))

  window.addEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, (event) => {
    const settings = (event as CustomEvent<EffectiveSystemSettings>).detail
    if (settings) { applyRuntimeSettings(settings) }
  })

  window.addEventListener('storage', (event) => {
    if (event.key !== SYSTEM_SETTINGS_STORAGE_KEY) { return }
    const settings = readLocalSystemSettings()
    if (settings) { applyRuntimeSettings(settings) }
  })
}
