import type { PrintEnhancement } from './print-enhancement'

export function enhanceInWorker(pixels: ImageData, settings: PrintEnhancement, signal: AbortSignal): Promise<ImageData> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) { reject(new DOMException('输出已取消', 'AbortError')); return }
    const worker = new Worker(new URL('./print-enhancement.worker.ts', import.meta.url), { type: 'module' })
    let settled = false
    let timer: ReturnType<typeof setTimeout>
    function abort() { finish(new DOMException('输出已取消', 'AbortError')) }
    function finish(error?: Error, buffer?: ArrayBuffer) {
      if (settled) { return }
      settled = true
      clearTimeout(timer)
      worker.terminate()
      signal.removeEventListener('abort', abort)
      if (error) { reject(error) }
      else if (buffer && buffer.byteLength === pixels.width * pixels.height * 4) { resolve(new ImageData(new Uint8ClampedArray(buffer), pixels.width, pixels.height)) }
      else { reject(new Error('影像增强返回数据无效')) }
    }
    timer = setTimeout(() => finish(new Error('影像增强超时')), 30000)
    signal.addEventListener('abort', abort, { once: true })
    worker.onmessage = event => event.data.error ? finish(new Error(event.data.error)) : finish(undefined, event.data.buffer)
    worker.onerror = () => finish(new Error('影像增强线程不可用，请恢复原图或更换浏览器'))
    worker.onmessageerror = () => finish(new Error('影像增强通信失败'))
    try {
      worker.postMessage({ buffer: pixels.data.buffer, width: pixels.width, height: pixels.height, settings: { ...settings } }, [pixels.data.buffer])
    }
    catch { finish(new Error('影像增强线程启动失败')) }
  })
}
