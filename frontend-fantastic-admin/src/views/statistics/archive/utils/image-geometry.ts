export type ImageShape = 'normal' | 'wide' | 'ultrawide' | 'tall'

export function classifyImage(width: number, height: number): ImageShape {
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) { return 'normal' }
  const ratio = width / height
  if (ratio > 3) { return 'ultrawide' }
  if (ratio > 1.5) { return 'wide' }
  if (ratio < 0.5) { return 'tall' }
  return 'normal'
}

export function isLongImage(shape: ImageShape) {
  return shape === 'ultrawide' || shape === 'tall'
}
