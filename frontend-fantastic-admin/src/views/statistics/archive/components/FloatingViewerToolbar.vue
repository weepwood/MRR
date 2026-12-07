<script setup lang="ts">
import type { ToolbarDirection, ToolbarPosition } from '../utils/floating-toolbar'
import { Minus, Plus, RefreshLeft } from '@element-plus/icons-vue'
import { PanelLeft, PanelTop } from 'lucide-vue-next'
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { isMotionEnabled } from '@/utils/motion-preference'
import { normalizeToolbarPreferences, TOOLBAR_POSITION_KEY, toolbarBounds, toolbarPoint, toolbarPosition } from '../utils/floating-toolbar'

const emit = defineEmits<{ collapse: [collapsed: boolean] }>()
const grip = ref<HTMLButtonElement | null>(null)
const dragging = ref(false)
const collapsed = ref(false)
const direction = ref<ToolbarDirection>('horizontal')
let inner: HTMLElement | null = null
let morph: Animation | undefined
let morphGeneration = 0
let host: HTMLElement | null = null
let bar: HTMLElement | null = null
let observer: ResizeObserver | undefined
let saved: ToolbarPosition | null = null
let drag: { id: number, x: number, y: number, left: number, top: number, prior: ToolbarPosition | null } | null = null

function bounds() {
  return toolbarBounds(host?.clientWidth ?? 0, host?.clientHeight ?? 0, bar?.offsetWidth ?? 0, bar?.offsetHeight ?? 0)
}
function defaultPosition(): ToolbarPosition {
  return { x: 0.5, y: (host?.clientWidth ?? 0) <= 720 ? 1 : 0 }
}
function layout() {
  if (!bar || !host || morph) { return }
  const point = toolbarPoint(saved ?? defaultPosition(), bounds())
  bar.style.left = `${point.x}px`
  bar.style.top = `${point.y}px`
  host.dispatchEvent(new Event('mrr-toolbar-position', { bubbles: true }))
}
function onResize() {
  cancelMorph()
  layout()
}
function persist() {
  try {
    if (!saved && !collapsed.value && direction.value === 'horizontal') { localStorage.removeItem(TOOLBAR_POSITION_KEY) }
    else { localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify({ position: saved, direction: direction.value, collapsed: collapsed.value })) }
  }
  catch { /* storage may be unavailable */ }
}
function unlockInterior() {
  inner?.style.removeProperty('width')
  inner?.style.removeProperty('min-width')
  inner?.style.removeProperty('height')
  bar?.classList.remove('is-toolbar-morphing')
}
function cancelMorph() {
  morphGeneration++
  morph?.cancel()
  morph = undefined
  unlockInterior()
}

async function changePresentation(change: () => void) {
  if (!bar || dragging.value) { return }
  // Read the actual in-flight geometry before cancelling. Rapid reversals
  // begin from the current rendered shell rather than a stale endpoint.
  const before = { left: bar.offsetLeft, top: bar.offsetTop, width: bar.offsetWidth, height: bar.offsetHeight }
  cancelMorph()
  const generation = morphGeneration
  change()
  persist()
  await nextTick()
  if (!bar || generation !== morphGeneration) { return }
  bar.classList.toggle('is-toolbar-vertical', direction.value === 'vertical')
  bar.classList.toggle('is-toolbar-collapsed', collapsed.value)
  layout()
  const after = { left: bar.offsetLeft, top: bar.offsetTop, width: bar.offsetWidth, height: bar.offsetHeight }
  if (!isMotionEnabled() || typeof bar.animate !== 'function' || !inner || !after.width || !after.height) { return }
  const token = getComputedStyle(bar).getPropertyValue('--mrr-motion-move').trim()
  const duration = token.endsWith('ms') ? Number.parseFloat(token) : Number.parseFloat(token) * 1000
  if (duration === 0) { return }

  // Freeze the target interior's dimensions. Otherwise animating the shell
  // makes flex children wrap at every frame and ResizeObserver repositions
  // the shell using those transient dimensions (visible flashing).
  const width = inner.offsetWidth
  const height = inner.offsetHeight
  inner.style.width = `${width}px`
  inner.style.minWidth = `${width}px`
  inner.style.height = `${height}px`
  bar.classList.add('is-toolbar-morphing')
  const frame = (geometry: typeof before) => ({
    left: `${geometry.left}px`,
    top: `${geometry.top}px`,
    width: `${geometry.width}px`,
    height: `${geometry.height}px`,
  })
  const animation = bar.animate([frame(before), frame(after)], {
    duration: Number.isFinite(duration) ? duration : 180,
    easing: 'cubic-bezier(0.2, 0.8, 0.2, 1)',
  })
  morph = animation
  animation.onfinish = () => {
    if (morph !== animation) { return }
    morph = undefined
    unlockInterior()
    layout()
  }
}
function toggleCollapsed() {
  void changePresentation(() => {
    collapsed.value = !collapsed.value
    emit('collapse', collapsed.value)
  })
}
function toggleDirection() {
  void changePresentation(() => {
    direction.value = direction.value === 'horizontal' ? 'vertical' : 'horizontal'
  })
}

function reset() {
  cancelMorph()
  saved = null
  persist()
  layout()
}
function start(event: PointerEvent) {
  if (!bar || !grip.value || event.button !== 0 || drag) { return }
  cancelMorph()
  event.preventDefault()
  grip.value.focus({ preventScroll: true })
  grip.value.setPointerCapture(event.pointerId)
  drag = { id: event.pointerId, x: event.clientX, y: event.clientY, left: bar.offsetLeft, top: bar.offsetTop, prior: saved }
  dragging.value = true
}
function move(event: PointerEvent) {
  if (!drag || drag.id !== event.pointerId) { return }
  saved = toolbarPosition(drag.left + event.clientX - drag.x, drag.top + event.clientY - drag.y, bounds())
  layout()
}
function end(event: PointerEvent, cancel = false) {
  if (!drag || event.pointerId !== drag.id) { return }
  if (cancel) { saved = drag.prior }
  else if (bar) { saved = toolbarPosition(bar.offsetLeft, bar.offsetTop, bounds(), true) }
  drag = null
  dragging.value = false
  if (!cancel) { persist() }
  layout()
}
function keyboard(event: KeyboardEvent) {
  if (event.key === 'Home') { event.preventDefault(); event.stopPropagation(); reset(); return }
  const delta = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[event.key]
  if (!delta || !bar) { return }
  event.preventDefault()
  event.stopPropagation()
  const step = event.shiftKey ? 64 : 16
  saved = toolbarPosition(bar.offsetLeft + delta[0] * step, bar.offsetTop + delta[1] * step, bounds())
  persist()
  layout()
}
onMounted(() => {
  bar = grip.value?.closest<HTMLElement>('.el-image-viewer__actions') ?? null
  host = bar?.closest<HTMLElement>('.el-image-viewer__wrapper') ?? null
  if (!bar || !host) { return }
  inner = bar.querySelector<HTMLElement>('.el-image-viewer__actions__inner')
  try {
    const preferences = normalizeToolbarPreferences(JSON.parse(localStorage.getItem(TOOLBAR_POSITION_KEY) || 'null'))
    saved = preferences.position
    direction.value = preferences.direction
    collapsed.value = preferences.collapsed
  }
  catch { saved = null }
  host.classList.add('mrr-unified-viewer')
  bar.classList.add('mrr-floating-viewer-toolbar')
  bar.classList.toggle('is-toolbar-vertical', direction.value === 'vertical')
  bar.classList.toggle('is-toolbar-collapsed', collapsed.value)
  void nextTick(layout)
  window.addEventListener('resize', onResize)
  if (typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(layout)
    observer.observe(bar)
    observer.observe(host)
  }
})
onBeforeUnmount(() => {
  cancelMorph()
  observer?.disconnect()
  window.removeEventListener('resize', onResize)
  host?.classList.remove('mrr-unified-viewer')
  bar?.classList.remove('mrr-floating-viewer-toolbar', 'is-toolbar-vertical', 'is-toolbar-collapsed')
  host?.dispatchEvent(new Event('mrr-toolbar-position', { bubbles: true }))
  bar?.style.removeProperty('left')
  bar?.style.removeProperty('top')
})
</script>

<template>
  <button ref="grip" type="button" class="viewer-toolbar-grip" :class="{ 'is-dragging': dragging }" title="拖动工具栏；方向键移动，Home 或双击复位" aria-label="移动全屏工具栏" @pointerdown.stop="start" @pointermove.stop="move" @pointerup.stop="end($event)" @pointercancel.stop="end($event, true)" @lostpointercapture="end($event, true)" @dblclick.stop.prevent="reset" @keydown="keyboard" @keydown.space.stop @keydown.enter.stop>
    <svg width="16" height="16" viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
      <circle v-for="i in 6" :key="i" :cx="(i % 2) * 6 + 5" :cy="Math.floor((i - 1) / 2) * 5 + 3" r="1.4" />
    </svg>
  </button>
  <div v-show="!collapsed" class="viewer-toolbar-content">
    <slot />
  </div>
  <button v-show="!collapsed" type="button" class="viewer-toolbar-direction" :title="direction === 'horizontal' ? '切换纵向工具栏' : '切换横向工具栏'" :aria-label="direction === 'horizontal' ? '切换纵向工具栏' : '切换横向工具栏'" @click.stop="toggleDirection" @keydown.space.stop @keydown.enter.stop>
    <component :is="direction === 'horizontal' ? PanelLeft : PanelTop" :size="16" />
  </button>
  <button v-show="!collapsed" type="button" class="viewer-toolbar-reset" title="恢复工具栏默认位置" aria-label="恢复工具栏默认位置" @click.stop="reset" @keydown.space.stop @keydown.enter.stop>
    <el-icon><RefreshLeft /></el-icon>
  </button>
  <button type="button" class="viewer-toolbar-collapse" :title="collapsed ? '展开工具栏' : '收起工具栏'" :aria-label="collapsed ? '展开工具栏' : '收起工具栏'" :aria-expanded="!collapsed" @click.stop="toggleCollapsed" @keydown.space.stop @keydown.enter.stop>
    <el-icon><component :is="collapsed ? Plus : Minus" /></el-icon>
  </button>
</template>

<style scoped>
.viewer-toolbar-content {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1);
  align-items: center;
  justify-content: center;
  min-width: 0;
  max-width: 100%;
}

.viewer-toolbar-grip,
.viewer-toolbar-reset,
.viewer-toolbar-direction,
.viewer-toolbar-collapse {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 32px;
  padding: 0;
  font-size: 16px;
  color: var(--text-secondary);
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.viewer-toolbar-grip {
  touch-action: none;
  cursor: grab;
}

.viewer-toolbar-grip.is-dragging {
  cursor: grabbing;
}

.viewer-toolbar-reset,
.viewer-toolbar-direction,
.viewer-toolbar-collapse {
  cursor: pointer;
}

.viewer-toolbar-grip:hover,
.viewer-toolbar-reset:hover,
.viewer-toolbar-direction:hover,
.viewer-toolbar-collapse:hover {
  color: var(--text-primary);
  background: var(--mrr-control-bg-hover);
}

.viewer-toolbar-grip:focus-visible,
.viewer-toolbar-reset:focus-visible,
.viewer-toolbar-direction:focus-visible,
.viewer-toolbar-collapse:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}
</style>
