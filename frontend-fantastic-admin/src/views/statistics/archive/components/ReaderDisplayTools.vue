<script setup lang="ts">
import type { CSSProperties } from 'vue'
import { X } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { defaultReaderDisplay, magnifierGeometry, readerFilter } from '../utils/reader-display'

const props = defineProps<{ src: string, open: boolean, magnifier: boolean, inline?: boolean }>()
const emit = defineEmits<{ close: [], changed: [active: boolean] }>()
const root = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
let panelObserver: ResizeObserver | undefined
const settings = ref(defaultReaderDisplay())
const original = ref(false)
const filter = computed(() => readerFilter(settings.value, original.value))
const enhanced = computed(() => readerFilter(settings.value) !== 'none')
const lens = ref<{ outer: CSSProperties, inner: CSSProperties, src: string } | null>(null)
let host: HTMLElement | null = null
let frame = 0
const lensSize = 180

function clearLens() {
  cancelAnimationFrame(frame)
  frame = 0
  lens.value = null
}

function reset() {
  settings.value = defaultReaderDisplay()
  original.value = false
}

function onPointerMove(event: PointerEvent) {
  if (!props.magnifier || event.pointerType === 'touch' || event.buttons !== 0) { clearLens(); return }
  const target = event.target
  if (!(target instanceof HTMLImageElement) || !target.matches('.el-image-viewer__img, .fullscreen-long-reader .long-image-viewport > img, .inline-image-viewport > img') || !target.naturalWidth) { clearLens(); return }
  cancelAnimationFrame(frame)
  frame = requestAnimationFrame(() => {
    if (!host || !target.isConnected || !props.magnifier) { return }
    const rect = target.getBoundingClientRect()
    const matrix = new DOMMatrixReadOnly(getComputedStyle(target).transform === 'none' ? undefined : getComputedStyle(target).transform)
    // Reject the transparent corners of a rotated image.
    const dx = event.clientX - rect.left - rect.width / 2
    const dy = event.clientY - rect.top - rect.height / 2
    const local = matrix.inverse().transformPoint(new DOMPoint(dx + matrix.e, dy + matrix.f))
    if (Math.abs(local.x) > target.offsetWidth / 2 || Math.abs(local.y) > target.offsetHeight / 2) { lens.value = null; return }
    const geometry = magnifierGeometry(rect, { width: target.offsetWidth, height: target.offsetHeight }, { x: event.clientX, y: event.clientY }, lensSize, 2)
    const hostRect = host.getBoundingClientRect()
    lens.value = {
      src: target.currentSrc || target.src,
      outer: {
        left: `${Math.max(0, Math.min(hostRect.width - lensSize, event.clientX - hostRect.left + 20))}px`,
        top: `${Math.max(0, Math.min(hostRect.height - lensSize, event.clientY - hostRect.top + 20))}px`,
      },
      inner: {
        width: `${geometry.width}px`,
        height: `${geometry.height}px`,
        left: `${geometry.left}px`,
        top: `${geometry.top}px`,
        transform: `matrix(${matrix.a}, ${matrix.b}, ${matrix.c}, ${matrix.d}, 0, 0)`,
        filter: filter.value,
      },
    }
  })
}

function placePanel() {
  const toolbar = host?.querySelector<HTMLElement>('.mrr-floating-viewer-toolbar')
  const el = panel.value
  if (!host || !toolbar || !el) { return }
  const inset = 8
  const gap = 8
  // A tall strip generally has little vertical room. Anchor its popover to
  // the inward-facing side, falling back to the existing vertical placement.
  if (toolbar.classList.contains('is-toolbar-vertical')) {
    const left = toolbar.offsetLeft - inset - gap
    const right = host.clientWidth - toolbar.offsetLeft - toolbar.offsetWidth - inset - gap
    if (Math.max(left, right) >= el.offsetWidth) {
      el.style.maxHeight = `${host.clientHeight - 2 * inset}px`
      el.style.left = `${right >= left ? toolbar.offsetLeft + toolbar.offsetWidth + gap : toolbar.offsetLeft - el.offsetWidth - gap}px`
      el.style.top = `${Math.max(inset, Math.min(host.clientHeight - el.offsetHeight - inset, toolbar.offsetTop))}px`
      el.style.right = 'auto'
      el.style.bottom = 'auto'
      return
    }
  }
  const availableBottom = host.clientHeight - toolbar.offsetTop - toolbar.offsetHeight - gap - inset
  const availableTop = toolbar.offsetTop - gap - inset
  const below = availableBottom >= el.offsetHeight || availableBottom >= availableTop
  const available = Math.max(0, below ? availableBottom : availableTop)
  el.style.maxHeight = `${available}px`
  const x = Math.max(inset, Math.min(host.clientWidth - el.offsetWidth - inset, toolbar.offsetLeft + toolbar.offsetWidth - el.offsetWidth))
  const y = below ? toolbar.offsetTop + toolbar.offsetHeight + gap : toolbar.offsetTop - el.offsetHeight - gap
  el.style.left = `${x}px`
  el.style.top = `${Math.max(inset, y)}px`
  el.style.right = 'auto'
  el.style.bottom = 'auto'
}
watch(panel, (el) => {
  panelObserver?.disconnect()
  if (!el) { return }
  void nextTick(placePanel)
  if (typeof ResizeObserver !== 'undefined') {
    panelObserver = new ResizeObserver(placePanel)
    panelObserver.observe(el)
  }
})

function applyFilter() {
  host?.style.setProperty('--mrr-reader-filter', filter.value)
  emit('changed', enhanced.value && !original.value)
  clearLens()
}
watch(filter, applyFilter)
watch(() => props.magnifier, clearLens)
watch(() => props.src, () => { reset(); clearLens() })
onMounted(() => {
  host = root.value?.closest<HTMLElement>(props.inline ? '.preview-panel' : '.el-image-viewer__wrapper') ?? null
  host?.classList.add('mrr-reader-tools-host')
  host?.addEventListener('mrr-toolbar-position', placePanel)
  window.addEventListener('resize', placePanel)
  host?.addEventListener('pointermove', onPointerMove)
  host?.addEventListener('pointerleave', clearLens)
  host?.addEventListener('pointerdown', clearLens)
  host?.addEventListener('scroll', clearLens, true)
  host?.addEventListener('wheel', clearLens, true)
  applyFilter()
})
onBeforeUnmount(() => {
  clearLens()
  host?.removeEventListener('pointermove', onPointerMove)
  host?.removeEventListener('pointerleave', clearLens)
  host?.removeEventListener('pointerdown', clearLens)
  host?.removeEventListener('scroll', clearLens, true)
  host?.removeEventListener('wheel', clearLens, true)
  host?.style.removeProperty('--mrr-reader-filter')
  host?.classList.remove('mrr-reader-tools-host')
  host?.removeEventListener('mrr-toolbar-position', placePanel)
  window.removeEventListener('resize', placePanel)
  panelObserver?.disconnect()
})
</script>

<template>
  <div ref="root" class="reader-display-tools">
    <section v-if="props.open" ref="panel" class="reader-adjustments" aria-label="影像显示增强" @keydown.stop @keydown.esc.prevent="emit('close')" @wheel.stop>
      <header class="reader-adjustments-header">
        <strong>影像显示增强</strong>
        <button type="button" class="reader-adjustments-close" aria-label="关闭" title="关闭" @click="emit('close')">
          <X :size="16" />
        </button>
      </header>
      <div class="reader-adjustments-body">
        <p class="reader-adjustments-note">
          仅调整显示，不修改原件或导出。
        </p>
        <div class="reader-adjustments-group">
          <label>
            <span>亮度 <output>{{ settings.brightness }}%</output></span>
            <input v-model.number="settings.brightness" type="range" min="50" max="150" step="5" aria-label="亮度" :style="{ '--range-progress': `${settings.brightness - 50}%` }">
          </label>
          <label>
            <span>对比度 <output>{{ settings.contrast }}%</output></span>
            <input v-model.number="settings.contrast" type="range" min="50" max="150" step="5" aria-label="对比度" :style="{ '--range-progress': `${settings.contrast - 50}%` }">
          </label>
        </div>
        <div class="reader-adjustments-options">
          <el-checkbox v-model="settings.grayscale">
            灰度
          </el-checkbox>
          <el-checkbox v-model="settings.invert">
            反色
          </el-checkbox>
        </div>
      </div>
      <footer class="reader-adjustments-footer">
        <el-button size="small" :aria-pressed="original" :disabled="!enhanced" @click="original = !original">
          {{ original ? '恢复增强' : '查看原图' }}
        </el-button>
        <el-button size="small" @click="reset">
          恢复默认
        </el-button>
      </footer>
    </section>
    <div v-if="lens && props.magnifier" class="reader-magnifier-lens" :style="lens.outer" aria-hidden="true">
      <img :src="lens.src" :style="lens.inner" alt="" draggable="false">
      <span>2×</span>
    </div>
  </div>
</template>

<style scoped>
.reader-display-tools {
  pointer-events: none;
}

.reader-adjustments {
  position: absolute;
  right: 24px;
  bottom: 116px;
  z-index: 2;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  width: min(300px, calc(100% - 16px));
  padding: 12px;
  overflow: hidden;
  font-size: var(--mrr-font-size-sm);
  font-weight: 400;
  line-height: 1.45;
  color: var(--text-primary);
  pointer-events: auto;
  background: var(--mrr-popover);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-lg);
  box-shadow: var(--mrr-shadow-md);
}

.reader-adjustments-header,
.reader-adjustments label > span {
  display: flex;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
}

.reader-adjustments-header {
  flex: none;
  margin-bottom: 4px;
}

.reader-adjustments-header strong {
  font-weight: 600;
}

.reader-adjustments-close {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  color: var(--text-secondary);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.reader-adjustments-close:hover {
  background: var(--mrr-control-bg-hover);
}

.reader-adjustments-body {
  display: grid;
  gap: 12px;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.reader-adjustments-group {
  display: grid;
  gap: 8px;
}

.reader-adjustments label {
  display: grid;
  gap: 4px;
}

.reader-adjustments output {
  min-width: 44px;
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  text-align: right;
}

.reader-adjustments input[type="range"] {
  width: 100%;
  height: 20px;
  margin: 0;
  appearance: none;
  cursor: pointer;
  background: transparent;
}

.reader-adjustments input[type="range"]::-webkit-slider-runnable-track {
  height: 4px;
  background: linear-gradient(to right, var(--mrr-primary) var(--range-progress), var(--divider) var(--range-progress));
  border-radius: 2px;
}

.reader-adjustments input[type="range"]::-webkit-slider-thumb {
  box-sizing: border-box;
  width: 14px;
  height: 14px;
  margin-top: -5px;
  appearance: none;
  background: var(--surface);
  border: 2px solid var(--mrr-primary);
  border-radius: 50%;
}

.reader-adjustments input[type="range"]::-moz-range-track {
  height: 4px;
  background: var(--divider);
  border-radius: 2px;
}

.reader-adjustments input[type="range"]::-moz-range-progress {
  height: 4px;
  background: var(--mrr-primary);
}

.reader-adjustments input[type="range"]::-moz-range-thumb {
  box-sizing: border-box;
  width: 14px;
  height: 14px;
  background: var(--surface);
  border: 2px solid var(--mrr-primary);
  border-radius: 50%;
}

.reader-adjustments-close:focus-visible,
.reader-adjustments input[type="range"]:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

.reader-adjustments-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.reader-adjustments-options {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.reader-adjustments-options :deep(.el-checkbox) {
  height: 28px;
  margin: 0;
}

.reader-adjustments-footer {
  display: flex;
  flex: none;
  gap: 8px;
  justify-content: space-between;
  padding-top: 10px;
  margin-top: 10px;
  border-top: 1px solid var(--divider);
}

.reader-adjustments-footer :deep(.el-button) {
  flex: 1;
  min-width: 0;
  margin: 0;
}

.reader-magnifier-lens {
  position: absolute;
  z-index: 3;
  box-sizing: content-box;
  width: 180px;
  height: 180px;
  overflow: hidden;
  pointer-events: none;
  background: var(--surface);
  border: 2px solid var(--mrr-primary);
  border-radius: var(--mrr-radius-lg);
  box-shadow: var(--mrr-shadow-md);
}

.reader-magnifier-lens img {
  position: absolute;
  max-width: none;
  max-height: none;
  user-select: none;
}

.reader-magnifier-lens span {
  position: absolute;
  right: 4px;
  bottom: 4px;
  padding: 2px 4px;
  font-size: 11px;
  color: var(--text-primary);
  background: var(--surface);
  border-radius: 4px;
}
</style>
