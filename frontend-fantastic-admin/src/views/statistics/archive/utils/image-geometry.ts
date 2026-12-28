export type ImageShape = 'normal' | 'wide' | 'ultrawide' | 'tall'

// 只认可当前视图里实际加载成功的原图，预取、缩略图和已经卸载的旧页都不能代替。
export function isLoadedImage(image: HTMLImageElement | null | undefined, src: string | undefined) {
  return !!src && !!image?.isConnected && image.getAttribute('src') === src
    && image.complete && image.naturalWidth > 0 && image.naturalHeight > 0
}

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
