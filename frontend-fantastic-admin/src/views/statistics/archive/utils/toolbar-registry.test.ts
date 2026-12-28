import { describe, expect, it } from 'vitest'
import { categoryWidths, normalizeToolbarItems, reorderToolbarItems, splitToolbarItems, TOOLBAR_ITEMS, TOOLBAR_PRESETS, toolbarAvailableSpace } from './toolbar-registry'

describe('reader toolbar registry', () => {
  it('uses defaults for invalid preferences and preserves explicit empty layout', () => {
    expect(normalizeToolbarItems(null)).toEqual(TOOLBAR_PRESETS[0].items)
    expect(normalizeToolbarItems(null)).toContain('printPage')
    expect(normalizeToolbarItems(['selection', 'zoom', 'fit', 'category'])).toEqual(['selection', 'zoom', 'fit', 'category'])
    expect(normalizeToolbarItems([])).toEqual([])
    expect(normalizeToolbarItems(['rotate', 'zoom', 'rotate', 'removed', 3])).toEqual(['rotate', 'zoom'])
  })
  it('allocates whole groups in configured order, retaining every command in overflow', () => {
    const config = normalizeToolbarItems(['rotate', 'category', 'zoom'])
    const result = splitToolbarItems(config, 'horizontal', 72 + categoryWidths().trigger + 4)
    expect(result.pinned).toEqual(['rotate', 'category'])
    expect(new Set([...result.pinned, ...result.overflow]).size).toBe(TOOLBAR_ITEMS.length)
    expect(result.overflow).not.toContain('rotate')
    expect(splitToolbarItems(config, 'vertical', 72).pinned).toEqual(['rotate'])
    expect(splitToolbarItems(config, 'vertical', 0).pinned).toEqual([])
  })
  it('allocates space without reserving an internal drag handle', () => {
    const host = { width: 600, height: 500 }
    expect(toolbarAvailableSpace(host, 'horizontal', 44, true)).toBe(334)
    expect(toolbarAvailableSpace(host, 'vertical', 44, true)).toBe(246)
    const available = toolbarAvailableSpace({ width: 558, height: 500 }, 'horizontal', 44, true)
    expect(splitToolbarItems(TOOLBAR_PRESETS[0].items, 'horizontal', available).pinned).toEqual(TOOLBAR_PRESETS[0].items)
  })
  it('reserves room for single-page print only in the print preset', () => {
    const [print, standard] = TOOLBAR_PRESETS
    for (const direction of ['horizontal', 'vertical'] as const) {
      expect(splitToolbarItems(print.items, direction, 71).overflow[0]).toBe('printPage')
      expect(splitToolbarItems(print.items, direction, 72).pinned).toEqual(['selection', 'printPage'])
      expect(splitToolbarItems(print.items, direction, 108).pinned).toEqual(['selection', 'fit', 'printPage'])
      expect(splitToolbarItems(print.items, direction, 144).pinned).toEqual(['selection', 'zoom', 'printPage'])
      expect(splitToolbarItems(standard.items, direction, 144).pinned).toEqual(['selection', 'zoom', 'fit'])
    }
  })
  it('uses the same compact category width for allocation and rendering, independent of image label', () => {
    const plain = categoryWidths()
    const coded = categoryWidths(true)
    expect(plain).toEqual({ trigger: 108, menu: 112 })
    expect(coded).toEqual({ trigger: 128, menu: 132 })
    expect(splitToolbarItems(['category'], 'horizontal', plain.trigger + 4).pinned).toEqual(['category'])
    expect(splitToolbarItems(['category'], 'horizontal', plain.trigger + 4, 4, true).pinned).toEqual([])
    expect(splitToolbarItems(['category'], 'horizontal', coded.trigger + 4, 4, true).pinned).toEqual(['category'])
    expect(splitToolbarItems(['category'], 'vertical', 36, 4, true).pinned).toEqual(['category'])
  })
  it('reorders without mutating stored preferences', () => {
    const config = normalizeToolbarItems(['rotate', 'category', 'zoom'])
    expect(reorderToolbarItems(config, 2, 0)).toEqual(['zoom', 'rotate', 'category'])
    expect(config).toEqual(['rotate', 'category', 'zoom'])
    expect(reorderToolbarItems(config, -1, 2)).toEqual(config)
  })
})
