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
export function toolbarPosition(x: number, y: number, bounds: ToolbarBounds, snap = false): ToolbarPosition {
  function axis(value: number, min: number, max: number, anchors: number[]) {
    const clamped = Math.min(max, Math.max(min, value))
    if (max === min) { return 0 }
    const near = snap ? anchors.find(anchor => Math.abs(min + anchor * (max - min) - clamped) <= 18) : undefined
    return near ?? (clamped - min) / (max - min)
  }
  return { x: axis(x, bounds.left, bounds.right, [0, 0.5, 1]), y: axis(y, bounds.top, bounds.bottom, [0, 1]) }
}

/**
 * Move the fixed business strip only when its default rectangle intersects
 * the freely positioned reading toolbar. Restore it immediately otherwise.
 */
export function businessToolbarLift(
  reader: ToolbarBounds,
  business: ToolbarBounds,
  inset: number,
  gap = 8,
) {
  const overlaps = reader.left < business.right + gap && reader.right > business.left - gap
    && reader.top < business.bottom + gap && reader.bottom > business.top - gap
  return overlaps ? Math.min(Math.max(0, business.top - inset), Math.max(0, business.bottom - reader.top + gap)) : 0
}
