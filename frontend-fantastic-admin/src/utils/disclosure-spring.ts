export interface DisclosureSpringState {
  x: number
  v: number
}

/**
 * Critical damping; advance over actual elapsed time rather than truncating a long frame.
 *
 * ω = 27 puts a 46px panel through its main travel in ~120ms and reaches sub-pixel
 * distance by ~200ms. The value used to be 24, which reached 0.5px only at ~320ms —
 * the last 150ms moved less than 5px, so the close read as a stall before it snapped.
 */
export function advanceDisclosureSpring(state: DisclosureSpringState, target: number, dt: number): DisclosureSpringState {
  const omega = 27
  const y = state.x - target
  const b = state.v + omega * y
  const decay = Math.exp(-omega * dt)
  return { x: target + (y + b * dt) * decay, v: (state.v - omega * b * dt) * decay }
}
