export interface ReaderDisplay {
  brightness: number
  contrast: number
  grayscale: boolean
  invert: boolean
}

export function defaultReaderDisplay(): ReaderDisplay {
  return { brightness: 100, contrast: 100, grayscale: false, invert: false }
}

export function readerFilter(settings: ReaderDisplay, original = false) {
  const bounded = (value: number) => Math.max(50, Math.min(150, Number.isFinite(value) ? value : 100))
  const brightness = bounded(settings.brightness)
  const contrast = bounded(settings.contrast)
  if (original || (brightness === 100 && contrast === 100 && !settings.grayscale && !settings.invert)) { return 'none' }
  return `brightness(${brightness}%) contrast(${contrast}%) grayscale(${settings.grayscale ? 1 : 0}) invert(${settings.invert ? 1 : 0})`
}

/** Geometry of a magnified copy of a transformed image. Do not sample pixels. */
export function magnifierGeometry(rect: Pick<DOMRect, 'left' | 'top' | 'width' | 'height'>, layout: { width: number, height: number }, point: { x: number, y: number }, size: number, factor: number) {
  const width = layout.width * factor
  const height = layout.height * factor
  return {
    width,
    height,
    left: size / 2 + (rect.left + rect.width / 2 - point.x) * factor - width / 2,
    top: size / 2 + (rect.top + rect.height / 2 - point.y) * factor - height / 2,
  }
}
