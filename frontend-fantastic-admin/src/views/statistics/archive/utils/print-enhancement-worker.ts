import type { PrintEnhancement } from './print-enhancement'

/** 单次打印计划内逐张处理，只允许一个在途请求。计划结束或被替换时销毁线程。 */
export function createEnhancementWorker() {
  const worker = new Worker(new URL('./print-enhancement.worker.ts', import.meta.url), { type: 'module' })

  function enhance(pixels: ImageData, settings: PrintEnhancement, signal: AbortSignal): Promise<ImageData> {
    return new Promise((resolve, reject) => {
      if (signal.aborted) { reject(new DOMException('输出已取消', 'AbortError')); return }
      if (worker.onmessage) { reject(new Error('上一张影像仍在处理中')); return }
      const { width, height } = pixels
      function abort() { finish(new DOMException('输出已取消', 'AbortError')) }
      const timer = setTimeout(() => finish(new Error('影像增强超时')), 30000)
      function finish(error?: Error, buffer?: ArrayBuffer) {
        clearTimeout(timer)
        worker.onmessage = null
        worker.onerror = null
        worker.onmessageerror = null
        signal.removeEventListener('abort', abort)
        if (error) { reject(error) }
        else if (buffer instanceof ArrayBuffer && buffer.byteLength === width * height * 4) { resolve(new ImageData(new Uint8ClampedArray(buffer), width, height)) }
        else { reject(new Error('影像增强返回数据无效')) }
      }
      signal.addEventListener('abort', abort, { once: true })
      worker.onmessage = event => event.data?.error ? finish(new Error(event.data.error)) : finish(undefined, event.data?.buffer)
      worker.onerror = () => finish(new Error('影像增强线程不可用，请恢复原图或更换浏览器'))
      worker.onmessageerror = () => finish(new Error('影像增强通信失败'))
      try {
        worker.postMessage({ buffer: pixels.data.buffer, width, height, settings: { ...settings } }, [pixels.data.buffer])
      }
      catch { finish(new Error('影像增强线程启动失败')) }
    })
  }
  return { enhance, terminate: () => worker.terminate() }
}
