export interface ReaderViewport {
  scale: number
  original: boolean
  x: number
  y: number
}

export type ReaderViewportSession = Map<string, ReaderViewport>

export function unit(value: number) {
  return Math.max(0, Math.min(1, Number.isFinite(value) ? value : 0))
}

/** A wheel burst may turn at most once, even when inertia lasts >300 ms. */
export function createWheelTurnGate(quietMs = 160, minimumMs = 300) {
  let last = -Infinity
  let turned = -Infinity
  let blocked = false
  return {
    allow(now: number) {
      if (now - last >= quietMs && now - turned >= minimumMs) { blocked = false }
      last = now
      if (blocked) { return false }
      blocked = true
      turned = now
      return true
    },
    observe(now: number) {
      if (blocked && now - last < quietMs) { last = now }
    },
    reset() {
      last = -Infinity
      turned = -Infinity
      blocked = false
    },
  }
}
