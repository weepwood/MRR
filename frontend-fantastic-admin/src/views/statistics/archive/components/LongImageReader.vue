<script setup lang="ts">
import type { createWheelTurnGate, ReaderViewportSession } from '../utils/reader-viewport'
import { computed, inject, nextTick, onBeforeUnmount, onMounted, onUnmounted, ref, watch } from 'vue'
import { archiveScrollbarModeKey } from '../utils/reader-scrollbar'
import { unit } from '../utils/reader-viewport'

const props = withDefaults(defineProps<{ src: string, alt: string, fullscreenButton?: boolean, canPrevious?: boolean, canNext?: boolean, session?: ReaderViewportSession, active?: boolean, wheelGate?: ReturnType<typeof createWheelTurnGate> }>(), { active: true })
const emit = defineEmits<{ fullscreen: [], navigate: [delta: number] }>()
const scrollbarMode = inject(archiveScrollbarModeKey, computed(() => 'hidden' as const))
const readerRoot = ref<HTMLElement | null>(null)
const viewport = ref<HTMLElement | null>(null)
const image = ref<HTMLImageElement | null>(null)
const dimensions = ref({ width: 0, height: 0 })
const viewportSize = ref({ width: 0, height: 0 })
const zoom = ref(1)
const original = ref(false)
const position = ref(0)
const mapWindow = ref({ x: 0, y: 0, w: 1, h: 1 })
const failed = ref(false)
const retryVersion = ref(0)
let restoring = false
let restoreGeneration = 0
let observer: ResizeObserver | undefined
let fullscreenHost: Element | null = null
let gesture: { x: number, y: number, start: number, limit: number, left: number, top: number, pointerId?: number } | undefined
let edgeLockUntil = 0

const horizontal = computed(() => dimensions.value.width > dimensions.value.height)
const baseScale = computed(() => {
  const { width, height } = dimensions.value
  if (!width || !height) { return 1 }
  return Math.min(1, Math.max(1, horizontal.value ? viewportSize.value.height : viewportSize.value.width) / (horizontal.value ? height : width))
})
const scale = computed(() => original.value ? 1 : baseScale.value * zoom.value)
const imageStyle = computed(() => dimensions.value.width
  ? {
      width: `${Math.max(1, dimensions.value.width * scale.value)}px`,
      height: `${Math.max(1, dimensions.value.height * scale.value)}px`,
    }
  : undefined)
const mapStyle = computed(() => ({
  left: `${mapWindow.value.x * 100}%`,
  top: `${mapWindow.value.y * 100}%`,
  width: `${mapWindow.value.w * 100}%`,
  height: `${mapWindow.value.h * 100}%`,
}))
const mapSize = computed(() => {
  const { width, height } = dimensions.value
  const factor = Math.min(160 / Math.max(1, width), 64 / Math.max(1, height))
  return { width: `${width * factor}px`, height: `${height * factor}px` }
})

function updatePosition() {
  const el = viewport.value
  if (!el) { return }
  const total = horizontal.value ? el.scrollWidth : el.scrollHeight
  const visible = horizontal.value ? el.clientWidth : el.clientHeight
  const offset = horizontal.value ? el.scrollLeft : el.scrollTop
  position.value = total > visible ? unit(offset / (total - visible)) : 0
  const bounds = image.value?.getBoundingClientRect()
  const view = el.getBoundingClientRect()
  if (bounds?.width && bounds.height) {
    const x = unit((view.left + el.clientLeft - bounds.left) / bounds.width)
    const y = unit((view.top + el.clientTop - bounds.top) / bounds.height)
    mapWindow.value = {
      x,
      y,
      w: Math.max(0, unit((view.left + el.clientLeft + el.clientWidth - bounds.left) / bounds.width) - x),
      h: Math.max(0, unit((view.top + el.clientTop + el.clientHeight - bounds.top) / bounds.height) - y),
    }
  }
  if (props.active && !restoring && dimensions.value.width && bounds?.width && bounds.height && view.width && view.height) {
    props.session?.set(props.src, {
      scale: scale.value,
      original: original.value,
      x: unit((view.left + view.width / 2 - bounds.left) / bounds.width),
      y: unit((view.top + view.height / 2 - bounds.top) / bounds.height),
    })
  }
}

async function restoreViewport() {
  if (!props.active || !dimensions.value.width) { return }
  const snapshot = props.session?.get(props.src)
  if (!snapshot) { await nextTick(); updatePosition(); return }
  const generation = ++restoreGeneration
  restoring = true
  original.value = snapshot.original
  zoom.value = snapshot.scale / baseScale.value
  await nextTick()
  if (generation !== restoreGeneration || !props.active) { return }
  const el = viewport.value
  const bounds = image.value?.getBoundingClientRect()
  if (el && bounds) {
    const view = el.getBoundingClientRect()
    el.scrollLeft += bounds.left + snapshot.x * bounds.width - view.left - view.width / 2
    el.scrollTop += bounds.top + snapshot.y * bounds.height - view.top - view.height / 2
  }
  restoring = false
  updatePosition()
}

function measure() {
  const el = viewport.value
  if (!el) { return }
  const width = Math.max(0, el.clientWidth - 16)
  const height = Math.max(0, el.clientHeight - 16)
  if (width === viewportSize.value.width && height === viewportSize.value.height) { return }
  viewportSize.value = { width, height }
  if (props.active && dimensions.value.width) { void restoreViewport() }
}

function onLoad() {
  const el = image.value
  if (!el?.naturalWidth) { return }
  dimensions.value = { width: el.naturalWidth, height: el.naturalHeight }
  measure()
  void restoreViewport()
}

function setPosition(value: number) {
  const el = viewport.value
  if (!el) { return }
  const fraction = Math.min(1, Math.max(0, value))
  if (horizontal.value) { el.scrollLeft = fraction * (el.scrollWidth - el.clientWidth) }
  else { el.scrollTop = fraction * (el.scrollHeight - el.clientHeight) }
  updatePosition()
}

function seekMap(event: PointerEvent) {
  if (event.type === 'pointermove' && event.buttons !== 1) { return }
  const target = event.currentTarget as HTMLElement
  const rect = target.getBoundingClientRect()
  const el = viewport.value
  const bounds = image.value?.getBoundingClientRect()
  if (!el || !bounds || !rect.width || !rect.height) { return }
  if (event.type === 'pointerdown') { target.setPointerCapture(event.pointerId) }
  const view = el.getBoundingClientRect()
  el.scrollLeft += bounds.left + unit((event.clientX - rect.left) / rect.width) * bounds.width - view.left - el.clientWidth / 2
  el.scrollTop += bounds.top + unit((event.clientY - rect.top) / rect.height) * bounds.height - view.top - el.clientHeight / 2
  updatePosition()
}

function mapKey(event: KeyboardEvent) {
  const el = viewport.value
  if (!el || !['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(event.key)) { return }
  event.stopPropagation()
  event.preventDefault()
  if (event.key === 'ArrowLeft') { el.scrollLeft -= el.clientWidth / 4 }
  if (event.key === 'ArrowRight') { el.scrollLeft += el.clientWidth / 4 }
  if (event.key === 'ArrowUp') { el.scrollTop -= el.clientHeight / 4 }
  if (event.key === 'ArrowDown') { el.scrollTop += el.clientHeight / 4 }
  updatePosition()
}

function seek(event: Event) {
  setPosition(Number((event.target as HTMLInputElement).value) / 1000)
}

async function changeZoom(factor: number, event?: WheelEvent) {
  const el = viewport.value
  const before = image.value?.getBoundingClientRect()
  if (!el || !before || !before.width || !before.height) { return }
  const view = el.getBoundingClientRect()
  const x = event?.clientX ?? view.left + view.width / 2
  const y = event?.clientY ?? view.top + view.height / 2
  const rx = Math.max(0, Math.min(1, (x - before.left) / before.width))
  const ry = Math.max(0, Math.min(1, (y - before.top) / before.height))
  const current = scale.value / baseScale.value
  original.value = false
  zoom.value = Math.max(0.25, Math.min(8, current * factor))
  await nextTick()
  const after = image.value?.getBoundingClientRect()
  if (!after) { return }
  el.scrollLeft += after.left + rx * after.width - x
  el.scrollTop += after.top + ry * after.height - y
  updatePosition()
}

function reset(useOriginal = false) {
  original.value = useOriginal
  zoom.value = 1
  nextTick(() => {
    if (viewport.value) { viewport.value.scrollTo(0, 0) }
    updatePosition()
  })
}

defineExpose({ changeZoom, reset, original })

function axisMetrics() {
  const el = viewport.value
  if (!el) { return { offset: 0, limit: 0 } }
  return horizontal.value
    ? { offset: el.scrollLeft, limit: Math.max(0, el.scrollWidth - el.clientWidth) }
    : { offset: el.scrollTop, limit: Math.max(0, el.scrollHeight - el.clientHeight) }
}

function turnAtEdge(delta: number) {
  if (!delta || !dimensions.value.width || Date.now() < edgeLockUntil) { return }
  const { offset, limit } = axisMetrics()
  const forward = delta > 0
  if (forward ? offset < limit - 2 || !props.canNext : offset > 2 || !props.canPrevious) { return }
  edgeLockUntil = Date.now() + 300
  emit('navigate', forward ? 1 : -1)
}

function onWheel(event: WheelEvent) {
  event.stopPropagation()
  if (event.ctrlKey || event.metaKey) {
    event.preventDefault()
    void changeZoom(event.deltaY < 0 ? 1.2 : 1 / 1.2, event)
    return
  }
  const el = viewport.value
  if (!el) { return }
  const horizontalGesture = Math.abs(event.deltaX) > Math.abs(event.deltaY)
  const crossOverflow = horizontal.value
    ? el.scrollHeight > el.clientHeight + 2
    : el.scrollWidth > el.clientWidth + 2
  // A zoomed image may scroll on both axes; only its long axis turns pages.
  if (crossOverflow && horizontalGesture !== horizontal.value) { return }
  const raw = horizontalGesture ? event.deltaX : event.deltaY
  if (!raw) { return }
  const delta = raw * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? (horizontal.value ? el.clientWidth : el.clientHeight) : 1)
  const { offset, limit } = axisMetrics()
  event.preventDefault()
  if ((delta > 0 && offset >= limit - 2) || (delta < 0 && offset <= 2)) {
    const canTurn = delta > 0 ? props.canNext : props.canPrevious
    if (canTurn && (!props.wheelGate || props.wheelGate.allow(Date.now()))) { turnAtEdge(delta) }
    return
  }
  props.wheelGate?.observe(Date.now())
  if (horizontal.value) { el.scrollLeft += delta }
  else { el.scrollTop += delta }
}

function startGesture(x: number, y: number, pointerId?: number) {
  const { offset, limit } = axisMetrics()
  gesture = { x, y, start: offset, limit, left: viewport.value?.scrollLeft ?? 0, top: viewport.value?.scrollTop ?? 0, pointerId }
}

function finishGesture(x: number, y: number) {
  const start = gesture
  gesture = undefined
  if (!start) { return }
  const dx = start.x - x
  const dy = start.y - y
  const delta = horizontal.value ? dx : dy
  const cross = horizontal.value ? dy : dx
  if (Math.abs(delta) < 48 || Math.abs(delta) < Math.abs(cross)) { return }
  const remaining = delta > 0 ? start.limit - start.start : start.start
  if (Math.abs(delta) >= Math.max(0, remaining) + 48) { turnAtEdge(delta) }
}

function onTouchStart(event: TouchEvent) {
  if (event.touches.length !== 1) { gesture = undefined; return }
  const touch = event.touches[0]
  startGesture(touch.clientX, touch.clientY)
}

function onTouchEnd(event: TouchEvent) {
  const touch = event.changedTouches[0]
  if (touch) { finishGesture(touch.clientX, touch.clientY) }
}

function onPointerDown(event: PointerEvent) {
  if (event.pointerType !== 'mouse' || event.button !== 0 || event.target !== image.value) { return }
  startGesture(event.clientX, event.clientY, event.pointerId)
  viewport.value?.setPointerCapture(event.pointerId)
}

function onPointerMove(event: PointerEvent) {
  const el = viewport.value
  if (!el || gesture?.pointerId !== event.pointerId) { return }
  const start = gesture
  el.scrollLeft = start.left + start.x - event.clientX
  el.scrollTop = start.top + start.y - event.clientY
}

function cancelPointer(event: PointerEvent) {
  if (gesture?.pointerId === event.pointerId) { gesture = undefined }
}

function onPointerUp(event: PointerEvent) {
  if (gesture?.pointerId === event.pointerId) { finishGesture(event.clientX, event.clientY) }
}

function onKey(event: KeyboardEvent) {
  if (event.target !== viewport.value) { return }
  if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End', 'PageUp', 'PageDown'].includes(event.key)) {
    event.stopPropagation()
    event.preventDefault()
    const el = viewport.value
    if (!el) { return }
    if (event.key === 'Home' || event.key === 'End') { setPosition(event.key === 'Home' ? 0 : 1); return }
    const delta = ['ArrowLeft', 'ArrowUp', 'PageUp'].includes(event.key) ? -1 : 1
    const amount = event.key.startsWith('Page') ? 240 : 48
    const { offset, limit } = axisMetrics()
    if ((delta > 0 && offset >= limit - 2) || (delta < 0 && offset <= 2)) { turnAtEdge(delta); return }
    if (horizontal.value) { el.scrollLeft += delta * amount }
    else { el.scrollTop += delta * amount }
  }
}

watch(() => props.active, (active) => {
  if (active) { void restoreViewport() }
  else { restoreGeneration++; restoring = false }
}, { flush: 'post' })

function retryImage() {
  failed.value = false
  retryVersion.value++
}

watch(() => props.src, () => {
  dimensions.value = { width: 0, height: 0 }
  failed.value = false
  gesture = undefined
  reset()
})
onMounted(() => {
  // Element Plus renders its canvas independently of the default slot.
  // Scope the exclusive display mode to this viewer, including teleported hosts.
  fullscreenHost = readerRoot.value?.closest('.el-image-viewer__wrapper') ?? null
  fullscreenHost?.classList.add('mrr-viewer--long-reading')
  measure()
  if (typeof ResizeObserver !== 'undefined' && viewport.value) {
    observer = new ResizeObserver(measure)
    observer.observe(viewport.value)
  }
  if (image.value?.complete) { onLoad() }
})
onBeforeUnmount(() => {
  restoreGeneration++
  fullscreenHost?.classList.remove('mrr-viewer--long-reading')
  fullscreenHost = null
})
onUnmounted(() => observer?.disconnect())
</script>

<template>
  <section ref="readerRoot" class="long-image-reader" aria-label="长图阅读" @wheel.stop @touchstart.stop @touchend.stop>
    <div class="long-image-controls">
      <span class="long-image-mode">{{ horizontal ? '横向长图' : '纵向长图' }}</span>
      <el-button size="small" :disabled="!dimensions.width" @click="reset()">
        适应短边
      </el-button>
      <el-button size="small" :disabled="!dimensions.width" @click="reset(true)">
        原始尺寸
      </el-button>
      <el-button size="small" aria-label="缩小长图" @click="changeZoom(1 / 1.2)">
        −
      </el-button>
      <span class="long-image-scale">{{ Math.round(scale * 100) }}%</span>
      <el-button size="small" aria-label="放大长图" @click="changeZoom(1.2)">
        +
      </el-button>
      <el-button v-if="props.fullscreenButton" size="small" @click="emit('fullscreen')">
        全屏
      </el-button>
    </div>
    <div ref="viewport" class="long-image-viewport archive-scroll-region" :class="`scrollbars-${scrollbarMode}`" tabindex="0" aria-label="长图滚动区域" @scroll.passive="updatePosition" @wheel="onWheel" @keydown="onKey" @touchstart.passive="onTouchStart" @touchend="onTouchEnd" @touchcancel="gesture = undefined" @pointerdown="onPointerDown" @pointermove="onPointerMove" @pointerup="onPointerUp" @pointercancel="cancelPointer" @lostpointercapture="cancelPointer">
      <div v-if="failed" class="long-image-error" role="status">
        <span>影像加载失败</span>
        <el-button size="small" @click="retryImage">
          重试当前影像
        </el-button>
      </div>
      <img v-else :key="retryVersion" ref="image" :src="src" :alt="alt" :style="imageStyle" draggable="false" @load="onLoad" @error="failed = true">
    </div>
    <div v-if="dimensions.width" class="long-image-navigation">
      <div class="long-image-map-slot">
        <div class="long-image-map" :style="mapSize" tabindex="0" role="group" aria-label="二维影像导航，点击或使用方向键定位" @pointerdown.prevent.stop="seekMap" @pointermove.stop="seekMap" @keydown="mapKey">
          <img :src="src" alt="" draggable="false">
          <span class="long-image-map-window" :style="mapStyle" aria-hidden="true" />
        </div>
      </div>
      <input type="range" min="0" max="1000" step="1" :value="Math.round(position * 1000)" aria-label="长图阅读位置" @input="seek">
      <span>{{ Math.round(position * 100) }}%</span>
      <span class="long-image-edge-hint">{{ position >= 0.999 && props.canNext ? '继续滚动 · 下一张' : position <= 0.001 && props.canPrevious ? '反向滚动 · 上一张' : '边缘继续滚动翻页' }}</span>
    </div>
  </section>
</template>

<style scoped>
.long-image-reader {
  box-sizing: border-box;
  display: grid;
  grid-template-rows: auto minmax(0, 1fr) auto;
  gap: var(--mrr-space-2);
  width: 100%;
  height: 100%;
  min-height: 0;
  padding: var(--mrr-space-2);
  overflow: hidden;
  background: var(--surface-alt);
  border-radius: var(--mrr-radius-md);
}

.long-image-controls,
.long-image-navigation {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1);
  align-items: center;
  min-width: 0;
}

.long-image-controls :deep(.el-button) {
  margin: 0;
}

.long-image-mode,
.long-image-scale,
.long-image-navigation > span {
  flex: none;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
}

.long-image-viewport {
  box-sizing: border-box;
  display: flex;
  min-width: 0;
  min-height: 0;
  padding: 8px;
  overflow: auto;
  overscroll-behavior: contain;
}

.long-image-error {
  display: grid;
  gap: 12px;
  margin: auto;
  text-align: center;
}

.long-image-viewport > img {
  display: block;
  flex: none;
  max-width: none;
  max-height: none;
  margin: auto;
  cursor: grab;
  user-select: none;
}

.long-image-viewport > img:active {
  cursor: grabbing;
}

.long-image-map-slot {
  display: flex;
  flex: 0 0 160px;
  align-items: center;
  justify-content: center;
  min-height: 28px;
}

.long-image-map {
  position: relative;
  flex: none;
  overflow: hidden;
  touch-action: none;
  cursor: crosshair;
  outline: 1px solid var(--divider);
  background: var(--surface);
}

.long-image-map:focus-visible {
  outline: 2px solid var(--mrr-ring);
}

.long-image-map > img {
  display: block;
  width: 100%;
  height: 100%;
  pointer-events: none;
}

.long-image-map-window {
  position: absolute;
  box-sizing: border-box;
  pointer-events: none;
  background: rgb(37 99 235 / 14%);
  border: 1px solid var(--mrr-primary);
}

.long-image-navigation input {
  flex: 1 1 80px;
  min-width: 0;
}
</style>
