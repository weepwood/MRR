<script setup lang="ts">
import { RotateCcw } from 'lucide-vue-next'
import { ref, watch } from 'vue'

const props = defineProps<{ black: number, white: number }>()
const emit = defineEmits<{ 'update:levels': [value: [number, number]] }>()
const draft = ref<[number, number]>([props.black, props.white])
watch(() => [props.black, props.white], () => { draft.value = [props.black, props.white] }, { flush: 'sync' })
function preview(value: number | number[]) {
  if (Array.isArray(value)) { draft.value = [value[0], value[1]] }
}
function commit(value: number | number[]) {
  if (!Array.isArray(value) || value.length !== 2 || !value.every(Number.isFinite)) { return }
  const black = Math.min(254, Math.max(0, Math.round(value[0])))
  const white = Math.min(255, Math.max(black + 1, Math.round(value[1])))
  draft.value = [black, white]
  if (black !== props.black || white !== props.white) { emit('update:levels', [black, white]) }
}
function setBlack(value: number | undefined) { if (value !== undefined && Number.isFinite(value)) { commit([Math.min(value, draft.value[1] - 1), draft.value[1]]) } }
function setWhite(value: number | undefined) { if (value !== undefined && Number.isFinite(value)) { commit([draft.value[0], Math.max(value, draft.value[0] + 1)]) } }
</script>

<template>
  <div class="tone-levels">
    <div class="tone-label">
      <span>输入黑白场</span><el-button text size="small" :icon="RotateCcw" aria-label="复位黑白场" :disabled="black === 0 && white === 255" @click="commit([0, 255])" />
    </div>
    <el-slider :model-value="draft" range :min="0" :max="255" range-start-label="黑场滑块" range-end-label="白场滑块" aria-label="输入黑白场" class="mrr-compact-slider tone-slider" :show-tooltip="false" @update:model-value="preview" @change="commit" />
    <div class="tone-inputs">
      <label><span>黑场</span><el-input-number :model-value="draft[0]" :min="0" :max="draft[1] - 1" :controls="false" size="small" aria-label="黑场" @update:model-value="setBlack" /></label>
      <label><span>白场</span><el-input-number :model-value="draft[1]" :min="draft[0] + 1" :max="255" :controls="false" size="small" aria-label="白场" @update:model-value="setWhite" /></label>
    </div>
  </div>
</template>

<style scoped>
.tone-levels { display: flex; flex-direction: column; gap: 7px; min-width: 0; font-size: 12px; }
.tone-label { display: flex; align-items: center; justify-content: space-between; }
.tone-label :deep(.el-button) { width: 24px; height: 22px; padding: 0; }

/* 为两端的 36px 拖动热区各留出半个手柄，避免原始 0 / 255 时撑宽设置栏。 */
.tone-slider { width: auto; margin: 10px 18px; }
.tone-slider :deep(.el-slider__runway) { background: linear-gradient(to right, #000, #fff); border: 1px solid var(--divider); }
.tone-slider :deep(.el-slider__bar) { background: transparent; box-shadow: inset 0 0 0 1px var(--color-primary); }
.tone-inputs { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.tone-inputs label { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 6px; align-items: center; min-width: 0; }
.tone-inputs label > span { white-space: nowrap; }
.tone-inputs :deep(.el-input-number) { width: 100%; min-width: 0; }
</style>
