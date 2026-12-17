import type { Ref } from 'vue'
import { useElementSize } from '@vueuse/core'
import { onScopeDispose, shallowRef, watch } from 'vue'

// Breakpoints can change the measured element's own height. Publish only the
// latest width in the next frame, outside the ResizeObserver delivery cycle.
export function useLayoutWidth(target: Readonly<Ref<HTMLElement | undefined>>) {
  const { width } = useElementSize(target)
  const layoutWidth = shallowRef(0)
  let frame: number | undefined
  watch(width, () => {
    if (frame !== undefined) { return }
    frame = requestAnimationFrame(() => {
      frame = undefined
      layoutWidth.value = width.value
    })
  })
  onScopeDispose(() => {
    if (frame !== undefined) { cancelAnimationFrame(frame) }
  })
  return layoutWidth
}
