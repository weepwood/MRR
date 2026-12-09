import { describe, expect, it, vi } from 'vitest'
import { handleSelectionControlKey } from './selection-shortcuts'

describe('image selection control shortcuts', () => {
  it('maps Enter and Shift+Enter to explicit intent, Space to toggle', () => {
    const apply = vi.fn()
    for (const [key, shiftKey] of [['Enter', false], ['Enter', true], [' ', false]] as const) {
      const event = new KeyboardEvent('keydown', { key, shiftKey, cancelable: true })
      handleSelectionControlKey(event, apply)
      expect(event.defaultPrevented).toBe(true)
    }
    expect(apply.mock.calls).toEqual([['select'], ['deselect'], ['toggle']])
  })

  it('consumes auto-repeat without action and ignores IME or other modifiers', () => {
    const apply = vi.fn()
    const repeated = new KeyboardEvent('keydown', { key: 'Enter', repeat: true, cancelable: true })
    handleSelectionControlKey(repeated, apply)
    expect(repeated.defaultPrevented).toBe(true)
    for (const init of [{ isComposing: true }, { ctrlKey: true }, { metaKey: true }, { altKey: true }]) {
      const event = new KeyboardEvent('keydown', { key: 'Enter', cancelable: true, ...init })
      handleSelectionControlKey(event, apply)
      expect(event.defaultPrevented).toBe(false)
    }
    expect(apply).not.toHaveBeenCalled()
  })
})
