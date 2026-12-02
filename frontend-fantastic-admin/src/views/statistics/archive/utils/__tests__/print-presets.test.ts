import { beforeEach, describe, expect, it } from 'vitest'
import { defaultPrintSettings } from '../print-document'
import { capturePrintLayout, LEGACY_PRINT_PRESET_KEY, PRINT_PRESETS_KEY, readPrintPresets, writePrintPresets } from '../print-presets'

describe('named print layouts', () => {
  beforeEach(() => localStorage.clear())
  it('keeps independent snapshots and excludes temporary text and patient data', () => {
    const settings = { ...defaultPrintSettings(), footer: 'temporary-footer', watermarkText: 'temporary-mark', showSystemWatermark: true, patientName: 'synthetic-person' }
    const first = capturePrintLayout(settings)
    settings.margins.top = 5
    const second = capturePrintLayout(settings)
    writePrintPresets(localStorage, [{ name: '标准复印', layout: first }, { name: '宽边距', layout: second }])
    expect(readPrintPresets(localStorage).map(p => [p.name, p.layout.margins.top])).toEqual([['标准复印', 2], ['宽边距', 5]])
    expect(localStorage.getItem(PRINT_PRESETS_KEY)).not.toMatch(/temporary|patientName|synthetic-person|showSystemWatermark/)
  })
  it('reads legacy layout without deleting or changing it, and does not resurrect deleted presets', () => {
    const legacy = JSON.stringify({ ...capturePrintLayout(defaultPrintSettings()), perPage: 4 })
    localStorage.setItem(LEGACY_PRINT_PRESET_KEY, legacy)
    const presets = readPrintPresets(localStorage)
    expect(presets[0].layout.perPage).toBe(4)
    expect(localStorage.getItem(LEGACY_PRINT_PRESET_KEY)).toBe(legacy)
    writePrintPresets(localStorage, [])
    expect(readPrintPresets(localStorage)).toEqual([])
  })
  it('rejects duplicate names and malformed layout without overwriting existing storage', () => {
    const layout = capturePrintLayout(defaultPrintSettings())
    writePrintPresets(localStorage, [{ name: '甲', layout }])
    const prior = localStorage.getItem(PRINT_PRESETS_KEY)
    expect(() => writePrintPresets(localStorage, [{ name: '甲', layout }, { name: ' 甲 ', layout }])).toThrow()
    expect(() => writePrintPresets(localStorage, [{ name: '乙', layout: { ...layout, borderWidth: -1 } }])).toThrow()
    expect(localStorage.getItem(PRINT_PRESETS_KEY)).toBe(prior)
  })
  it('rejects damaged stored data and excess presets', () => {
    localStorage.setItem(PRINT_PRESETS_KEY, 'invalid-json')
    expect(() => readPrintPresets(localStorage)).toThrow()
    expect(() => writePrintPresets(localStorage, Array.from({ length: 21 }, (_, i) => ({ name: String(i), layout: capturePrintLayout(defaultPrintSettings()) })))).toThrow()
    expect(localStorage.getItem(PRINT_PRESETS_KEY)).toBe('invalid-json')
  })
  it('preserves only known enhancement fields in independent named presets', () => {
    const settings = defaultPrintSettings()
    settings.enhancement = { ...settings.enhancement, mode: 'otsu', textDarken: 55, localContrast: 35, backgroundNormalize: 60 }
    Object.assign(settings.enhancement, { unexpected: 'private-test' })
    const layout = capturePrintLayout(settings)
    writePrintPresets(localStorage, [{ name: '扫描增强', layout }])
    settings.enhancement.textDarken = 0
    expect(readPrintPresets(localStorage)[0].layout.enhancement).toMatchObject({ textDarken: 55, mode: 'otsu', localContrast: 35, backgroundNormalize: 60 })
    expect(localStorage.getItem(PRINT_PRESETS_KEY)).not.toContain('private-test')
  })
  it('migrates first-generation enhancement parameters without losing values', () => {
    const layout = capturePrintLayout(defaultPrintSettings())
    const { blackPoint, whitePoint, preserveColor, illumination, denoise, localRadius, sauvolaK, localContrast, backgroundNormalize, ...legacy } = layout.enhancement
    localStorage.setItem(PRINT_PRESETS_KEY, JSON.stringify([{ name: '旧增强', layout: { ...layout, enhancement: { ...legacy, textDarken: 55 } } }]))
    const restored = readPrintPresets(localStorage)[0].layout.enhancement
    expect(restored).toMatchObject({ blackPoint, whitePoint, preserveColor, illumination, denoise, localRadius, sauvolaK, localContrast, backgroundNormalize, textDarken: 55 })
  })
})
