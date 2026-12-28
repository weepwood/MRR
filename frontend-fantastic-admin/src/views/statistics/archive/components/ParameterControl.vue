<script setup lang="ts">
import { RotateCcw } from 'lucide-vue-next'
import { computed, ref, watch } from 'vue'

const props = withDefaults(defineProps<{
  modelValue: number
  label: string
  min: number
  max: number
  step?: number
  precision?: number
  disabled?: boolean
  live?: boolean
  unit?: string
  defaultValue?: number
}>(), { step: 1, disabled: false })
const emit = defineEmits<{ 'update:modelValue': [value: number] }>()
const draft = ref(props.modelValue)
watch(() => [props.modelValue, props.min, props.max, props.disabled], () => { draft.value = props.modelValue }, { flush: 'sync' })
const fillStyle = computed(() => {
  const ratio = (value: number) => props.max === props.min ? 0 : Math.max(0, Math.min(100, (value - props.min) / (props.max - props.min) * 100))
  const start = ratio(props.defaultValue ?? props.min)
  const end = ratio(draft.value)
  return { '--parameter-start': `${Math.min(start, end)}%`, '--parameter-end': `${Math.max(start, end)}%`, '--parameter-default-ratio': ratio(props.defaultValue ?? props.min) / 100 }
})
function preview(event: Event) {
  const value = (event.target as HTMLInputElement).valueAsNumber
  // 阅读只预览 CSS 效果。打印拖动中只更新数字，不触发批量处理。
  if (props.live) { commit(value) }
  else { draft.value = value }
}
function commit(value: number | undefined) {
  if (props.disabled || value === undefined || !Number.isFinite(value)) { draft.value = props.modelValue; return }
  draft.value = Math.max(props.min, Math.min(props.max, value))
  if (draft.value !== props.modelValue) { emit('update:modelValue', draft.value) }
}
</script>

<template>
  <div class="parameter-control" :class="{ 'is-disabled': disabled, 'is-adjusted': defaultValue !== undefined && draft !== defaultValue }">
    <span class="parameter-label">{{ label }}<small v-if="unit && !live"> {{ unit }}</small></span>
    <el-button v-if="defaultValue !== undefined" class="parameter-reset" text size="small" :icon="RotateCcw" :aria-label="`复位${label}`" :title="`恢复默认值 ${defaultValue}`" :disabled="disabled || draft === defaultValue" @click="commit(defaultValue)" />
    <div class="parameter-track" :style="fillStyle">
      <input
        class="parameter-slider" type="range" :aria-valuetext="unit ? `${draft}${unit}` : undefined" :aria-label="`${label}滑块`" :value="draft" :min="min" :max="max" :step="step" :disabled="disabled || min === max"
        @input="preview" @change="commit(($event.target as HTMLInputElement).valueAsNumber)" @pointercancel="draft = modelValue"
      >
      <span v-if="defaultValue !== undefined" class="parameter-default" aria-hidden="true" />
    </div>
    <el-input-number :model-value="draft" :aria-label="label" :min="min" :max="max" :step="step" :precision="precision" :disabled="disabled" :controls="false" size="small" @update:model-value="commit">
      <template v-if="unit && live" #suffix>
        <span class="parameter-unit">{{ unit }}</span>
      </template>
    </el-input-number>
  </div>
</template>

<style scoped>
.parameter-control { display: grid; grid-template-columns: minmax(0, 1fr) 64px 24px; gap: 0 8px; align-items: center; min-height: 40px; font-size: 12px; }
.parameter-label { grid-row: 1; grid-column: 1; min-width: 0; overflow-wrap: anywhere; }
.parameter-unit { font-size: 12px; color: var(--text-secondary); }
.parameter-label small { font-size: 11px; color: var(--text-secondary); }
.parameter-reset { grid-row: 1; grid-column: 3; width: 24px; height: 22px; padding: 0; }
.parameter-track { position: relative; display: flex; grid-row: 2; grid-column: 1 / -1; align-items: center; min-width: 0; height: 20px; margin-inline: 2px; }
.parameter-slider { width: 100%; min-width: 0; height: 20px; margin: 0; appearance: none; cursor: pointer; background: transparent; }
.parameter-slider::-webkit-slider-runnable-track { height: 5px; background: linear-gradient(to right, var(--divider) 0 var(--parameter-start), var(--color-primary) var(--parameter-start) var(--parameter-end), var(--divider) var(--parameter-end) 100%); border-radius: 5px; }
.parameter-slider::-webkit-slider-thumb { width: 14px; height: 14px; margin-top: -4.5px; appearance: none; background: hsl(var(--background)); border: 2px solid var(--color-primary); border-radius: 50%; }
.parameter-slider::-moz-range-track { height: 5px; background: linear-gradient(to right, var(--divider) 0 var(--parameter-start), var(--color-primary) var(--parameter-start) var(--parameter-end), var(--divider) var(--parameter-end) 100%); border-radius: 5px; }
.parameter-slider::-moz-range-thumb { width: 10px; height: 10px; background: hsl(var(--background)); border: 2px solid var(--color-primary); border-radius: 50%; }
.parameter-slider:focus-visible { outline: 2px solid var(--color-primary); outline-offset: 2px; border-radius: 3px; }
.parameter-slider:disabled { cursor: not-allowed; opacity: 0.45; }
.parameter-default { position: absolute; top: 17px; left: calc(7px + (100% - 14px) * var(--parameter-default-ratio, 0)); width: 1px; height: 4px; pointer-events: none; background: var(--text-secondary); }
.parameter-control :deep(.el-input-number) { grid-row: 1; grid-column: 2; width: 100%; min-width: 0; }
.parameter-control :deep(.el-input__wrapper) { padding-inline: 5px; }
.parameter-control :deep(.el-input__inner) { font-variant-numeric: tabular-nums; }
.is-adjusted .parameter-label { font-weight: 600; color: var(--mrr-primary); }
.is-disabled .parameter-label { color: var(--text-secondary); }
</style>
