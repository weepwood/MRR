import { describe, expect, it } from 'vitest'
import { normalizePosition, normalizeToolbarPreferences, toolbarBounds, toolbarGripSide, toolbarPoint, toolbarPosition } from './floating-toolbar'

describe('floating viewer toolbar', () => {
  it('rejects invalid storage and clamps normalized position', () => {
    expect(normalizePosition({ x: '0', y: 1 })).toBeNull()
    expect(normalizePosition({ x: -3, y: 8 })).toEqual({ x: 0, y: 1 })
  })
  it('preserves free positions near edges and center, clamping only outside bounds', () => {
    const b = toolbarBounds(1000, 800, 400, 48)
    expect(b.bottom).toBe(736)
    expect(toolbarBounds(390, 844, 374, 90).bottom).toBe(746)
    expect(toolbarPoint(toolbarPosition(18, 17, b), b)).toEqual({ x: 18, y: 17 })
    expect(toolbarPoint(toolbarPosition(302, 10000, b), b)).toEqual({ x: 302, y: 736 })
    expect(toolbarPosition(-100, -100, b)).toEqual({ x: 0, y: 0 })
    const p = toolbarPosition(160, 220, b)
    expect(toolbarPoint(p, b)).toEqual({ x: 160, y: 220 })
    const resized = toolbarPoint(p, toolbarBounds(390, 844, 374, 90))
    expect(resized.x).toBe(8)
  })
  it('keeps the hidden grip outside the strip and switches sides at constrained edges', () => {
    const host = { width: 800, height: 600 }
    expect(toolbarGripSide('horizontal', host, { x: 200, y: 500, width: 400, height: 48 })).toBe('left')
    expect(toolbarGripSide('horizontal', host, { x: 8, y: 500, width: 400, height: 48 })).toBe('right')
    expect(toolbarGripSide('horizontal', host, { x: 8, y: 544, width: 784, height: 48 })).toBe('top')
    expect(toolbarGripSide('horizontal', host, { x: 8, y: 8, width: 784, height: 48 })).toBe('bottom')
    expect(toolbarGripSide('vertical', host, { x: 8, y: 100, width: 48, height: 400 })).toBe('top')
    expect(toolbarGripSide('vertical', host, { x: 8, y: 8, width: 48, height: 400 })).toBe('bottom')
  })
  it('migrates legacy coordinates and validates persisted presentation', () => {
    expect(normalizeToolbarPreferences({ x: 0.5, y: 1 })).toEqual({ position: { x: 0.5, y: 1 }, direction: 'horizontal', collapsed: false })
    expect(normalizeToolbarPreferences({ position: null, direction: 'vertical', collapsed: true })).toEqual({ position: null, direction: 'vertical', collapsed: true })
    expect(normalizeToolbarPreferences({ direction: 'invalid', collapsed: 'true' })).toEqual({ position: null, direction: 'horizontal', collapsed: false })
  })
})
