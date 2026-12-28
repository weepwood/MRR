<script setup lang="ts">
import type { createWheelTurnGate, ReaderViewportSession, ViewportNavigation } from '../utils/reader-viewport'
import { computed, inject, nextTick, onBeforeUnmount, onMounted, onUnmounted, ref, watch } from 'vue'
import { classifyImage, isLoadedImage, isLongImage } from '../utils/image-geometry'
import { focusReadingSurface } from '../utils/reader-focus'
import { archiveScrollbarModeKey } from '../utils/reader-scrollbar'
import { unit, wheelZoomFactor } from '../utils/reader-viewport'

const props = withDefaults(defineProps<{ src: string, alt: string, fullscreenButton?: boolean, canPrevious?: boolean, canNext?: boolean, session?: ReaderViewportSession, active?: boolean, wheelGate?: ReturnType<typeof createWheelTurnGate>, inline?: boolean, fitMode?: 'height' | 'width' }>(), { active: true })
const emit = defineEmits<{ fullscreen: [], navigate: [delta: number], viewport: [value: ViewportNavigation | null], ready: [event: Event], failed: [] }>()
const scrollbarMode = inject(archiveScrollbarModeKey, computed(() => 'hidden' as const))
const readerRoot = ref<HTMLElement | null>(null)
const viewport = ref<HTMLElement | null>(null)
const image = ref<HTMLImageElement | null>(null)
const dimensions = ref({ width: 0, height: 0 })
const viewportSize = ref({ width: 0, height: 0 })
const zoom = ref(1)
const original = ref(false)
const fitted = ref(false)
const position = ref(0)
const edge = ref<'start' | 'end' | null>(null)
const overflow = ref(false)
const mapWindow = ref({ x: 0, y: 0, w: 1, h: 1 })
const failed = ref(false)
const retryVersion = ref(0)
let restoring = false
let restoreGeneration = 0
let zoomGeneration = 0
let zoomPending = false
let observer: ResizeObserver | undefined
let fullscreenHost: Element | null = null
let gesture: { x: number, y: number, start: number, limit: number, left: number, top: number, pointerId?: number } | undefined
let edgeLockUntil = 0
let suppressClick = false

const horizontal = computed(() => dimensions.value.width > dimensions.value.height)
const special = computed(() => isLongImage(classifyImage(dimensions.value.width, dimensions.value.height)))
const wholeScale = computed(() => {
  const { width, height } = dimensions.value
  if (!width || !height) { return 1 }
  const fit = Math.min(Math.max(1, viewportSize.value.width) / width, Math.max(1, viewportSize.value.height) / height)
  return props.fitMode === 'width' ? fit : Math.min(1, fit)
})
const baseScale = computed(() => {
  if (props.inline && !special.value) { return wholeScale.value }
  const { width, height } = dimensions.value
  if (!width || !height) { return 1 }
  return Math.min(1, Math.max(1, horizontal.value ? viewportSize.value.height : viewportSize.value.width) / (horizontal.value ? height : width))
})
const scale = computed(() => original.value ? 1 : fitted.value ? wholeScale.value : baseScale.value * zoom.value)
const ready = computed(() => props.active && !failed.value && dimensions.value.width > 0 && viewportSize.value.width > 0 && viewportSize.value.height > 0)
const minZoom = computed(() => props.inline ? wholeScale.value / baseScale.value : 0.25)
const maxZoom = computed(() => Math.max(8, 1 / baseScale.value))
const inlineHint = computed(() => {
  if (!ready.value) { return '' }
  if (special.value && overflow.value) {
    if (edge.value === 'end' && props.canNext) { return '继续滚动 · 下一张' }
    if (edge.value === 'start' && props.canPrevious) { return '反向滚动 · 上一张' }
  }
  return ''
})
function invalidatePending() {
  restoreGeneration++
  zoomGeneration++
  restoring = false
  zoomPending = false
}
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
  const limit = total - visible
  position.value = limit > 0 ? unit(offset / limit) : 0
  edge.value = limit <= 2 ? null : offset >= limit - 2 ? 'end' : offset <= 2 ? 'start' : null
  overflow.value = el.scrollWidth > el.clientWidth + 2 || el.scrollHeight > el.clientHeight + 2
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
  if (props.inline && ready.value && !restoring && !zoomPending && dimensions.value.width && bounds?.width && bounds.height && el.clientWidth && el.clientHeight) {
    emit('viewport', { src: props.src, ...dimensions.value, ...mapWindow.value })
  }
  if (ready.value && !restoring && !zoomPending && dimensions.value.width && bounds?.width && bounds.height && view.width && view.height) {
    props.session?.set(props.src, {
      scale: scale.value,
      original: original.value,
      fitted: fitted.value,
      x: unit((view.left + view.width / 2 - bounds.left) / bounds.width),
      y: unit((view.top + view.height / 2 - bounds.top) / bounds.height),
    })
  }
}

async function restoreViewport() {
  if (!ready.value) { return }
  invalidatePending()
  const generation = restoreGeneration
  const snapshot = props.session?.get(props.src)
  restoring = true
  if (snapshot) {
    original.value = snapshot.original
    fitted.value = !!snapshot.fitted
    zoom.value = snapshot.scale / baseScale.value
  }
  else {
    original.value = false
    fitted.value = !!props.inline && !special.value
    zoom.value = 1
  }
  await nextTick()
  if (generation !== restoreGeneration || !ready.value) { return }
  const el = viewport.value
  const bounds = image.value?.getBoundingClientRect()
  if (snapshot && el && bounds) {
    const view = el.getBoundingClientRect()
    el.scrollLeft += bounds.left + snapshot.x * bounds.width - view.left - el.clientWidth / 2
    el.scrollTop += bounds.top + snapshot.y * bounds.height - view.top - el.clientHeight / 2
  }
  restoring = false
  updatePosition()
}

function measure(restore = true) {
  const el = viewport.value
  if (!el) { return }
  const width = Math.max(0, el.clientWidth - 16)
  const height = Math.max(0, el.clientHeight - 16)
  if (width === viewportSize.value.width && height === viewportSize.value.height) { return }
  viewportSize.value = { width, height }
  if (restore && ready.value) { void restoreViewport() }
}

function onLoad(event?: Event) {
  const el = image.value
  if (!el?.naturalWidth) { return }
  const alreadyLoaded = dimensions.value.width > 0 && el.classList.contains('is-loaded')
  el.classList.add('is-loaded')
  if (!alreadyLoaded) {
    dimensions.value = { width: el.naturalWidth, height: el.naturalHeight }
    measure(false)
    void restoreViewport()
  }
  if (event) { emit('ready', event) }
}

function setPosition(value: number) {
  const el = viewport.value
  if (!el) { return }
  // Explicit keyboard/slider seeking wins over a still-pending initial restore.
  invalidatePending()
  const fraction = Math.min(1, Math.max(0, value))
  if (horizontal.value) { el.scrollLeft = fraction * (el.scrollWidth - el.clientWidth) }
  else { el.scrollTop = fraction * (el.scrollHeight - el.clientHeight) }
  updatePosition()
}

function seekPoint(x: number, y: number) {
  const el = viewport.value
  const bounds = image.value?.getBoundingClientRect()
  if (!ready.value || !el || !bounds?.width || !bounds.height) { return }
  // A deliberate map seek is newer than any pending viewport restoration.
  invalidatePending()
  const view = el.getBoundingClientRect()
  el.scrollLeft += bounds.left + unit(x) * bounds.width - view.left - el.clientWidth / 2
  el.scrollTop += bounds.top + unit(y) * bounds.height - view.top - el.clientHeight / 2
  updatePosition()
}
function seekMap(event: PointerEvent) {
  if (event.type === 'pointermove' && event.buttons !== 1) { return }
  const target = event.currentTarget as HTMLElement
  const rect = target.getBoundingClientRect()
  if (!rect.width || !rect.height) { return }
  if (event.type === 'pointerdown') { target.setPointerCapture(event.pointerId) }
  seekPoint((event.clientX - rect.left) / rect.width, (event.clientY - rect.top) / rect.height)
}

function mapKey(event: KeyboardEvent) {
  const el = viewport.value
  if (!el || !['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(event.key)) { return }
  invalidatePending()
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
  if (!ready.value || !el || !before?.width || !before.height || !Number.isFinite(factor) || factor <= 0) { return }
  const view = el.getBoundingClientRect()
  const x = event?.clientX ?? view.left + el.clientWidth / 2
  const y = event?.clientY ?? view.top + el.clientHeight / 2
  const rx = unit((x - before.left) / before.width)
  const ry = unit((y - before.top) / before.height)
  const current = scale.value / baseScale.value
  const target = Math.max(minZoom.value, Math.min(maxZoom.value, current * factor))
  if (Math.abs(target - current) < 0.000001) { return }
  restoreGeneration++
  restoring = false
  const generation = ++zoomGeneration
  zoomPending = true
  original.value = false
  fitted.value = !!props.inline && target <= minZoom.value + 0.000001
  zoom.value = target
  await nextTick()
  // Coalesced synchronous input uses the final scale and exactly one anchor correction.
  if (generation !== zoomGeneration || !ready.value || viewport.value !== el) { return }
  const after = image.value?.getBoundingClientRect()
  if (after) {
    el.scrollLeft += after.left + rx * after.width - x
    el.scrollTop += after.top + ry * after.height - y
  }
  zoomPending = false
  updatePosition()
}

function reset(useOriginal = false) {
  if (!ready.value) { return }
  invalidatePending()
  const generation = zoomGeneration
  original.value = useOriginal
  fitted.value = !!props.inline && !useOriginal
  zoom.value = props.inline && !useOriginal ? wholeScale.value / baseScale.value : 1
  zoomPending = true
  void nextTick(() => {
    if (generation !== zoomGeneration || !ready.value) { return }
    viewport.value?.scrollTo(0, 0)
    zoomPending = false
    updatePosition()
  })
}

function isReadyFor(src: string) {
  return ready.value && src === props.src && isLoadedImage(image.value, src)
}

defineExpose({ isReadyFor, changeZoom, reset, original, seekPoint, ready, scale, special, inlineHint, canZoomIn: computed(() => scale.value / baseScale.value < maxZoom.value - 0.000001), canZoomOut: computed(() => scale.value / baseScale.value > minZoom.value + 0.000001) })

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
  if (!ready.value) {
    event.preventDefault()
    props.wheelGate?.observe(Date.now())
    return
  }
  if (restoring) { invalidatePending() }
  if (event.shiftKey || event.ctrlKey || event.metaKey) {
    event.preventDefault()
    if (!event.deltaY && !event.deltaX) { return }
    props.wheelGate?.observe(Date.now())
    void changeZoom(wheelZoomFactor(event.deltaY || event.deltaX, event.deltaMode), event)
    return
  }
  const el = viewport.value
  if (!el) { return }
  if (props.inline) {
    event.preventDefault()
    const maxX = Math.max(0, el.scrollWidth - el.clientWidth)
    const maxY = Math.max(0, el.scrollHeight - el.clientHeight)
    const raw = Math.abs(event.deltaX) > Math.abs(event.deltaY) ? event.deltaX : event.deltaY
    if (!raw) { return }
    const canTurn = raw > 0 ? props.canNext : props.canPrevious
    if (maxX <= 2 && maxY <= 2) {
      if (canTurn && (!props.wheelGate || props.wheelGate.allow(Date.now()))) { emit('navigate', raw > 0 ? 1 : -1) }
      return
    }
    const panX = maxX > 2 && (Math.abs(event.deltaX) > Math.abs(event.deltaY) || maxY <= 2 || horizontal.value)
    const offset = panX ? el.scrollLeft : el.scrollTop
    const limit = panX ? maxX : maxY
    // A special strip is read along its long axis. Turn only on a further
    // wheel event at that edge, never on the event that first reaches it.
    // Enlarged ordinary images and cross-axis movement must not turn pages.
    if (special.value && panX === horizontal.value && (raw > 0 ? offset >= limit - 2 : offset <= 2)) {
      if (canTurn && (!props.wheelGate || props.wheelGate.allow(Date.now()))) { turnAtEdge(raw) }
      return
    }
    props.wheelGate?.observe(Date.now())
    const multiplier = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? (panX ? el.clientWidth : el.clientHeight) : 1
    if (panX) { el.scrollLeft += raw * multiplier }
    else { el.scrollTop += raw * multiplier }
    updatePosition()
    return
  }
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
  if (props.inline && (start.limit > 2 || (viewport.value?.scrollWidth ?? 0) > (viewport.value?.clientWidth ?? 0) + 2 || (viewport.value?.scrollHeight ?? 0) > (viewport.value?.clientHeight ?? 0) + 2)) { return }
  if (Math.abs(delta) < 48 || Math.abs(delta) < Math.abs(cross)) { return }
  const remaining = delta > 0 ? start.limit - start.start : start.start
  if (Math.abs(delta) >= Math.max(0, remaining) + 48) { turnAtEdge(delta) }
}

function onTouchStart(event: TouchEvent) {
  if (props.inline) { return }
  if (event.touches.length !== 1) { gesture = undefined; return }
  const touch = event.touches[0]
  startGesture(touch.clientX, touch.clientY)
}

function onTouchEnd(event: TouchEvent) {
  if (props.inline) { return }
  const touch = event.changedTouches[0]
  if (touch) { finishGesture(touch.clientX, touch.clientY) }
}

function onPointerDown(event: PointerEvent) {
  if (props.inline && event.button === 0 && event.target === viewport.value && viewport.value) {
    focusReadingSurface(viewport.value)
  }
  if (!ready.value || gesture || (!props.inline && event.pointerType !== 'mouse') || event.button !== 0 || event.target !== image.value) { return }
  if (restoring || zoomPending) { invalidatePending() }
  suppressClick = false
  const el = viewport.value
  if (props.inline && event.pointerType === 'mouse' && el && el.scrollWidth <= el.clientWidth + 2 && el.scrollHeight <= el.clientHeight + 2) { return }
  if (props.inline && el) { focusReadingSurface(el) }
  startGesture(event.clientX, event.clientY, event.pointerId)
  try { viewport.value?.setPointerCapture(event.pointerId) }
  catch { /* native pointer may have ended before capture */ }
}

function onPointerMove(event: PointerEvent) {
  const el = viewport.value
  if (!el || gesture?.pointerId !== event.pointerId) { return }
  const start = gesture
  if (Math.hypot(event.clientX - start.x, event.clientY - start.y) >= 4) { suppressClick = true }
  el.scrollLeft = start.left + start.x - event.clientX
  el.scrollTop = start.top + start.y - event.clientY
  updatePosition()
}

function cancelPointer(event: PointerEvent) {
  if (gesture?.pointerId === event.pointerId) { gesture = undefined }
}

function onPointerUp(event: PointerEvent) {
  if (gesture?.pointerId === event.pointerId) {
    onPointerMove(event)
    finishGesture(event.clientX, event.clientY)
  }
}
function imageClick() {
  if (props.inline && ready.value && !suppressClick && !overflow.value) { emit('fullscreen') }
  suppressClick = false
}

function onKey(event: KeyboardEvent) {
  if (event.target !== viewport.value) { return }
  if (props.inline && ['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End'].includes(event.key)) { return }
  if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End', 'PageUp', 'PageDown'].includes(event.key)) {
    event.stopPropagation()
    event.preventDefault()
    const el = viewport.value
    if (!el) { return }
    if (event.key === 'Home' || event.key === 'End') { setPosition(event.key === 'Home' ? 0 : 1); return }
    const delta = ['ArrowLeft', 'ArrowUp', 'PageUp'].includes(event.key) ? -1 : 1
    const amount = event.key.startsWith('Page') ? 240 : 48
    const { offset, limit } = axisMetrics()
    if ((delta > 0 && offset >= limit - 2) || (delta < 0 && offset <= 2)) { if (!props.inline) { turnAtEdge(delta) }; return }
    if (horizontal.value) { el.scrollLeft += delta * amount }
    else { el.scrollTop += delta * amount }
  }
}

watch(() => props.fitMode, () => { if (props.inline) { reset() } })

watch(() => props.active, (active) => {
  if (active) { void restoreViewport() }
  else { invalidatePending(); gesture = undefined }
}, { flush: 'post' })

function onError() {
  invalidatePending()
  dimensions.value = { width: 0, height: 0 }
  failed.value = true
  emit('failed')
  if (props.inline) { emit('viewport', null) }
}
function retryImage() {
  if (viewport.value) { focusReadingSurface(viewport.value) }
  failed.value = false
  retryVersion.value++
}

watch(() => props.src, () => {
  invalidatePending()
  dimensions.value = { width: 0, height: 0 }
  failed.value = false
  gesture = undefined
  original.value = false
  fitted.value = false
  zoom.value = 1
})
onMounted(() => {
  // Element Plus renders its canvas independently of the default slot.
  // Scope the exclusive display mode to this viewer, including teleported hosts.
  fullscreenHost = readerRoot.value?.closest('.el-image-viewer__wrapper') ?? null
  fullscreenHost?.classList.add('mrr-viewer--long-reading')
  measure()
  if (typeof ResizeObserver !== 'undefined' && viewport.value) {
    observer = new ResizeObserver(() => measure())
    observer.observe(viewport.value)
  }
  if (image.value?.complete) { onLoad() }
})
onBeforeUnmount(() => {
  invalidatePending()
  fullscreenHost?.classList.remove('mrr-viewer--long-reading')
  fullscreenHost = null
})
onUnmounted(() => observer?.disconnect())
</script>

<template>
  <section ref="readerRoot" class="image-viewport-reader" :class="{ 'long-image-reader': !props.inline || special, 'single-stage': props.inline && !special, 'inline-image-reader': props.inline }" :aria-label="props.inline ? '单页影像阅读' : '长图阅读'" @wheel.stop @touchstart.stop @touchend.stop>
    <div v-if="!props.inline" class="long-image-controls">
      <span class="long-image-mode">{{ special || !props.inline ? (horizontal ? '横向长图' : '纵向长图') : '影像预览' }}</span>
      <el-button size="small" :disabled="!ready" @click="reset()">
        {{ props.inline ? '适应窗口' : '适应短边' }}
      </el-button>
      <el-button size="small" :disabled="!ready" @click="reset(true)">
        原始尺寸
      </el-button>
      <el-button size="small" aria-label="缩小影像" :disabled="!ready || scale / baseScale <= minZoom + 0.000001" title="缩小影像" @click="changeZoom(1 / 1.2)">
        −
      </el-button>
      <span class="long-image-scale">{{ ready ? `${Math.round(scale * 100)}%` : '—' }}</span>
      <el-button size="small" aria-label="放大影像" :disabled="!ready || scale / baseScale >= maxZoom - 0.000001" title="放大影像" @click="changeZoom(1.2)">
        +
      </el-button>
      <el-button v-if="props.fullscreenButton" size="small" @click="emit('fullscreen')">
        全屏
      </el-button>
    </div>
    <div ref="viewport" class="long-image-viewport mrr-focus-surface" :class="props.inline ? 'inline-image-viewport' : ['archive-scroll-region', `scrollbars-${scrollbarMode}`] " tabindex="0" :aria-label="props.inline ? '单页影像视口' : '长图滚动区域'" @scroll.passive="updatePosition" @wheel="onWheel" @keydown="onKey" @touchstart.passive="onTouchStart" @touchend="onTouchEnd" @touchcancel="gesture = undefined" @pointerdown="onPointerDown" @pointermove="onPointerMove" @pointerup="onPointerUp" @pointercancel="cancelPointer" @lostpointercapture="cancelPointer">
      <div v-if="failed" class="long-image-error preview-image-placeholder" role="status">
        <span>影像加载失败</span>
        <el-button size="small" @click="retryImage" @keydown.space.stop @keydown.enter.stop>
          重试当前影像
        </el-button>
      </div>
      <img v-else :key="retryVersion" ref="image" :class="{ 'preview-image': props.inline, 'fit-image': props.inline && !special, 'is-loaded': dimensions.width > 0 && !failed, 'can-open-fullscreen': props.inline && ready && !overflow }" :src="src" :alt="alt" :style="imageStyle" decoding="async" draggable="false" @click="imageClick" @load="onLoad" @error="onError">
      <span v-if="props.inline && !failed" class="img-loading-tip" role="status">{{ alt }}加载中…</span>
    </div>
    <span v-if="props.inline && inlineHint" class="inline-reader-hint" aria-live="polite">{{ inlineHint }}</span>
    <div v-if="dimensions.width && !props.inline" class="long-image-navigation">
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
.image-viewport-reader {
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

.inline-image-reader {
  position: relative;
  grid-template-rows: minmax(0, 1fr);
}

.inline-image-viewport {
  overflow: hidden !important;
  touch-action: none;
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

.inline-image-reader .long-image-controls {
  flex-wrap: wrap;
}

.inline-image-reader .long-image-mode {
  min-width: 64px;
}

.long-image-scale {
  min-width: 42px;
  text-align: center;
}

.inline-reader-hint {
  position: absolute;
  top: 10px;
  right: 14px;
  z-index: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  text-align: right;
  white-space: nowrap;
  pointer-events: none;
}

@media (max-width: 760px) {
  .inline-reader-hint {
    display: none;
  }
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
  position: relative;
  box-sizing: border-box;
  display: flex;
  min-width: 0;
  min-height: 0;
  padding: 8px;
  overflow: auto;

  /* A reserved classic scrollbar gutter can make scrollWidth - clientWidth
     larger than the reachable scrollLeft in Chromium. The reader needs exact
     native scroll bounds for seeking and edge navigation. */
  scrollbar-gutter: auto;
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

.img-loading-tip {
  position: absolute;
  top: 50%;
  left: 50%;
  display: none;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  white-space: nowrap;
  pointer-events: none;
  transform: translate(-50%, -50%);
}

.preview-image:not(.is-loaded) + .img-loading-tip {
  display: block;
}

.long-image-viewport > img.can-open-fullscreen,
.long-image-viewport > img.can-open-fullscreen:active {
  cursor: zoom-in;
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
