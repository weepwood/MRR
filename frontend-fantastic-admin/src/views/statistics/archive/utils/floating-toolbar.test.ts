import { describe, expect, it } from 'vitest'
import { normalizePosition, toolbarBounds, toolbarPoint, toolbarPosition } from './floating-toolbar'

describe('floating viewer toolbar', () => {
  it('rejects invalid storage and clamps normalized position', () => {
    expect(normalizePosition({ x: '0', y: 1 })).toBeNull()
    expect(normalizePosition({ x: -3, y: 8 })).toEqual({ x: 0, y: 1 })
  })
  it('snaps to edges and center while retaining free positioning', () => {
    const b = toolbarBounds(1000, 800, 400, 48)
    expect(toolbarPosition(18, 17, b, true)).toEqual({ x: 0, y: 0 })
    expect(toolbarPosition(302, 10000, b, true)).toEqual({ x: 0.5, y: 1 })
    const p = toolbarPosition(160, 220, b, true)
    expect(toolbarPoint(p, b)).toEqual({ x: 160, y: 220 })
    const resized = toolbarPoint(p, toolbarBounds(390, 844, 374, 90))
    expect(resized.x).toBe(8)
  })
})
