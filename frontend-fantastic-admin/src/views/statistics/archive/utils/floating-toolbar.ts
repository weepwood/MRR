export interface ToolbarPosition { x: number, y: number }
export interface ToolbarBounds { left: number, top: number, right: number, bottom: number }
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
