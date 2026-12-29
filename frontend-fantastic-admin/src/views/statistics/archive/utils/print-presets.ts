import type { PrintSettings } from './print-document'
import { preferenceKey } from './preference-key'
import { createPrintPlan, defaultPrintSettings } from './print-document'
import { defaultEnhancement } from './print-enhancement'

export const PRINT_PRESETS_KEY = 'MRR-ADMIN:archive-print-layouts'
export const LEGACY_PRINT_PRESET_KEY = 'MRR-ADMIN:archive-print-layout'
export const MAX_PRINT_PRESETS = 20
type Layout = Omit<PrintSettings, 'footer' | 'watermarkText' | 'showSystemWatermark'>
export interface PrintPreset { name: string, layout: Layout }

// Explicit allowlist: never persist patient identifiers, image addresses,
// arbitrary extra fields, custom output text or system-watermark overrides.
export function capturePrintLayout(settings: PrintSettings): Layout {
  const { pdfEncoding, paper, orientation, margins, perPage, autoRotate, align, pageNumbers, originalPages, header, borderEnabled, borderWidth, watermarkLayout, watermarkOpacity, watermarkSize, watermarkAngle } = settings
  const { mode, brightness, contrast, gamma, textDarken, cleanBackground, sharpness, threshold, blackPoint, whitePoint, preserveColor, illumination, denoise, backgroundNormalize, localContrast, localRadius, sauvolaK } = settings.enhancement
  return { enhancement: { mode, brightness, contrast, gamma, textDarken, cleanBackground, sharpness, threshold, blackPoint, whitePoint, preserveColor, illumination, denoise, backgroundNormalize, localContrast, localRadius, sauvolaK }, pdfEncoding, paper, orientation, margins: { top: margins.top, bottom: margins.bottom, left: margins.left, right: margins.right }, perPage, autoRotate, align, pageNumbers, originalPages, header, borderEnabled, borderWidth, watermarkLayout, watermarkOpacity, watermarkSize, watermarkAngle }
}

export function validatePresetName(value: string) {
  const name = value.trim()
  if (!name || name.length > 32) { throw new Error('请输入1–32个字符的预设名称') }
  return name
}

function normalizeLayout(input: unknown): Layout {
  if (!input || typeof input !== 'object' || Array.isArray(input)) { throw new Error('布局无效') }
  const settings = { ...defaultPrintSettings() }
  for (const key of Object.keys(capturePrintLayout(settings))) {
    if (Object.keys(input).includes(key)) {
      Object.assign(settings, { [key]: (input as Record<string, unknown>)[key] })
    }
  }
  settings.enhancement = { ...defaultEnhancement(), ...settings.enhancement }
  createPrintPlan([{ bah: 'synthetic', imageUrl: '/synthetic.jpg' }], settings)
  return capturePrintLayout(settings)
}

export function readPrintPresets(storage: Storage): PrintPreset[] {
  const saved = storage.getItem(preferenceKey(PRINT_PRESETS_KEY, storage))
  if (saved === null) {
    const legacy = storage.getItem(preferenceKey(LEGACY_PRINT_PRESET_KEY, storage))
    if (!legacy) { return [] }
    return [{ name: '原有打印预设', layout: normalizeLayout(JSON.parse(legacy)) }]
  }
  const data: unknown = JSON.parse(saved)
  if (!Array.isArray(data) || data.length > MAX_PRINT_PRESETS) { throw new Error('预设数据无效') }
  const names = new Set<string>()
  return data.map((item) => {
    if (typeof item?.name !== 'string') { throw new TypeError('预设名称无效') }
    const name = validatePresetName(item.name)
    if (names.has(name)) { throw new Error('预设名称重复') }
    names.add(name)
    return { name, layout: normalizeLayout(item.layout) }
  })
}

export function writePrintPresets(storage: Storage, presets: PrintPreset[]) {
  if (presets.length > MAX_PRINT_PRESETS) { throw new Error('最多保存20个预设') }
  const names = new Set<string>()
  const safe = presets.map((item) => {
    const name = validatePresetName(item.name)
    if (names.has(name)) { throw new Error('预设名称已存在，请使用其他名称或更新已有预设') }
    names.add(name)
    return { name, layout: normalizeLayout(item.layout) }
  })
  const key = preferenceKey(PRINT_PRESETS_KEY, storage)
  const serialized = JSON.stringify(safe)
  storage.setItem(key, serialized)
  if (storage.getItem(key) !== serialized) { throw new Error('预设写入结果不一致，请重新核对本机预设') }
  return safe
}
