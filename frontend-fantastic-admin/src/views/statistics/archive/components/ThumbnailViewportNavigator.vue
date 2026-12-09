<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'
import { containedImageRect, unit, viewportNavigationKey } from '../utils/reader-viewport'

const props = defineProps<{ src: string }>()
const emit = defineEmits<{ seek: [x: number, y: number] }>()
const root = ref<HTMLElement | null>(null)
const source = inject(viewportNavigationKey, ref(null))
const navigation = computed(() => source.value?.src === props.src ? source.value : null)
const visible = computed(() => !!navigation.value && (navigation.value.w < 0.999 || navigation.value.h < 0.999))
let pointer: number | null = null
let offsetX = 0
let offsetY = 0
const imageRect = computed(() => containedImageRect(navigation.value?.width ?? 0, navigation.value?.height ?? 0, 1, 1.414))
function style(rect: { x: number, y: number, w: number, h: number }) {
  return { left: `${rect.x * 100}%`, top: `${rect.y * 100}%`, width: `${rect.w * 100}%`, height: `${rect.h * 100}%` }
}
function point(event: PointerEvent) {
  const rect = root.value?.getBoundingClientRect()
  if (!rect?.width || !rect.height) { return null }
  return { x: (event.clientX - rect.left) / rect.width, y: (event.clientY - rect.top) / rect.height }
}
function start(event: PointerEvent) {
  if (pointer !== null || event.button !== 0 || event.shiftKey || event.ctrlKey || event.metaKey || event.altKey) { return }
  const p = point(event)
  if (!p) { return }
  event.preventDefault()
  event.stopPropagation()
  const n = navigation.value
  if (!n) { return }
  const inside = p.x >= n.x && p.x <= n.x + n.w && p.y >= n.y && p.y <= n.y + n.h
  offsetX = inside ? p.x - (n.x + n.w / 2) : 0
  offsetY = inside ? p.y - (n.y + n.h / 2) : 0
  pointer = event.pointerId
  root.value?.focus({ preventScroll: true })
  try { root.value?.setPointerCapture(pointer) }
  catch { /* capture not available */ }
  emit('seek', unit(p.x - offsetX), unit(p.y - offsetY))
}
function move(event: PointerEvent) {
  if (pointer !== event.pointerId) { return }
  const p = point(event)
  if (p) { emit('seek', unit(p.x - offsetX), unit(p.y - offsetY)) }
}
function end(event: PointerEvent) {
  if (pointer !== event.pointerId) { return }
  move(event)
  pointer = null
  restoreReaderFocusAfterPointer(event, true)
}
function cancel() { pointer = null }
function click(event: MouseEvent) {
  if (!event.shiftKey && !event.ctrlKey && !event.metaKey && !event.altKey) { event.stopPropagation() }
}
function key(event: KeyboardEvent) {
  const deltas: Record<string, [number, number]> = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }
  const delta = deltas[event.key]
  if (!delta) { return }
  event.preventDefault()
  event.stopPropagation()
  const n = navigation.value
  if (!n) { return }
  emit('seek', unit(n.x + n.w / 2 + delta[0] * n.w / 4), unit(n.y + n.h / 2 + delta[1] * n.h / 4))
}
</script>

<template>
  <div v-if="visible && navigation" ref="root" class="thumb-viewport-navigator" :style="style(imageRect)" role="group" tabindex="0" aria-label="二维影像导航，点击或拖动定位，方向键移动" title="点击或拖动定位影像" @pointerdown="start" @pointermove="move" @pointerup="end" @pointercancel="cancel" @lostpointercapture="cancel" @click="click" @dblclick="click" @keydown="key">
    <span class="thumb-viewport-window" :style="style(navigation)" aria-hidden="true" />
  </div>
</template>

<style scoped>
.thumb-viewport-navigator {
  position: absolute;
  z-index: 2;
  box-sizing: border-box;
  overflow: hidden;
  touch-action: none;
  cursor: crosshair;
  user-select: none;
}

.thumb-viewport-navigator:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}

.thumb-viewport-window {
  position: absolute;
  box-sizing: border-box;
  pointer-events: none;
  background: rgb(37 99 235 / 14%);
  border: 1.5px solid var(--mrr-primary);
}
</style>
