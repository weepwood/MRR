import type { InjectionKey, Ref } from 'vue'
import { inject, onBeforeUnmount, provide, ref, watch } from 'vue'

const holdCountKey: InjectionKey<Ref<number>> = Symbol('toolbar interactions')

// 分类列表会挂在 body 上，增强面板也在工具栏之外。让各自的打开状态决定何时允许收起。
export function keepToolbarOpen(when: () => boolean) {
  const count = inject(holdCountKey, null)
  if (!count) { return }
  watch(when, (active, _, onCleanup) => {
    if (!active) { return }
    count.value++
    onCleanup(() => { count.value-- })
  }, { immediate: true })
}

export function useToolbarAutoHide(
  autoHide: Ref<boolean>,
  collapsed: Ref<boolean>,
  dragging: Ref<boolean>,
  show: (visible: boolean) => void,
) {
  const holds = ref(0)
  provide(holdCountKey, holds)
  let bar: HTMLElement | null = null
  let hovered = false
  let input: 'keyboard' | 'mouse' | 'touch' = 'keyboard'
  let timer: ReturnType<typeof setTimeout> | undefined

  function cancel() {
    clearTimeout(timer)
  }
  function enter(event: PointerEvent) {
    if (event.pointerType !== 'mouse') { return }
    if (input === 'touch') { input = 'mouse' }
    hovered = true
    cancel()
    if (!autoHide.value || !collapsed.value || event.buttons) { return }
    // 路过入口不展开。等待期间点击仍由入口按钮处理。
    timer = setTimeout(() => {
      if (hovered && autoHide.value && collapsed.value && !dragging.value) { show(true) }
    }, 100)
  }
  function canHide() {
    return autoHide.value && !collapsed.value && !hovered && !holds.value && !dragging.value && input !== 'touch'
  }
  function scheduleHide() {
    if (!canHide()) { return }
    cancel()
    // 留出穿过拖动手柄与工具栏间隙的时间。
    timer = setTimeout(() => {
      if (!bar || !canHide()) { return }
      // 分类选择器的只读输入框即使用鼠标点击也会匹配 :focus-visible。
      if (input === 'keyboard' && bar.contains(document.activeElement)) { return }
      show(false)
    }, 220)
  }
  function leave(event: PointerEvent) {
    if (event.pointerType !== 'mouse') { return }
    hovered = false
    cancel()
    scheduleHide()
  }
  function pointerDown(event: PointerEvent) {
    if (!autoHide.value) { return }
    const inside = bar?.contains(event.target as Node)
    // 触屏点按后没有持续悬停，保留展开状态直到用户点到外部。
    input = inside && event.pointerType !== 'mouse' ? 'touch' : 'mouse'
    if (inside) { cancel(); return }
    hovered = false
    scheduleHide()
  }
  function keyDown(event: KeyboardEvent) {
    if (event.key === 'Tab' || bar?.contains(event.target as Node)) { input = 'keyboard' }
  }
  watch([holds, dragging], scheduleHide)
  function bindAutoHide(element: HTMLElement) {
    bar = element
    bar.addEventListener('pointerenter', enter)
    bar.addEventListener('pointerleave', leave)
    bar.addEventListener('focusout', scheduleHide)
    document.addEventListener('pointerdown', pointerDown, true)
    document.addEventListener('keydown', keyDown, true)
  }
  onBeforeUnmount(() => {
    cancel()
    bar?.removeEventListener('pointerenter', enter)
    bar?.removeEventListener('pointerleave', leave)
    bar?.removeEventListener('focusout', scheduleHide)
    document.removeEventListener('pointerdown', pointerDown, true)
    document.removeEventListener('keydown', keyDown, true)
    bar = null
  })
  return { bindAutoHide, cancelAutoHide: cancel }
}
