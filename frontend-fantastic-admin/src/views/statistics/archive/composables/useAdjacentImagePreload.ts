import { onBeforeUnmount, watch } from 'vue'

/**
 * At most two speculative requests, only after the current image is ready.
 * Retain URL keys, not decoded image objects. Never fetch outside the list.
 */
export function useAdjacentImagePreload(urls: () => string[], index: () => number, enabled: () => boolean) {
  let timer: ReturnType<typeof setTimeout> | undefined
  const pending = new Map<string, HTMLImageElement>()
  const attempted = new Set<string>()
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
    if (!enabled()) { return }
    timer = setTimeout(() => {
      if (!enabled()) { return }
      const connection = (navigator as Navigator & { connection?: { saveData?: boolean, effectiveType?: string } }).connection
      if (connection?.saveData || connection?.effectiveType === '2g' || connection?.effectiveType === 'slow-2g') { return }
      const list = urls()
      for (const i of [index() + 1, index() - 1]) {
        const url = list[i]
        if (!url || url.startsWith('data:') || attempted.has(url)) { continue }
        const img = new Image()
        attempted.add(url)
        if (attempted.size > 64) { attempted.delete(attempted.values().next().value!) }
        pending.set(url, img)
        const release = () => { if (pending.get(url) === img) { pending.delete(url) } }
        img.onload = release
        img.onerror = release
        img.src = url
      }
    }, 180)
  }
  watch([urls, index, enabled], schedule)
  watch(urls, () => attempted.clear())
  onBeforeUnmount(cancel)
  return schedule
}
