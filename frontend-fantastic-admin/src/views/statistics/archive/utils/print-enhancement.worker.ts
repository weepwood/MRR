import type { PrintEnhancement } from './print-enhancement'
import { enhancePixels } from './print-enhancement'

globalThis.onmessage = (event: MessageEvent<{ buffer: ArrayBuffer, width: number, height: number, settings: PrintEnhancement }>) => {
  try {
    const { buffer, width, height, settings } = event.data
    enhancePixels(new Uint8ClampedArray(buffer), width, height, settings)
    globalThis.postMessage({ buffer }, { transfer: [buffer] })
  }
  catch (error) { globalThis.postMessage({ error: error instanceof Error ? error.message : '影像增强失败' }) }
}
