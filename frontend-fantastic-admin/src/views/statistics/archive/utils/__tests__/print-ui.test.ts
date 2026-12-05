import { describe, expect, it } from 'vitest'
import { marginPresetValue, movePrintItem, resolvePrintFilename } from '../print-ui'

describe('print UI boundaries', () => {
  it('derives margin presets from all four actual values', () => {
    expect(marginPresetValue({ top: 2, bottom: 2, left: 2, right: 2 })).toBe(2)
    expect(marginPresetValue({ top: 2, bottom: 5, left: 2, right: 2 })).toBeUndefined()
    expect(marginPresetValue({ top: 3, bottom: 3, left: 3, right: 3 })).toBeUndefined()
  })
  it('reorders a copy and preserves selected item identity', () => {
    const source = ['a', 'b', 'c', 'd']
    expect(movePrintItem(source, 0, 2)).toEqual(['b', 'c', 'a', 'd'])
    expect(source).toEqual(['a', 'b', 'c', 'd'])
    expect(movePrintItem(source, -1, 2)).toEqual(source)
    expect(movePrintItem(source, 1, 9)).toEqual(source)
  })
  it('accepts only a portable basename and strips one optional PDF suffix', () => {
    expect(resolvePrintFilename(' 病案副本.pdf ')).toBe('病案副本')
    for (const name of ['../file', 'CON', 'LPT1.txt', 'a\\b', 'a:', 'a.', 'a\n', '', 'x'.repeat(193)]) {
      expect(() => resolvePrintFilename(name)).toThrow()
    }
  })
})
