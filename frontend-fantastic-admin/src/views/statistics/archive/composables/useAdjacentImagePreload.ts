import { onBeforeUnmount, watch } from 'vue'

/**
 * At most two speculative requests, only after the current image is ready.
 * Retain URL keys, not decoded image objects. Never fetch outside the list.
 */
export function useAdjacentImagePreload(urls: () => string[], index: () => number, enabled: () => boolean) {
  let timer: ReturnType<typeof setTimeout> | undefined
  const pending = new Map<string, HTMLImageElement>()
  const loaded = new Set<string>()
  function cancel() {
    clearTimeout(timer)
    for (const image of pending.values()) {
      image.onload = null
      image.onerror = null
      image.removeAttribute('src')
    }
    pending.clear()
  }
  function schedule() {
    cancel()
    if (document.hidden || !enabled()) { return }
    timer = setTimeout(() => {
      if (document.hidden || !enabled()) { return }
      const connection = (navigator as Navigator & { connection?: { saveData?: boolean, effectiveType?: string } }).connection
      if (connection?.saveData || connection?.effectiveType === '2g' || connection?.effectiveType === 'slow-2g') { return }
      const list = urls()
      const current = index()
      if (!list[current]) { return }
      for (const i of [current + 1, current - 1]) {
        const url = list[i]
        if (!url || url.startsWith('data:') || url === list[current] || loaded.has(url) || pending.has(url)) { continue }
        const img = new Image()
        pending.set(url, img)
        const release = (success: boolean) => {
          if (pending.get(url) !== img) { return }
          pending.delete(url)
          img.onload = null
          img.onerror = null
          if (!success) { return }
          loaded.add(url)
          if (loaded.size > 64) { loaded.delete(loaded.values().next().value!) }
        }
        img.onload = () => release(true)
        img.onerror = () => release(false)
        img.decoding = 'async'
        img.src = url
      }
    }, 180)
  }
  watch([urls, index, enabled], schedule, { flush: 'sync' })
  watch(urls, () => loaded.clear())
  document.addEventListener('visibilitychange', schedule)
  onBeforeUnmount(() => {
    document.removeEventListener('visibilitychange', schedule)
    cancel()
  })
  return schedule
}
