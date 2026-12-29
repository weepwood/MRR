import { describe, expect, it } from 'vitest'
import { includePrintOriginals } from '@/utils/archive-print-template'
import { createDefaultSystemSettings, parseSystemSettings, serializeSystemSettings } from '@/utils/system-settings'
import { scopedPreferenceKey } from './preference-key'
import { createPrintPlan, defaultPrintSettings, initialPrintLayout } from './print-document'

describe('全院打印排版与个人偏好', () => {
  it('未配置时与原排版一致。只有四种参数可以进入输出，水印和增强保持独立', () => {
    const defaults = defaultPrintSettings()
    expect({ ...defaults, ...initialPrintLayout().layout }).toEqual(defaults)
    const { layout } = initialPrintLayout(undefined, {
      archivePrintTemplate: 'double',
      archivePrintDoubleMargin: '50',
      archivePrintDoubleOrientation: 'portrait',
      archivePrintDoubleAutoRotate: 'false',
      archivePrintDoublePageNumbers: 'true',
      archivePrintDoubleFooter: 'synthetic',
      archivePrintDoubleWatermarkText: 'synthetic',
      showSystemWatermark: 'false',
      enhancement: 'binary',
    })
    expect(layout).toEqual({
      paper: 'A4',
      perPage: 2,
      orientation: 'portrait',
      autoRotate: false,
      pageNumbers: true,
      margins: { top: 50, bottom: 50, left: 50, right: 50 },
    })
    const images = Array.from({ length: 50 }, (_, i) => ({ bah: 'synthetic', imageUrl: `/image-${i}.png` }))
    const plan = createPrintPlan(images, { ...defaults, ...layout }, 'required')
    expect(plan).toMatchObject({ columns: 1, rows: 2, footerHeight: 7, securityMark: 'required', settings: { footer: '', enhancement: defaults.enhancement } })
    expect(plan.sheets).toHaveLength(25)
    expect(() => createPrintPlan([...images, images[0]], { ...defaults, ...layout })).toThrow(/50/)
    expect(initialPrintLayout('four', { archivePrintTemplate: 'double', archivePrintDoubleMargin: '50' }).layout).toMatchObject({ perPage: 4, margins: defaults.margins })
  })

  it('无效模板按字段回退。显式关闭和零边距能往返，未激活的模板可独立编辑', () => {
    const raw = {
      archivePrintTemplate: 'double',
      archivePrintDoubleMargin: '0',
      archivePrintDoubleAutoRotate: 'false',
      archiveLayoutMode: 'wall',
      archiveToolbarAutoHide: 'false',
      archiveFullscreenAutoLong: 'true',
    }
    expect(serializeSystemSettings(parseSystemSettings(raw))).toMatchObject(raw)
    expect(parseSystemSettings({
      archivePrintTemplate: 'four',
      archivePrintSingleOrientation: 'sideways',
      archivePrintDoubleAutoRotate: 'invalid',
      archivePrintDoubleMargin: '51',
      archivePrintSingleMargin: '',
    })).toEqual(createDefaultSystemSettings())
    const keys = new Set(['archivePrintSingleMargin'])
    includePrintOriginals(keys, 'double')
    expect([...keys].sort()).toEqual(['archivePrintSingleAutoRotate', 'archivePrintSingleMargin', 'archivePrintSingleOrientation', 'archivePrintSinglePageNumbers', 'archivePrintTemplate'])
  })

  it('换账号时隔离旧版偏好和个人打印预设，返回原账号时仍能读取', () => {
    const values = new Map<string, string>()
    const storage = {
      getItem: (key: string) => values.get(key) ?? null,
      setItem: (key: string, value: string) => values.set(key, value),
    } as Storage
    for (const key of ['archive-local-preferences', 'archive-toolbar-auto-hide', 'archive-print-layouts']) {
      values.set(key, 'original')
      expect(values.get(scopedPreferenceKey(key, undefined, storage))).toBeUndefined()
      expect(values.get(scopedPreferenceKey(key, 101, storage))).toBe('original')
      const next = scopedPreferenceKey(key, 102, storage)
      expect(values.get(next)).toBeUndefined()
      values.set(next, 'other')
      expect(values.get(scopedPreferenceKey(key, 101, storage))).toBe('original')
      expect(values.get(scopedPreferenceKey(key, 102, storage))).toBe('other')
    }
  })
})
