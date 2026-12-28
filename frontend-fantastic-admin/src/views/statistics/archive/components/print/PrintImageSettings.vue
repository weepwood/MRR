<script setup lang="ts">
import type { GalleryImage } from '../../types'
import type { PrintEnhancement } from '../../utils/print-enhancement'
import { Redo2, RotateCcw, Undo2 } from 'lucide-vue-next'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { defaultEnhancement, enhancementActive, toneMapping } from '../../utils/print-enhancement'
import { analyzeOriginalImage } from '../../utils/print-output'
import ParameterControl from '../ParameterControl.vue'
import PrintToneLevels from './PrintToneLevels.vue'

const props = defineProps<{
  count: number
  singleSource: GalleryImage | null
  printing: boolean
  preparing: boolean
  canUndo: boolean
  canRedo: boolean
}>()
const emit = defineEmits<{ undo: [], redo: [] }>()
const effect = defineModel<PrintEnhancement>({ required: true })
const defaults = defaultEnhancement()
const textPreset = { ...defaults, textDarken: 65, cleanBackground: 60, sharpness: 20 }
const basic = [
  { key: 'brightness', label: '亮度', min: -50, max: 50, step: 1 },
  { key: 'contrast', label: '对比度', min: -50, max: 50, step: 1 },
  { key: 'gamma', label: '伽马', min: 0.5, max: 2, step: 0.1 },
  { key: 'textDarken', label: '文字加深', min: 0, max: 100, step: 5 },
  { key: 'cleanBackground', label: '背景净化', min: 0, max: 100, step: 5 },
  { key: 'sharpness', label: '锐化', min: 0, max: 100, step: 5 },
] as const
const scan = [
  { key: 'backgroundNormalize', label: '纸面背景归一化' },
  { key: 'illumination', label: '光照校正' },
  { key: 'denoise', label: '中值降噪' },
  { key: 'localContrast', label: '局部文字对比度' },
] as const
const basicDefaults = Object.fromEntries(basic.map(({ key }) => [key, defaults[key]]))
const scanDefaults = { ...Object.fromEntries(scan.map(({ key }) => [key, defaults[key]])), preserveColor: defaults.preserveColor, localRadius: defaults.localRadius, sauvolaK: defaults.sauvolaK, threshold: defaults.threshold }
const active = computed(() => enhancementActive(effect.value))
const binary = computed(() => !['color', 'gray'].includes(effect.value.mode))

function matches(patch: Partial<PrintEnhancement>) {
  return (Object.keys(patch) as (keyof PrintEnhancement)[]).every(key => effect.value[key] === patch[key])
}
function update(patch: Partial<PrintEnhancement>) {
  if (!props.printing && !matches(patch)) { effect.value = { ...effect.value, ...patch } }
}

const toneCurve = computed(() => Array.from({ length: 65 }, (_, i) => {
  const x = i * 255 / 64
  const e = effect.value
  const y = toneMapping(x, e) / 255
  return `${String(10 + i * 220 / 64)},${String(80 - y * 70)}`
}).join(' '))

const advice = ref<Awaited<ReturnType<typeof analyzeOriginalImage>> | null>(null)
const adviceBusy = ref(false)
const adviceError = ref('')
let adviceController: AbortController | undefined
function clearAdvice() {
  adviceController?.abort()
  adviceController = undefined
  advice.value = null
  adviceBusy.value = false
  adviceError.value = ''
}
// Never reuse one page's advice for a changed selection or a closed dialog.
onBeforeUnmount(clearAdvice)
watch(() => props.singleSource, clearAdvice, { flush: 'sync' })
async function requestAdvice() {
  if (!props.singleSource?.imageUrl || props.printing || props.preparing || adviceBusy.value) { return }
  clearAdvice()
  const current = new AbortController()
  adviceController = current
  adviceBusy.value = true
  const timeout = setTimeout(() => {
    if (adviceController === current) {
      clearAdvice()
      adviceError.value = '分析超时，请手动调整或保持原图'
    }
  }, 15000)
  try {
    const result = await analyzeOriginalImage(props.singleSource.imageUrl, current.signal)
    if (adviceController === current && !current.signal.aborted) { advice.value = result }
  }
  catch {
    if (adviceController === current && !current.signal.aborted) { adviceError.value = '无法分析原始影像，请手动调整或保持原图' }
  }
  finally {
    clearTimeout(timeout)
    if (adviceController === current) { adviceBusy.value = false; adviceController = undefined }
  }
}
function applyAdvice() {
  if (!props.singleSource || !advice.value || props.preparing || adviceBusy.value) { return }
  update(advice.value.settings)
}
</script>

<template>
  <div class="print-image-settings">
    <div class="effect-heading">
      <span class="effect-scope" :class="{ active }">{{ active ? '增强副本' : '原始效果' }}</span>
      <span>本次输出 {{ count }} 张</span>
      <div class="effect-history">
        <el-button text size="small" :icon="Undo2" aria-label="撤销影像调整" title="撤销影像调整" :disabled="!canUndo || printing" @click="emit('undo')" />
        <el-button text size="small" :icon="Redo2" aria-label="重做影像调整" title="重做影像调整" :disabled="!canRedo || printing" @click="emit('redo')" />
      </div>
    </div>
    <div class="effect-actions">
      <el-button size="small" plain :type="matches(defaults) ? 'primary' : 'default'" :aria-pressed="matches(defaults)" title="只复位影像参数，保留排版" @click="update(defaults)">
        原始影像
      </el-button>
      <el-button size="small" plain :type="matches(textPreset) ? 'primary' : 'default'" :aria-pressed="matches(textPreset)" title="加深文字、净化背景并锐化，替换现有增强参数" @click="update(textPreset)">
        文字清晰
      </el-button>
      <el-button
        size="small" aria-label="分析原图并推荐参数" :loading="adviceBusy" :disabled="!singleSource || printing || preparing"
        :title="singleSource ? '分析原图并推荐参数，需要手动应用' : '仅支持单张影像分析'" @click="requestAdvice"
      >
        {{ singleSource ? '分析原图' : '单张分析' }}
      </el-button>
    </div>
    <p v-if="adviceError" class="effect-warning" role="alert">
      {{ adviceError }}
    </p>
    <div v-if="advice" class="effect-advice" role="status" aria-label="原图分析建议">
      <strong>{{ advice.reason }}</strong>
      <span>纸面背景归一化 {{ advice.settings.backgroundNormalize }} · 局部文字对比度 {{ advice.settings.localContrast }} · 彩色保留</span>
      <span>建议来自缩小样本，可能漏判照片、浅色印章和细笔迹。请核对原图后再应用。</span>
      <el-button size="small" :disabled="printing || preparing" @click="applyAdvice">
        应用建议（替换增强参数）
      </el-button>
    </div>
    <div class="effect-mode">
      <span>色彩模式</span>
      <el-select :model-value="effect.mode" aria-label="影像色彩模式" popper-class="print-studio-popper" @update:model-value="update({ mode: $event })">
        <el-option label="彩色" value="color" />
        <el-option label="灰度" value="gray" />
        <el-option label="黑白二值化" value="binary" />
        <el-option label="Otsu 自动二值化" value="otsu" />
        <el-option label="自适应二值化" value="adaptive" />
        <el-option label="Sauvola 局部二值化" value="sauvola" />
      </el-select>
    </div>
    <p v-if="binary" class="effect-warning" role="status">
      二值化可能丢失浅色签名、印章及灰阶细节，请核对原图。{{ effect.mode === 'otsu' ? '光照不均时可能出现大面积黑底。' : '' }}
    </p>
    <p v-else-if="effect.mode === 'gray'" class="effect-warning" role="status">
      灰度输出不保留颜色，请核对印章和笔迹。
    </p>
    <p v-else class="effect-hint">
      只调整输出副本。松开滑块后更新预览。
    </p>
    <section class="print-inspector-group" aria-label="基础调整">
      <header>
        <h4>基础调整</h4>
        <el-button text size="small" :icon="RotateCcw" :disabled="matches(basicDefaults)" aria-label="复位基础调整" @click="update(basicDefaults)">
          复位
        </el-button>
      </header>
      <ParameterControl
        v-for="field in basic" :key="field.key" :model-value="effect[field.key]" :default-value="defaults[field.key]"
        :label="field.label" :min="field.min" :max="field.max" :step="field.step" @update:model-value="update({ [field.key]: $event })"
      />
    </section>
    <section class="print-inspector-group" aria-label="专业色阶">
      <h4>专业色阶</h4>
      <svg viewBox="0 0 240 90" class="print-tone-curve" role="img" aria-label="亮度、对比度、黑白场及伽马映射曲线">
        <path d="M10 80H230 M10 80V10 M10 80L230 10" stroke="currentColor" opacity=".25" fill="none" />
        <polyline :points="toneCurve" fill="none" stroke="var(--color-primary)" stroke-width="2" />
      </svg>
      <PrintToneLevels :black="effect.blackPoint" :white="effect.whitePoint" @update:levels="update({ blackPoint: $event[0], whitePoint: $event[1] })" />
    </section>
    <section class="print-inspector-group" aria-label="扫描文档增强">
      <header>
        <h4>扫描文档增强</h4>
        <el-button text size="small" :icon="RotateCcw" :disabled="matches(scanDefaults)" aria-label="复位扫描文档增强" @click="update(scanDefaults)">
          复位
        </el-button>
      </header>
      <el-checkbox :model-value="effect.mode === 'color' && effect.preserveColor" :disabled="effect.mode !== 'color'" @update:model-value="update({ preserveColor: $event === true })">
        保护明显彩色印章与笔迹
      </el-checkbox>
      <template v-for="field in scan" :key="field.key">
        <ParameterControl
          :model-value="effect[field.key]" :default-value="defaults[field.key]" :label="field.label" :min="0" :max="100" :step="5"
          @update:model-value="update({ [field.key]: $event })"
        />
        <p v-if="field.key === 'backgroundNormalize' && effect.backgroundNormalize" class="effect-hint">
          纸面提亮可能影响深色区域和照片，与光照校正叠加可能过亮。
        </p>
      </template>
      <ParameterControl v-if="effect.mode === 'adaptive' || effect.mode === 'sauvola' || effect.illumination || effect.localContrast" :model-value="effect.localRadius" :default-value="defaults.localRadius" :min="3" :max="127" label="局部窗口半径" @update:model-value="update({ localRadius: $event })" />
      <ParameterControl v-if="effect.mode === 'sauvola'" :model-value="effect.sauvolaK" :default-value="defaults.sauvolaK" :min="0.05" :max="0.5" :step="0.05" :precision="2" label="Sauvola 系数" @update:model-value="update({ sauvolaK: $event })" />
      <ParameterControl v-if="effect.mode === 'binary' || effect.mode === 'adaptive'" :model-value="effect.threshold" :default-value="defaults.threshold" :min="0" :max="255" label="二值化阈值" @update:model-value="update({ threshold: $event })" />
    </section>
  </div>
</template>

<style scoped>
.print-image-settings { display: flex; flex-direction: column; gap: 8px; min-width: 0; font-size: 12px; color: var(--text-primary); }

.effect-heading,
.print-inspector-group header { display: flex; gap: 8px; align-items: center; justify-content: space-between; }
.effect-heading { font-variant-numeric: tabular-nums; color: var(--text-secondary); }
.effect-scope { padding: 3px 7px; font-weight: 500; background: var(--surface-muted); border-radius: var(--mrr-control-radius); }
.effect-history { display: flex; flex: none; margin-left: auto; }
.effect-history :deep(.el-button) { width: 28px; height: 28px; padding: 0; margin: 0; }
.effect-actions { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 6px; }
.effect-actions :deep(.el-button) { min-width: 0; padding-inline: 3px; margin: 0; font-size: 12px; }

.effect-scope.active,
.effect-actions :deep(.el-button[aria-pressed="true"]) { font-weight: 600; color: var(--mrr-primary); background: hsl(var(--primary) / 9%); border-color: hsl(var(--primary) / 30%); }
.effect-mode { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 12px; align-items: center; }

.effect-advice,
.effect-hint,
.effect-warning { margin: 0; font-size: 12px; line-height: 1.55; color: var(--text-secondary); }
.effect-advice { display: grid; gap: 6px; padding: 10px; background: var(--surface-muted); border-radius: var(--mrr-control-radius); }
.effect-warning { padding: 8px; color: var(--text-primary); background: var(--el-color-warning-light-9); border-radius: var(--mrr-control-radius); }
.print-inspector-group { display: flex; flex-direction: column; gap: 6px; min-width: 0; padding-top: 8px; border-top: 1px solid var(--divider); }
.print-inspector-group h4 { margin: 0; font-size: 13px; font-weight: 600; color: var(--mrr-card-foreground); }
.print-inspector-group header :deep(.el-button) { height: 26px; padding-inline: 4px; }
.print-tone-curve { width: 100%; height: 90px; }
</style>
