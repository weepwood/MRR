import type { ObjectDirective, Ref } from 'vue'
import { useEventListener } from '@vueuse/core'
import { onBeforeUnmount } from 'vue'

// 低配模拟下，8 个并发会让宽屏等待多轮。限制后台加载，当前键盘目标可以直接开始。
const MAX_LOADING = 24
const RAPID_SCROLL_INTERVAL_MS = 100
const SCROLL_DELAY_MS = 50

// 没有相应硬件信息或缺少观察器时，不启用低配并发限制。
export function hasLimitedImageCapacity() {
  if (typeof IntersectionObserver === 'undefined' || typeof MutationObserver === 'undefined') { return false }
  const { hardwareConcurrency: cores, deviceMemory: memory } = navigator as Navigator & { deviceMemory?: number }
  return (cores > 0 && cores <= 4) || (memory != null && memory > 0 && memory <= 4)
}

// 每面墙独立持有等待中的节点。直接交给原图元素加载，不创建第二份 Image、画布或对象 URL。
export function useWallImageLoader(root: Ref<HTMLElement | null>, scheduled: () => boolean, limited: boolean): ObjectDirective<HTMLImageElement, string | undefined> {
  const waiting = new Map<HTMLImageElement, { src: string, after: number }>()
  const loading = new Set<HTMLImageElement>()
  let timer: number | undefined
  let disposed = false
  let scrollingUntil = 0
  let jumpUntil = 0
  let lastScroll = -Infinity
  let lastTop = 0
  let pageHeight = 0
  let lastPageDirection = 0
  let refillScheduled = false
  let settleFrame: number | undefined

  // scroll 会在同一帧的绘制回调前触发。再经过一个没有滚动的帧，就放行仍在视口的图。
  function settle() {
    settleFrame = undefined
    if (disposed) { return }
    scrollingUntil = 0
    jumpUntil = 0
    window.clearTimeout(timer)
    timer = undefined
    for (const item of waiting.values()) { item.after = 0 }
    drain()
  }

  function waitOneFrame() {
    settleFrame = requestAnimationFrame(settle)
  }

  useEventListener(root, 'scroll', () => {
    const scroller = root.value
    if (!scroller || !scheduled()) { return }
    const now = performance.now()
    const top = scroller.scrollTop
    const delta = top - lastTop
    lastTop = top
    const rapid = now - lastScroll < RAPID_SCROLL_INTERVAL_MS
    lastScroll = now
    const distance = Math.abs(delta)
    // 同一串滚动只在起点读取高度，避免连续帧反复读取布局。
    if (!rapid) { pageHeight = scroller.clientHeight }
    const largeStep = distance > pageHeight / 2
    if (!rapid && !largeStep) {
      lastPageDirection = 0
      return
    }
    const direction = limited && !rapid && distance <= pageHeight ? Math.sign(delta) : 0

    // 低配逐屏阅读时，上一批已完成且连续同向移动半屏到一屏，可在本帧更新卡片后补图。
    // 首次大幅移动、反向、跨屏跳转或连续快滚仍等一个静止帧，跳过短暂经过的原图。
    const reading = direction !== 0 && direction === lastPageDirection && !waiting.size && !loading.size
    lastPageDirection = direction
    scrollingUntil = now + SCROLL_DELAY_MS
    // 只在连续大步滚动时保护整批，覆盖掉帧时超过 50ms 的间隙。停滚帧仍可提前放行。
    // 键盘翻页的小步动画沿用逐图到期时间，不因后续滚动反复延长。
    jumpUntil = rapid && largeStep ? now + RAPID_SCROLL_INTERVAL_MS : 0
    if (settleFrame !== undefined) { cancelAnimationFrame(settleFrame) }
    settleFrame = requestAnimationFrame(reading ? settle : waitOneFrame)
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
      if (limited && loading.size >= MAX_LOADING) { return }
      const delay = Math.max(item.after, jumpUntil) - performance.now()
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
    if (settleFrame !== undefined) { cancelAnimationFrame(settleFrame) }
    window.clearTimeout(timer)
    waiting.clear()
    loading.forEach(release)
  })

  // 模板按原图地址设 key，换图一定会销毁旧节点。滚动中略过一闪而过的图片，首屏和当前图不等停滚。
  return {
    mounted(image, { value }) {
      if (!value || disposed) { return }
      if (!scheduled()) { image.setAttribute('src', value); return }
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
