import { describe, expect, it } from 'vitest'
import { normalizeToolbarItems, reorderToolbarItems, splitToolbarItems, TOOLBAR_ITEMS, TOOLBAR_PRESETS } from './toolbar-registry'

describe('reader toolbar registry', () => {
  it('uses defaults for invalid preferences and preserves explicit empty layout', () => {
    expect(normalizeToolbarItems(null)).toEqual(TOOLBAR_PRESETS[0].items)
    expect(normalizeToolbarItems([])).toEqual([])
    expect(normalizeToolbarItems(['rotate', 'zoom', 'rotate', 'removed', 3])).toEqual(['rotate', 'zoom'])
  })
  it('allocates whole groups in configured order, retaining every command in overflow', () => {
    const config = normalizeToolbarItems(['rotate', 'category', 'zoom'])
    const result = splitToolbarItems(config, 'horizontal', 192)
    expect(result.pinned).toEqual(['rotate', 'category'])
    expect(new Set([...result.pinned, ...result.overflow]).size).toBe(TOOLBAR_ITEMS.length)
    expect(result.overflow).not.toContain('rotate')
    expect(splitToolbarItems(config, 'vertical', 72).pinned).toEqual(['rotate'])
    expect(splitToolbarItems(config, 'vertical', 0).pinned).toEqual([])
  })
  it('reorders without mutating stored preferences', () => {
    const config = normalizeToolbarItems(['rotate', 'category', 'zoom'])
    expect(reorderToolbarItems(config, 2, 0)).toEqual(['zoom', 'rotate', 'category'])
    expect(config).toEqual(['rotate', 'category', 'zoom'])
    expect(reorderToolbarItems(config, -1, 2)).toEqual(config)
  })
})
