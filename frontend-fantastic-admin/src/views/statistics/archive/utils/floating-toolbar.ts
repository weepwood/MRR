export interface ToolbarPosition { x: number, y: number }
export interface ToolbarBounds { left: number, top: number, right: number, bottom: number }
export const INLINE_TOOLBAR_POSITION_KEY = 'MRR-ADMIN:archive-inline-toolbar-position'
export const TOOLBAR_POSITION_KEY = 'MRR-ADMIN:archive-viewer-toolbar-position'
export function normalizePosition(value: unknown): ToolbarPosition | null {
  if (!value || typeof value !== 'object') { return null }
  const { x, y } = value as ToolbarPosition
  if (!Number.isFinite(x) || !Number.isFinite(y)) { return null }
  return { x: Math.max(0, Math.min(1, x)), y: Math.max(0, Math.min(1, y)) }
}
export function toolbarBounds(width: number, height: number, barWidth: number, barHeight: number): ToolbarBounds {
  const inset = width <= 720 ? 8 : 16
  return { left: inset, top: inset, right: Math.max(inset, width - barWidth - inset), bottom: Math.max(inset, height - barHeight - inset) }
}
export function toolbarPoint(position: ToolbarPosition, bounds: ToolbarBounds) {
  return { x: bounds.left + position.x * (bounds.right - bounds.left), y: bounds.top + position.y * (bounds.bottom - bounds.top) }
}
export function toolbarPosition(x: number, y: number, bounds: ToolbarBounds): ToolbarPosition {
  function axis(value: number, min: number, max: number) {
    const clamped = Math.min(max, Math.max(min, value))
    if (max === min) { return 0 }
    return (clamped - min) / (max - min)
  }
  return { x: axis(x, bounds.left, bounds.right), y: axis(y, bounds.top, bounds.bottom) }
}

export type ToolbarDirection = 'horizontal' | 'vertical'
export interface ToolbarPreferences {
  position: ToolbarPosition | null
  direction: ToolbarDirection
  collapsed: boolean
}
export function normalizeToolbarPreferences(value: unknown): ToolbarPreferences {
  const source = value && typeof value === 'object' ? value as Partial<ToolbarPreferences> : {}
  return {
    position: normalizePosition(source.position ?? value),
    direction: source.direction === 'vertical' ? 'vertical' : 'horizontal',
    collapsed: source.collapsed === true,
  }
}

export type ToolbarGripSide = 'left' | 'right' | 'top' | 'bottom'
/** Keep the external hit target inside the reading surface without moving the bar. */
export function toolbarGripSide(direction: ToolbarDirection, host: { width: number, height: number }, rect: { x: number, y: number, width: number, height: number }): ToolbarGripSide {
  const room: Record<ToolbarGripSide, number> = {
    left: rect.x,
    right: host.width - rect.x - rect.width,
    top: rect.y,
    bottom: host.height - rect.y - rect.height,
  }
  const order: ToolbarGripSide[] = direction === 'vertical' ? ['top', 'bottom', 'left', 'right'] : ['left', 'right', 'top', 'bottom']
  return order.find(side => room[side] >= (side === 'left' || side === 'right' ? 30 : 34))
    ?? order.reduce((best, side) => room[side] > room[best] ? side : best)
}
