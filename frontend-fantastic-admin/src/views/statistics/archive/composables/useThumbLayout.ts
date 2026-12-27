import type { Ref } from 'vue'
import type { ViewMode } from '../types'
import { computed, ref, watch } from 'vue'
import { LARGE_ARCHIVE_THRESHOLD } from '../constants'
import { useThumbWindow } from './useThumbWindow'

const SCROLL_LOAD_THRESHOLD = 80

export function useThumbLayout(
  thumbsContainer: Ref<HTMLElement | null>,
  viewMode: Ref<ViewMode>,
  preferredWidth: Ref<number>,
  preloadCount: Ref<number>,
  images: () => readonly unknown[],
) {
  const imageCount = () => images().length
  const thumbColumns = ref(1)
  const thumbItemWidth = ref(preferredWidth.value)
  const pageSize = ref(preloadCount.value)
  const visibleCount = ref(Math.min(imageCount(), preloadCount.value))

  const isVirtual = computed(() => viewMode.value === 'list' && imageCount() >= LARGE_ARCHIVE_THRESHOLD)

  const rows = useThumbWindow(
    thumbsContainer,
    () => viewMode.value === 'thumb' && thumbColumns.value === 1 && imageCount() >= LARGE_ARCHIVE_THRESHOLD,
    thumbItemWidth,
    pageSize,
    images,
  )

  function updatePageSize(nextPageSize: number): void {
    pageSize.value = Math.max(1, nextPageSize)
    visibleCount.value = Math.min(imageCount(), Math.max(visibleCount.value, pageSize.value, preloadCount.value))
  }

  function calc(): void {
    const container = thumbsContainer.value
    if (!container) {
      thumbColumns.value = 1
      return
    }

    const style = getComputedStyle(container)
    const padding = (Number.parseFloat(style.paddingLeft) || 0) + (Number.parseFloat(style.paddingRight) || 0)
    const gap = Number.parseFloat(style.columnGap) || 0
    const containerWidth = Math.max(1, container.clientWidth - padding)
    if (viewMode.value === 'list') {
      thumbColumns.value = 1
      thumbItemWidth.value = containerWidth
      updatePageSize(Math.max(40, preloadCount.value))
      return
    }

    const targetWidth = Math.min(480, Math.max(160, preferredWidth.value))
    const idealCols = Math.max(1, Math.floor((containerWidth + gap) / (targetWidth + gap)))
    const actualItemWidth = Math.max(1, Math.floor((containerWidth - (idealCols - 1) * gap) / idealCols))
    thumbItemWidth.value = actualItemWidth
    thumbColumns.value = idealCols

    const estimatedItemHeight = actualItemWidth + 52
    const visibleRows = Math.ceil(container.clientHeight / estimatedItemHeight)
    updatePageSize(Math.max(preloadCount.value, thumbColumns.value * Math.max(2, visibleRows + 1)))
  }

  function resetVisible(): void {
    visibleCount.value = Math.min(imageCount(), pageSize.value)
  }

  function loadMore(): void {
    visibleCount.value = Math.min(imageCount(), visibleCount.value + pageSize.value)
  }

  function onScroll(): void {
    const el = thumbsContainer.value
    if (el && rows.geometry.value) {
      rows.sync(el.scrollTop)
      return
    }
    if (!el || isVirtual.value || visibleCount.value >= imageCount()) {
      return
    }
    if (el.scrollTop + el.clientHeight >= el.scrollHeight - SCROLL_LOAD_THRESHOLD) {
      loadMore()
    }
  }

  // 引用可能在卸载钩子前清空。清理时始终解绑原先注册的容器。
  watch(thumbsContainer, (container, _, onCleanup) => {
    if (!container) { return }
    // 改变列宽会让单列窗口重新测量并绑定卡片。等本轮尺寸通知全部结束再更新布局。
    let frame: number | undefined
    const observer = typeof ResizeObserver === 'undefined'
      ? null
      : new ResizeObserver(() => {
          if (frame !== undefined) { return }
          frame = requestAnimationFrame(() => {
            frame = undefined
            if (thumbsContainer.value === container) { calc() }
          })
        })
    if (observer) { observer.observe(container) }
    else { window.addEventListener('resize', calc) }
    container.addEventListener('scroll', onScroll, { passive: true })
    onCleanup(() => {
      container.removeEventListener('scroll', onScroll)
      if (frame !== undefined) { cancelAnimationFrame(frame) }
      if (observer) { observer.disconnect() }
      else { window.removeEventListener('resize', calc) }
    })
    calc()
  }, { flush: 'post', immediate: true })

  watch(imageCount, () => updatePageSize(pageSize.value))
  watch([viewMode, preferredWidth, preloadCount], () => {
    calc()
    resetVisible()
  }, { flush: 'post' })

  return {
    rows,
    isVirtual,
    thumbColumns,
    thumbItemWidth,
    pageSize,
    visibleCount,
    resetVisible,
    loadMore,
    onScroll,
  }
}
