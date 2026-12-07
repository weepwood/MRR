import { describe, expect, it } from 'vitest'
import { createWheelTurnGate, unit } from './reader-viewport'

describe('reader viewport', () => {
  it('clamps normalized coordinates', () => {
    expect([unit(-1), unit(0.6), unit(2), unit(NaN)]).toEqual([0, 0.6, 1, 0])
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
