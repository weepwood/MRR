<script setup lang="ts">
import type { PrintSettings } from '../../utils/print-document'
import { computed, ref, watch } from 'vue'
import { PRINT_PAPERS } from '../../utils/print-document'

type Side = keyof PrintSettings['margins']
const props = defineProps<{ margins: PrintSettings['margins'], paper: PrintSettings['paper'], orientation: PrintSettings['orientation'], linked: boolean, disabled: boolean }>()
const emit = defineEmits<{ change: [margins: PrintSettings['margins']] }>()
const draft = ref({ ...props.margins })
const active = ref<Side | null>(null)
const svg = ref<SVGSVGElement>()
const sides = ['top', 'bottom', 'left', 'right'] as const
const dims = computed(() => {
  const [a, b] = PRINT_PAPERS[props.paper]
  const [w, h] = props.orientation === 'portrait' ? [a, b] : [b, a]
  const scale = Math.min(168 / w, 112 / h)
  return { x: 110 - w * scale / 2, y: 64 - h * scale / 2, w: w * scale, h: h * scale, scale }
})
watch(() => [props.margins, props.paper, props.orientation, props.linked, props.disabled], () => { active.value = null; draft.value = { ...props.margins } }, { deep: true, flush: 'sync' })
const inner = computed(() => ({ x: dims.value.x + draft.value.left * dims.value.scale, y: dims.value.y + draft.value.top * dims.value.scale, w: Math.max(0, dims.value.w - (draft.value.left + draft.value.right) * dims.value.scale), h: Math.max(0, dims.value.h - (draft.value.top + draft.value.bottom) * dims.value.scale) }))
function handle(side: Side) {
  const r = inner.value
  return { x: side === 'left' ? r.x : side === 'right' ? r.x + r.w : r.x + r.w / 2, y: side === 'top' ? r.y : side === 'bottom' ? r.y + r.h : r.y + r.h / 2 }
}
function update(event: PointerEvent) {
  if (!active.value || !svg.value || props.disabled) { return }
  const matrix = svg.value.getScreenCTM()
  if (!matrix) { return }
  const point = svg.value.createSVGPoint(); point.x = event.clientX; point.y = event.clientY
  const p = point.matrixTransform(matrix.inverse()); const d = dims.value
  const distance = active.value === 'top' ? p.y - d.y : active.value === 'bottom' ? d.y + d.h - p.y : active.value === 'left' ? p.x - d.x : d.x + d.w - p.x
  const value = Math.max(0, Math.min(50, Math.round(distance / d.scale)))
  draft.value = props.linked ? { top: value, bottom: value, left: value, right: value } : { ...draft.value, [active.value]: value }
}
function start(side: Side, event: PointerEvent) {
  if (props.disabled || event.button !== 0) { return }
  active.value = side; (event.currentTarget as SVGElement).setPointerCapture(event.pointerId)
}
function finish() { if (active.value) { active.value = null; emit('change', { ...draft.value }) } }
function cancel() { active.value = null; draft.value = { ...props.margins } }
</script>

<template>
  <div class="margin-map">
    <svg ref="svg" viewBox="0 0 220 128" role="img" aria-label="页边距示意图，可拖动四边，或使用下方精确输入">
      <rect :x="dims.x" :y="dims.y" :width="dims.w" :height="dims.h" fill="#fff" stroke="var(--mrr-border)" />
      <rect :x="inner.x" :y="inner.y" :width="inner.w" :height="inner.h" fill="var(--color-primary)" fill-opacity=".08" stroke="var(--color-primary)" stroke-dasharray="3 2" />
      <g v-for="side in sides" :key="side" :data-side="side" class="margin-handle" :class="side" :transform="`translate(${handle(side).x},${handle(side).y})`" @pointerdown.prevent="start(side, $event)" @pointermove="update" @pointerup="finish" @pointercancel="cancel" @lostpointercapture="cancel">
        <rect x="-10" y="-10" width="20" height="20" fill="transparent" />
        <rect :x="side === 'top' || side === 'bottom' ? -7 : -2" :y="side === 'top' || side === 'bottom' ? -2 : -7" :width="side === 'top' || side === 'bottom' ? 14 : 4" :height="side === 'top' || side === 'bottom' ? 4 : 14" rx="2" fill="var(--color-primary)" />
      </g>
    </svg>
    <span>{{ draft.top }} / {{ draft.right }} / {{ draft.bottom }} / {{ draft.left }} mm</span>
  </div>
</template>

<style scoped>
.margin-map { display: flex; flex-direction: column; gap: 2px; align-items: center; padding: 4px; font-size: 11px; color: var(--text-secondary); background: var(--surface-muted); border-radius: var(--mrr-radius-md); }
.margin-map svg { width: 100%; max-height: 136px; }
.margin-handle { touch-action: none; cursor: ns-resize; }

.margin-handle.left,
.margin-handle.right { cursor: ew-resize; }
</style>
