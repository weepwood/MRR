import type { ObjectDirective, Ref } from 'vue'
import { useEventListener } from '@vueuse/core'
import { onBeforeUnmount } from 'vue'

// 低配模拟下，8 个并发会让宽屏等待多轮。限制后台加载，当前键盘目标可以直接开始。
const MAX_LOADING = 24
const RAPID_SCROLL_INTERVAL_MS = 100
const SCROLL_DELAY_MS = 50

// 没有硬件信息或无法追踪视口时沿用浏览器原生懒加载。
export function hasLimitedImageCapacity() {
  if (typeof IntersectionObserver === 'undefined' || typeof MutationObserver === 'undefined') { return false }
  const { hardwareConcurrency: cores, deviceMemory: memory } = navigator as Navigator & { deviceMemory?: number }
  return (cores > 0 && cores <= 4) || (memory != null && memory > 0 && memory <= 4)
}

// 每面墙独立持有等待中的节点。直接交给原图元素加载，不创建第二份 Image、画布或对象 URL。
export function useWallImageLoader(root: Ref<HTMLElement | null>, limited: () => boolean): ObjectDirective<HTMLImageElement, string | undefined> {
  const waiting = new Map<HTMLImageElement, { src: string, after: number }>()
  const loading = new Set<HTMLImageElement>()
  let timer: number | undefined
  let disposed = false
  let scrollingUntil = 0
  let lastScroll = -Infinity
  let refillScheduled = false

  useEventListener(root, 'scroll', () => {
    if (!limited()) { return }
    const now = performance.now()
    if (now - lastScroll < RAPID_SCROLL_INTERVAL_MS) { scrollingUntil = now + SCROLL_DELAY_MS }
    lastScroll = now
  }, { passive: true })

  function removeWaiting(image: HTMLImageElement) {
    if (waiting.delete(image) && !waiting.size && timer !== undefined) {
      window.clearTimeout(timer)
      timer = undefined
    }
  }

  function release(image: HTMLImageElement) {
    removeWaiting(image)
    if (!loading.delete(image)) { return }
    image.removeEventListener('load', finished)
    image.removeEventListener('error', finished)
  }

  function finished(event: Event) {
    release(event.currentTarget as HTMLImageElement)
    drain()
  }

  function start(image: HTMLImageElement, src: string) {
    removeWaiting(image)
    loading.add(image)
    image.addEventListener('load', finished)
    image.addEventListener('error', finished)
    image.setAttribute('src', src)
  }

  function drain() {
    if (disposed || timer !== undefined) { return }
    for (const [image, item] of waiting) {
      if (loading.size >= MAX_LOADING) { return }
      const delay = item.after - performance.now()
      if (delay > 0) {
        timer = window.setTimeout(() => {
          timer = undefined
          drain()
        }, Math.ceil(delay))
        return
      }
      start(image, item.src)
    }
  }

  onBeforeUnmount(() => {
    disposed = true
    window.clearTimeout(timer)
    waiting.clear()
    loading.forEach(release)
  })

  // 模板按原图地址设 key，换图一定会销毁旧节点。滚动中略过一闪而过的图片，首屏和当前图不等停滚。
  return {
    mounted(image, { value }) {
      if (!value || disposed) { return }
      if (!limited()) { image.setAttribute('src', value); return }
      if (image.closest('.archive-wall-card[aria-current="true"]')) { start(image, value); return }
      const now = performance.now()
      waiting.set(image, { src: value, after: now < scrollingUntil ? now + SCROLL_DELAY_MS : now })
      drain()
    },
    updated(image) {
      const item = waiting.get(image)
      if (item && image.closest('.archive-wall-card[aria-current="true"]')) { start(image, item.src) }
    },
    beforeUnmount(image) {
      release(image)
      if (!image.complete) { image.removeAttribute('src') }
      // Vue 会在同一轮移除多个卡片，等整批清理后再补位。
      if (waiting.size && !disposed && !refillScheduled) {
        refillScheduled = true
        queueMicrotask(() => {
          refillScheduled = false
          drain()
        })
      }
    },
  }
}
