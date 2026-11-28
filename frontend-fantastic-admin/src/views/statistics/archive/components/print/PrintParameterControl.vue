<script setup lang="ts">
import { ref, watch } from 'vue'

const props = withDefaults(defineProps<{
  modelValue: number
  label: string
  min: number
  max: number
  step?: number
  precision?: number
  disabled?: boolean
  unit?: string
}>(), { step: 1, disabled: false })
const emit = defineEmits<{ 'update:modelValue': [value: number] }>()
const draft = ref(props.modelValue)
watch(() => [props.modelValue, props.min, props.max, props.disabled], () => { draft.value = props.modelValue }, { flush: 'sync' })
function preview(event: Event) { draft.value = (event.target as HTMLInputElement).valueAsNumber }
function commit(value: number | undefined) {
  if (props.disabled || value === undefined || !Number.isFinite(value)) { draft.value = props.modelValue; return }
  draft.value = Math.max(props.min, Math.min(props.max, value))
  if (draft.value !== props.modelValue) { emit('update:modelValue', draft.value) }
}
</script>

<template>
  <div class="print-parameter" :class="{ 'is-disabled': disabled }">
    <span class="parameter-label">{{ label }}<small v-if="unit"> {{ unit }}</small></span>
    <input
      class="parameter-slider" type="range" :aria-label="`${label}滑块`" :value="draft" :min="min" :max="max" :step="step" :disabled="disabled || min === max"
      @input="preview" @change="commit(($event.target as HTMLInputElement).valueAsNumber)" @pointercancel="draft = modelValue"
    >
    <el-input-number :model-value="draft" :aria-label="label" :min="min" :max="max" :step="step" :precision="precision" :disabled="disabled" :controls="false" size="small" @update:model-value="commit" />
  </div>
</template>

<style scoped>
.print-parameter { display: grid; grid-template-columns: minmax(72px, 1fr) minmax(48px, 1fr) 62px; gap: 8px; align-items: center; min-height: 30px; font-size: 12px; }
.parameter-label { min-width: 0; overflow-wrap: anywhere; }
.parameter-label small { font-size: 11px; color: var(--text-secondary); }
.parameter-slider { width: 100%; min-width: 0; margin: 0; accent-color: var(--color-primary); cursor: pointer; }
.parameter-slider:focus-visible { outline: 2px solid var(--color-primary); outline-offset: 2px; }
.parameter-slider:disabled { cursor: not-allowed; }
.print-parameter :deep(.el-input-number) { width: 100%; min-width: 0; }
.print-parameter :deep(.el-input__wrapper) { padding-inline: 5px; }
.print-parameter :deep(.el-input__inner) { font-variant-numeric: tabular-nums; }
.is-disabled .parameter-label { color: var(--text-secondary); }
</style>
