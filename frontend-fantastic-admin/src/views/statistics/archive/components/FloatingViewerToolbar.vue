<script setup lang="ts">
import type { ToolbarDirection, ToolbarGripSide, ToolbarPosition, ToolbarPreferences } from '../utils/floating-toolbar'
import { Plus } from '@element-plus/icons-vue'
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { isMotionEnabled } from '@/utils/motion-preference'
import { INLINE_TOOLBAR_POSITION_KEY, normalizeToolbarPreferences, TOOLBAR_POSITION_KEY, toolbarBounds, toolbarGripSide, toolbarPoint, toolbarPosition } from '../utils/floating-toolbar'
import { focusReadingSurface } from '../utils/reader-focus'
import { READER_PREFERENCES_CHANGED, readReaderPreferences, useToolbarAppearance } from '../utils/reader-settings'

const props = defineProps<{ inline?: boolean }>()
const emit = defineEmits<{ collapse: [collapsed: boolean] }>()
const grip = ref<HTMLButtonElement | null>(null)
const expandButton = ref<HTMLButtonElement | null>(null)
const dragging = ref(false)
const gripSide = ref<ToolbarGripSide>('left')
const collapsed = ref(false)
const direction = ref<ToolbarDirection>('horizontal')
const { surfaceStyle } = useToolbarAppearance()
let inner: HTMLElement | null = null
let morph: Animation | undefined
let morphGeneration = 0
let host: HTMLElement | null = null
let bar: HTMLElement | null = null
let observer: ResizeObserver | undefined
let saved: ToolbarPosition | null = null
let drag: { id: number, x: number, y: number, left: number, top: number } | null = null

function applyAppearance() {
  if (!bar) { return }
  for (const [key, value] of Object.entries(surfaceStyle.value)) { bar.style.setProperty(key, value) }
}
watch(surfaceStyle, applyAppearance)

function bounds() {
  return toolbarBounds(host?.clientWidth ?? 0, host?.clientHeight ?? 0, bar?.offsetWidth ?? 0, bar?.offsetHeight ?? 0)
}
function defaultPosition(): ToolbarPosition {
  return { x: 0.5, y: props.inline || (host?.clientWidth ?? 0) <= 720 ? 1 : 0 }
}
function layout() {
  if (!bar || !host || morph) { return }
  const point = toolbarPoint(saved ?? defaultPosition(), bounds())
  bar.style.left = `${point.x}px`
  bar.style.top = `${point.y}px`
  gripSide.value = toolbarGripSide(direction.value, { width: host.clientWidth, height: host.clientHeight }, {
    ...point,
    width: bar.offsetWidth,
    height: bar.offsetHeight,
  })
  host.dispatchEvent(new Event('mrr-toolbar-position', { bubbles: true }))
}
function onResize() {
  cancelMorph()
  layout()
}
function persist() {
  try {
    if (!saved && !collapsed.value && direction.value === 'horizontal') { localStorage.removeItem(props.inline ? INLINE_TOOLBAR_POSITION_KEY : TOOLBAR_POSITION_KEY) }
    else { localStorage.setItem(props.inline ? INLINE_TOOLBAR_POSITION_KEY : TOOLBAR_POSITION_KEY, JSON.stringify({ position: saved, direction: direction.value, collapsed: collapsed.value })) }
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
    void nextTick(() => {
      if (collapsed.value) { expandButton.value?.focus({ preventScroll: true }) }
      else { grip.value?.focus({ preventScroll: true }) }
    })
  })
}
function toggleDirection() {
  void changePresentation(() => {
    direction.value = direction.value === 'horizontal' ? 'vertical' : 'horizontal'
    const preferences = readReaderPreferences()
    try {
      localStorage.setItem(TOOLBAR_POSITION_KEY, JSON.stringify({ ...preferences.toolbar, direction: direction.value }))
      localStorage.setItem(INLINE_TOOLBAR_POSITION_KEY, JSON.stringify({ ...preferences.inlineToolbar, direction: direction.value }))
    }
    catch { /* storage unavailable */ }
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
  const point = toolbarPoint(saved ?? defaultPosition(), bounds())
  drag = { id: event.pointerId, x: event.clientX, y: event.clientY, left: point.x, top: point.y }
  dragging.value = true
  // Pointer dragging should leave reading shortcuts active. Focusing the
  // grip programmatically can inherit keyboard modality and keep it visible.
  if (host) { focusReadingSurface(host) }
  // Window capture listeners remain authoritative even if pointer capture is
  // unavailable or lost while crossing another element.
  try { grip.value.setPointerCapture(event.pointerId) }
  catch { /* pointer may no longer be active */ }
}
function updateDrag(event: PointerEvent) {
  if (!drag || drag.id !== event.pointerId) { return }
  saved = toolbarPosition(drag.left + event.clientX - drag.x, drag.top + event.clientY - drag.y, bounds())
  layout()
}
function finishDrag() {
  if (!drag) { return }
  const id = drag.id
  // Clear the session first: releasing capture can synchronously notify
  // other listeners. A late event must not undo the committed position.
  drag = null
  dragging.value = false
  persist()
  layout()
  try {
    if (grip.value?.hasPointerCapture(id)) { grip.value.releasePointerCapture(id) }
  }
  catch { /* capture already released */ }
}
function move(event: PointerEvent) {
  if (!drag || drag.id !== event.pointerId) { return }
  if (event.pointerType === 'mouse' && event.buttons === 0) {
    // Release outside the browser may not deliver pointerup. Preserve the
    // last observed drag point, not a subsequent hover position.
    finishDrag()
    return
  }
  updateDrag(event)
}
function end(event: PointerEvent) {
  if (!drag || drag.id !== event.pointerId) { return }
  // A fast move and release may be coalesced into a single final event.
  // Commit its coordinates even when no pointermove reached the handle.
  updateDrag(event)
  finishDrag()
}
function cancel(event: PointerEvent) {
  if (drag?.id === event.pointerId) { finishDrag() }
}
function visibilityChanged() {
  if (document.hidden) { finishDrag() }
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
function syncReaderPreferences(event: Event) {
  const patch = (event as CustomEvent<{ toolbar?: ToolbarPreferences, inlineToolbar?: ToolbarPreferences }>).detail
  const value = props.inline ? patch?.inlineToolbar : patch?.toolbar
  if (!value && !patch?.toolbar) { return }
  cancelMorph()
  if (value) { saved = value.position; collapsed.value = value.collapsed }
  direction.value = patch.toolbar?.direction ?? value?.direction ?? direction.value
  bar?.classList.toggle('is-toolbar-vertical', direction.value === 'vertical')
  bar?.classList.toggle('is-toolbar-collapsed', collapsed.value)
  void nextTick(layout)
}
onMounted(() => {
  window.addEventListener(READER_PREFERENCES_CHANGED, syncReaderPreferences)
  bar = grip.value?.closest<HTMLElement>('.el-image-viewer__actions') ?? null
  host = bar?.closest<HTMLElement>(props.inline ? '.preview-panel' : '.el-image-viewer__wrapper') ?? null
  if (!bar || !host) { return }
  inner = bar.querySelector<HTMLElement>('.el-image-viewer__actions__inner')
  try {
    const preferences = normalizeToolbarPreferences(JSON.parse(localStorage.getItem(props.inline ? INLINE_TOOLBAR_POSITION_KEY : TOOLBAR_POSITION_KEY) || 'null'))
    saved = preferences.position
    direction.value = readReaderPreferences().toolbar.direction
    collapsed.value = preferences.collapsed
  }
  catch { saved = null }
  if (!props.inline) { host.classList.add('mrr-unified-viewer', 'mrr-focus-surface') }
  bar.classList.add('mrr-floating-viewer-toolbar')
  applyAppearance()
  bar.classList.toggle('is-toolbar-vertical', direction.value === 'vertical')
  bar.classList.toggle('is-toolbar-collapsed', collapsed.value)
  void nextTick(layout)
  window.addEventListener('resize', onResize)
  window.addEventListener('pointermove', move, true)
  window.addEventListener('pointerup', end, true)
  window.addEventListener('pointercancel', cancel, true)
  window.addEventListener('blur', finishDrag)
  document.addEventListener('visibilitychange', visibilityChanged)
  if (typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(layout)
    observer.observe(bar)
    observer.observe(host)
  }
})
onBeforeUnmount(() => {
  window.removeEventListener(READER_PREFERENCES_CHANGED, syncReaderPreferences)
  finishDrag()
  cancelMorph()
  observer?.disconnect()
  window.removeEventListener('resize', onResize)
  window.removeEventListener('pointermove', move, true)
  window.removeEventListener('pointerup', end, true)
  window.removeEventListener('pointercancel', cancel, true)
  window.removeEventListener('blur', finishDrag)
  document.removeEventListener('visibilitychange', visibilityChanged)
  if (!props.inline) { host?.classList.remove('mrr-unified-viewer', 'mrr-focus-surface') }
  bar?.classList.remove('mrr-floating-viewer-toolbar', 'is-toolbar-vertical', 'is-toolbar-collapsed')
  host?.dispatchEvent(new Event('mrr-toolbar-position', { bubbles: true }))
  bar?.style.removeProperty('left')
  bar?.style.removeProperty('top')
  bar?.style.removeProperty('--reader-surface-alpha')
  bar?.style.removeProperty('--reader-surface-filter')
})
</script>

<template>
  <button ref="grip" type="button" class="viewer-toolbar-grip" :class="[`grip-${gripSide}`, { 'is-dragging': dragging }]" title="拖动工具栏；方向键移动，Home 复位" :aria-label="props.inline ? '移动阅读工具栏' : '移动全屏工具栏'" @pointerdown.stop="start" @keydown="keyboard" @keydown.space.stop @keydown.enter.stop>
    <svg width="16" height="16" viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
      <circle v-for="i in 6" :key="i" :cx="(i % 2) * 6 + 5" :cy="Math.floor((i - 1) / 2) * 5 + 3" r="1.4" />
    </svg>
  </button>
  <div v-show="!collapsed" class="viewer-toolbar-content">
    <slot :direction="direction" :collapsed="collapsed" :reset-position="reset" :toggle-direction="toggleDirection" :toggle-collapsed="toggleCollapsed" />
  </div>
  <button v-if="collapsed" ref="expandButton" type="button" class="viewer-toolbar-collapse" title="展开工具栏" aria-label="展开工具栏" :aria-expanded="false" @click.stop="toggleCollapsed" @keydown.space.stop @keydown.enter.stop>
    <el-icon><Plus /></el-icon>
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
  position: absolute;
  z-index: 1;
  touch-action: none;
  cursor: grab;
  opacity: 0;
  transition: opacity var(--mrr-motion-feedback) var(--mrr-ease-out);
}

@media (prefers-reduced-motion: reduce) {
  .viewer-toolbar-grip {
    transition: none;
  }
}

.viewer-toolbar-grip.grip-left {
  top: 50%;
  right: calc(100% + 2px);
  transform: translateY(-50%);
}

.viewer-toolbar-grip.grip-right {
  top: 50%;
  left: calc(100% + 2px);
  transform: translateY(-50%);
}

.viewer-toolbar-grip.grip-top {
  bottom: calc(100% + 2px);
  left: 50%;
  transform: translateX(-50%);
}

.viewer-toolbar-grip.grip-bottom {
  top: calc(100% + 2px);
  left: 50%;
  transform: translateX(-50%);
}

.viewer-toolbar-grip:hover,
.viewer-toolbar-grip:focus-visible,
.viewer-toolbar-grip.is-dragging {
  opacity: 1;
}

.viewer-toolbar-grip.is-dragging {
  cursor: grabbing;
  transition: none;
}

@media (hover: none) {
  .viewer-toolbar-grip {
    opacity: 1;
  }
}

.viewer-toolbar-collapse {
  cursor: pointer;
}

.viewer-toolbar-grip:hover,
.viewer-toolbar-grip:focus-visible,
.viewer-toolbar-grip.is-dragging {
  color: var(--text-primary);
  background: var(--mrr-popover);
  box-shadow: var(--mrr-shadow-xs);
}

@supports (backdrop-filter: blur(1px)) {
  .viewer-toolbar-grip:hover,
  .viewer-toolbar-grip:focus-visible,
  .viewer-toolbar-grip.is-dragging {
    background: hsl(var(--popover) / var(--reader-surface-alpha, 0.82));
    backdrop-filter: var(--reader-surface-filter, blur(14px));
  }
}

@media (forced-colors: active), (prefers-reduced-transparency: reduce) {
  .viewer-toolbar-grip:hover,
  .viewer-toolbar-grip:focus-visible,
  .viewer-toolbar-grip.is-dragging {
    background: var(--mrr-popover);
    backdrop-filter: none;
  }
}

.viewer-toolbar-collapse:hover {
  color: var(--text-primary);
  background: var(--reader-hover-fill, var(--mrr-control-bg-hover));
}

.viewer-toolbar-grip:focus-visible,
.viewer-toolbar-collapse:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}
</style>
