import { describe, expect, it } from 'vitest'
import { containedImageRect, createWheelTurnGate, unit, wheelZoomFactor } from './reader-viewport'

describe('reader viewport', () => {
  it('clamps normalized coordinates', () => {
    expect([unit(-1), unit(0.6), unit(2), unit(NaN)]).toEqual([0, 0.6, 1, 0])
  })
  it('fits viewport navigation to the real image rather than its letterbox', () => {
    const wide = containedImageRect(3200, 400, 200, 282.8)
    expect(wide.x).toBe(0)
    expect(wide.w).toBe(1)
    expect(wide.h).toBeCloseTo(25 / 282.8)
    expect(wide.y).toBeCloseTo((1 - wide.h) / 2)
    const tall = containedImageRect(600, 3200, 200, 282.8)
    expect(tall.y).toBe(0)
    expect(tall.h).toBe(1)
    expect(tall.w).toBeCloseTo(282.8 * 600 / 3200 / 200)
    expect(containedImageRect(0, 400, 200, 282.8)).toEqual({ x: 0, y: 0, w: 0, h: 0 })
  })
  it('preserves zoom magnitude when wheel deltas coalesce', () => {
    expect(wheelZoomFactor(-600, 0)).toBeCloseTo(wheelZoomFactor(-120, 0) ** 5)
    expect(wheelZoomFactor(120, 0) * wheelZoomFactor(-120, 0)).toBeCloseTo(1)
    expect(wheelZoomFactor(-3, 1)).toBeCloseTo(1.2)
    expect(wheelZoomFactor(-1, 2)).toBeCloseTo(1.2)
  })
  it('does not turn twice during a continuous wheel burst', () => {
    const gate = createWheelTurnGate()
    expect(gate.allow(0)).toBe(true)
    for (let t = 50; t <= 800; t += 50) { expect(gate.allow(t)).toBe(false) }
    expect(gate.allow(1000)).toBe(true)
    gate.reset()
    expect(gate.allow(1001)).toBe(true)
  })
})
