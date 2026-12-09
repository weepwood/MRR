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
    const loaded = () => {
      if (active && probe.naturalWidth && probe.naturalHeight) {
        record(url, classifyImage(probe.naturalWidth, probe.naturalHeight))
      }
    }
    probe.onload = loaded
    probe.src = url
    if (probe.complete) { loaded() }
    onCleanup(() => {
      active = false
      probe.onload = null
    })
  })
}
