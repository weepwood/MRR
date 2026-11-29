import { describe, expect, it } from 'vitest'
import { buildPrintDocument, createPrintPlan, defaultPrintSettings } from '../print-document'

const images = [1, 3, 8, 9, 12].map(id => ({ id, bah: 'synthetic', imageUrl: `/image/${id}`, pages: id, btype: 2 }))
describe('print document', () => {
  it('keeps order and groups the final partial sheet without blank sheets', () => {
    const plan = createPrintPlan(images, { ...defaultPrintSettings(), perPage: 4 })
    expect(plan.sheets.map(sheet => sheet.map(item => item.id))).toEqual([[1, 3, 8, 9], [12]])
    expect(plan.width).toBe(210)
    expect(plan.height).toBe(297)
  })
  it('rejects invalid geometry, cross-case images and missing sources', () => {
    expect(() => createPrintPlan(images, { ...defaultPrintSettings(), margins: {} as ReturnType<typeof defaultPrintSettings>['margins'] })).toThrow()
    expect(() => createPrintPlan(images, { ...defaultPrintSettings(), margins: { top: 200, bottom: 200, left: 0, right: 0 } })).toThrow()
    expect(() => createPrintPlan([images[0], { ...images[1], bah: 'other' }], defaultPrintSettings())).toThrow()
    expect(() => createPrintPlan([{ ...images[0], imageUrl: '' }], defaultPrintSettings())).toThrow()
    expect(() => createPrintPlan(Array.from({ length: 51 }).fill(images[0]), defaultPrintSettings())).toThrow()
  })
  it('emits the same physical pages, escaped text and required watermark in preview and print', () => {
    const plan = createPrintPlan(images, { ...defaultPrintSettings(), orientation: 'landscape', perPage: 2, pageNumbers: true, originalPages: true, showSystemWatermark: true, watermarkText: '<script>bad</script>' }, 'operator <test> · 2026-11-29')
    const html = buildPrintDocument(plan)
    expect(html).toContain('@page { size: 297mm 210mm; margin: 0; }')
    expect(html).toContain('3 / 3')
    expect(html).toContain('P12')
    expect(html).toContain('operator &lt;test&gt;')
    expect(html).not.toContain('<script>')
    expect(html.match(/class="print-page"/g)).toHaveLength(3)
    expect(buildPrintDocument(plan, 1)).toContain('data-sheet="1"')
  })
  it('uses a 0.2mm image border by default, reserves its space and supports disabling it', () => {
    const settings = defaultPrintSettings()
    expect(settings.borderEnabled).toBe(true)
    expect(settings.borderWidth).toBe(0.2)
    const plan = createPrintPlan(images, settings)
    expect(plan.imageWidth).toBeCloseTo(plan.cellWidth - 0.4)
    expect(buildPrintDocument(plan)).toContain('border:0.2mm solid')
    const noBorder = createPrintPlan(images, { ...settings, borderEnabled: false })
    expect(noBorder.imageWidth).toBeCloseTo(noBorder.cellWidth)
    expect(buildPrintDocument(noBorder)).toContain('border:0mm solid')
    expect(() => createPrintPlan(images, { ...settings, borderWidth: -1 })).toThrow()
  })
  it('defaults to 2mm margins without page numbers, headers, footers or watermarks', () => {
    const settings = defaultPrintSettings()
    expect(settings.margins).toEqual({ top: 2, bottom: 2, left: 2, right: 2 })
    const plan = createPrintPlan(images, settings, 'system mark')
    const html = buildPrintDocument(plan)
    expect(plan.headerHeight).toBe(0)
    expect(plan.footerHeight).toBe(0)
    expect(html).not.toContain('<header>')
    expect(html).not.toContain('<footer>')
    expect(html).not.toContain('class="print-watermark')
    expect(html).toContain('padding:2mm 2mm 2mm 2mm')
  })
  it('turns off only the printed system watermark and retains the custom watermark', () => {
    const plan = createPrintPlan(images, { ...defaultPrintSettings(), showSystemWatermark: false, watermarkText: 'custom mark' }, 'system mark')
    for (const html of [buildPrintDocument(plan), buildPrintDocument(plan, 0)]) {
      expect(html).not.toContain('system mark')
      expect(html).toContain('custom mark')
    }
    expect(plan.securityMark).toBe('system mark')
  })
})
