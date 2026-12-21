import type { ImageShape } from '../utils/image-geometry'
import { watch } from 'vue'
import { classifyImage } from '../utils/image-geometry'

/**
 * Only probe the active full-screen image if its original geometry is not
 * already known. Ignore asynchronous completions from a prior page/lookup.
 */
export function useViewerImageShape(source: () => string | undefined, known: (url: string) => boolean, record: (url: string, shape: ImageShape) => void) {
  watch(source, (url, _, onCleanup) => {
    if (!url || known(url)) { return }
    const probe = new Image()
    let active = true
    function release() {
      active = false
      probe.onload = null
      probe.onerror = null
      probe.removeAttribute('src')
    }
    const loaded = () => {
      if (!active) { return }
      const { naturalWidth, naturalHeight } = probe
      release()
      if (naturalWidth && naturalHeight) {
        record(url, classifyImage(naturalWidth, naturalHeight))
      }
    }
    onCleanup(() => { if (active) { release() } })
    probe.onload = loaded
    probe.onerror = release
    probe.decoding = 'async'
    probe.src = url
    if (probe.complete) { loaded() }
  })
}
