import type { InjectionKey, Ref } from 'vue'

export interface ReaderViewport {
  scale: number
  original: boolean
  fitted?: boolean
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

export const viewportNavigationKey: InjectionKey<Ref<ViewportNavigation | null>> = Symbol('archive-viewport-navigation')

export interface ViewportNavigation {
  src: string
  width: number
  height: number
  x: number
  y: number
  w: number
  h: number
}

/** Normalized rectangle occupied by a contained image, excluding letterbox space. */
export function containedImageRect(width: number, height: number, boxWidth: number, boxHeight: number) {
  if (!(width > 0 && height > 0 && boxWidth > 0 && boxHeight > 0)) { return { x: 0, y: 0, w: 0, h: 0 } }
  const scale = Math.min(boxWidth / width, boxHeight / height)
  const w = width * scale / boxWidth
  const h = height * scale / boxHeight
  return { x: (1 - w) / 2, y: (1 - h) / 2, w, h }
}

/** Wheel events may be coalesced; scale by displacement, not event count. */
export function wheelZoomFactor(delta: number, mode: number) {
  const steps = delta / (mode === 1 ? 3 : mode === 2 ? 1 : 120)
  return 1.2 ** -Math.max(-12, Math.min(12, steps))
}
