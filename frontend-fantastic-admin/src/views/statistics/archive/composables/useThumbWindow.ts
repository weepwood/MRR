import type { Ref } from 'vue'
import { computed, ref, shallowRef, watch } from 'vue'

interface Geometry {
  height: number
  gap: number
  inset: number
  viewport: number
}

function measure(container: HTMLElement, width: number, cards: HTMLElement[]): Geometry | null {
  const viewport = container.clientHeight
  if (!viewport || cards.length < 2) { return null }
  const { rowGap, paddingTop } = getComputedStyle(container)
  const gap = Number.parseFloat(rowGap)
  const inset = Number.parseFloat(paddingTop)
  const first = cards[0].getBoundingClientRect()
  const { height } = first
  if (!height || height > viewport || !Number.isFinite(gap) || !Number.isFinite(inset)) { return null }
  for (const card of cards) {
    const rect = card === cards[0] ? first : card.getBoundingClientRect()
    if (rect.height !== height || Math.abs(rect.width - width) > 0.5) { return null }
  }
  // 使用实际的亚像素行高。逐行取整会在大档案末尾累积数百像素的偏移。
  return { height, gap, inset, viewport }
}

/** 固定单列的卡片窗口。原图仍由独立的 IntersectionObserver 控制。 */
export function useThumbWindow(
  root: Ref<HTMLElement | null>,
  eligible: () => boolean,
  width: Ref<number>,
  pageSize: Ref<number>,
  images: () => readonly unknown[],
) {
  const count = () => images().length
  const geometry = shallowRef<Geometry | null>(null)
  const first = ref(0)
  const focused = ref<number | null>(null)
  const step = computed(() => geometry.value ? geometry.value.height + geometry.value.gap : 0)
  const capacity = computed(() => step.value ? Math.ceil(geometry.value!.viewport / step.value) + 1 : 0)
  const span = computed(() => Math.min(count(), Math.max(pageSize.value, capacity.value + 6)))
  const indices = computed(() => {
    if (!geometry.value) { return [] }
    const start = Math.max(0, Math.min(count() - span.value, first.value))
    const result = Array.from({ length: span.value }, (_, offset) => start + offset)
    // 手动拖动滚动条不等于翻页。保留实际仍持有键盘焦点的卡片或复选框，直到焦点离开。
    const pin = focused.value
    if (pin !== null && pin >= 0 && pin < count()) {
      if (pin < start) { result.unshift(pin) }
      else if (pin >= start + span.value) { result.push(pin) }
    }
    return result
  })
  const style = computed(() => geometry.value
    ? { height: `${count() * step.value - geometry.value.gap}px` }
    : undefined)

  function sync(scrollTop: number) {
    if (!geometry.value) { return }
    const top = Math.max(0, Math.floor((scrollTop - geometry.value.inset) / step.value))
    const remaining = span.value - capacity.value
    // 留有上下余量时复用已挂载的节点，避免每滚动一像素都更新组件。
    if (top >= first.value + 2 && top <= first.value + remaining - 2 && first.value <= count() - span.value) { return }
    first.value = Math.max(0, Math.min(count() - span.value, top - Math.floor(remaining / 2)))
  }

  function reveal(index: number) {
    const container = root.value
    const layout = geometry.value
    if (!container || !layout || index < 0 || index >= count()) { return false }
    const top = layout.inset + index * step.value
    const bottom = top + layout.height
    if (top < container.scrollTop) { container.scrollTop = Math.floor(top) }
    else if (bottom > container.scrollTop + layout.viewport) { container.scrollTop = Math.ceil(bottom - layout.viewport) }
    sync(container.scrollTop)
    return true
  }

  // 在逐批加载和窗口模式之间切换时，首个下标可能不变，但旧卡片已被卸载。
  // 按更新后的窗口长度重新绑定，否则离屏节点的零尺寸会使刚恢复的窗口再次失效。
  const windowSize = computed(() => geometry.value ? span.value : 0)
  watch([root, eligible, width, images, count, pageSize, first, focused, windowSize], ([container, enabled], previous, onCleanup) => {
    if (!enabled || !container || typeof ResizeObserver === 'undefined') {
      geometry.value = null
      first.value = 0
      return
    }
    const cards = Array.from(container.querySelectorAll<HTMLElement>('.thumb-item'))
    let frame: number | undefined
    function refresh() {
      if (!container || root.value !== container) { return }
      const next = measure(container, width.value, cards)
      const old = geometry.value
      if (next?.height === old?.height && next?.gap === old?.gap && next?.inset === old?.inset && next?.viewport === old?.viewport) { return }
      geometry.value = next
      sync(container.scrollTop)
    }
    const observer = new ResizeObserver(() => {
      if (frame !== undefined) { return }
      frame = requestAnimationFrame(() => { frame = undefined; refresh() })
    })
    observer.observe(container)
    for (const card of cards) { observer.observe(card, { box: 'border-box' }) }
    onCleanup(() => {
      observer.disconnect()
      if (frame !== undefined) { cancelAnimationFrame(frame) }
    })
    // 只移动卡片窗口时沿用已验证的行高。新观察的卡片会收到初始尺寸通知，
    // 在下一帧核对变高和换列，避免刚插入节点就强制同步布局。
    const [oldRoot, , oldWidth, oldImages, oldCount, oldPageSize] = previous
    if (!geometry.value || container !== oldRoot || width.value !== oldWidth
      || images() !== oldImages || count() !== oldCount || pageSize.value !== oldPageSize) {
      refresh()
    }
  }, { immediate: true, flush: 'post' })

  return { geometry, step, style, indices, focused, sync, reveal }
}
