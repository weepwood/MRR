import type { ComponentPublicInstance, Ref } from 'vue'
import { useResizeObserver } from '@vueuse/core'
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

export function useContinuousPageTracking(
  props: { index: number, previewList: string[] },
  isScrolling: () => boolean,
  isImageViewerOpen: Ref<boolean>,
  select: (index: number) => void,
) {
  const previewScroller = ref<HTMLElement | null>(null)
  const pageStack = ref<HTMLElement | null>(null)
  const pageRefs = ref<(HTMLElement | null)[]>([])
  function setPageRef(index: number, element: Element | ComponentPublicInstance | null) {
    pageRefs.value[index] = element instanceof HTMLElement ? element : null
  }
  let scrollFrame: number | null = null
  let scrollGeneration = 0
  let programmaticTop: number | null = null
  /* Scroll-origin updates never seek back into the reading surface. */
  let scrollDrivenIndex: number | null = null

  function cancelScrollFrame() {
    if (scrollFrame !== null) {
      cancelAnimationFrame(scrollFrame)
      scrollFrame = null
    }
  }

  // 原图替换占位页或失败页时，前面任一页都可能改变目标位置。
  // 只观察阅读区和整列高度。用户已滚动时，即使滚动帧还没执行，也不抢回位置。
  const { isSupported } = useResizeObserver([previewScroller, pageStack], () => {
    const container = previewScroller.value
    if (programmaticTop === null || !container || !isScrolling() || props.index === 0 || isImageViewerOpen.value) { return }
    if (Math.abs(container.scrollTop - programmaticTop) < 1) { syncCurrentPage(props.index) }
  })

  function syncCurrentPage(index: number) {
    const container = previewScroller.value
    const target = pageRefs.value[index]
    if (!container || !target || !container.contains(target)) {
      return
    }
    cancelScrollFrame()
    const top = container.scrollTop + target.getBoundingClientRect().top
      - container.getBoundingClientRect().top - container.clientTop
      - (container.clientHeight - target.clientHeight) / 2
    // Explicit navigation is a seek, not a sequence of intermediate selections.
    // Only this scroll container moves; never scroll an ancestor page.
    // 指定页定位期间由阅读器保持目标，避免浏览器把上一页选作滚动锚点。
    container.style.overflowAnchor = index > 0 && isSupported.value ? 'none' : ''
    container.scrollTop = Math.max(0, top)
    programmaticTop = container.scrollTop
  }

  function readVisibleIndex(container: HTMLElement) {
    const center = container.getBoundingClientRect().top + container.clientTop + container.clientHeight / 2
    // Articles are vertically ordered. Find the first bottom edge after the
    // reading line in O(log n), including images taller than the viewport.
    let low = 0
    let high = props.previewList.length - 1
    while (low < high) {
      const middle = Math.floor((low + high) / 2)
      const page = pageRefs.value[middle]
      if (!page) { return null }
      if (page.getBoundingClientRect().bottom < center) { low = middle + 1 }
      else { high = middle }
    }
    const page = pageRefs.value[low]
    if (!page || !container.contains(page)) { return null }
    const previous = pageRefs.value[low - 1]
    // In the inter-page gap, use the nearest edge.
    if (previous && center < page.getBoundingClientRect().top
      && center - previous.getBoundingClientRect().bottom < page.getBoundingClientRect().top - center) {
      return low - 1
    }
    return low
  }

  function scheduleVisiblePage() {
    const container = previewScroller.value
    // Images can render before patient metadata settles. Do not drop a scroll
    // event on an already rendered list: the parent fences URL updates by lookup
    // generation and image-array identity. List replacement cancels queued frames.
    if (!isScrolling() || !container || !props.previewList.length || isImageViewerOpen.value || scrollFrame !== null) {
      return
    }
    const generation = scrollGeneration
    scrollFrame = requestAnimationFrame(() => {
      scrollFrame = null
      if (generation !== scrollGeneration || container !== previewScroller.value || !isScrolling() || isImageViewerOpen.value) { return }
      if (programmaticTop !== null) {
        if (Math.abs(container.scrollTop - programmaticTop) < 1) { return }
        programmaticTop = null
        container.style.overflowAnchor = ''
      }
      const index = readVisibleIndex(container)
      if (index !== null && index !== props.index) {
        scrollDrivenIndex = index
        select(index)
      }
    })
  }

  function resetScrollTracking() {
    const generation = ++scrollGeneration
    cancelScrollFrame()
    scrollDrivenIndex = null
    programmaticTop = null
    nextTick(() => {
      if (generation === scrollGeneration && isScrolling()) {
        syncCurrentPage(props.index)
      }
    })
  }

  watch(() => props.index, (index) => {
    const fromScroll = scrollDrivenIndex === index
    scrollDrivenIndex = null
    if (isScrolling() && !fromScroll) {
      nextTick(() => syncCurrentPage(index))
    }
  })
  watch(() => props.previewList, (urls) => { pageRefs.value.length = urls.length })
  watch([isScrolling, () => props.previewList, previewScroller], resetScrollTracking, { flush: 'post' })
  watch(isImageViewerOpen, (open) => {
    if (open) { cancelScrollFrame() }
  }, { flush: 'sync' })

  onMounted(resetScrollTracking)

  onBeforeUnmount(() => {
    scrollGeneration++
    cancelScrollFrame()
  })
  return { previewScroller, pageStack, pageRefs, setPageRef, scheduleVisiblePage }
}
