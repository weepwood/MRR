<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { comparePrintPixels, PRINT_COMPARE_EDGE } from '../../utils/print-compare'

const props = defineProps<{
  original: string
  output?: string
  securityMark: string
  securityOpacity: number
}>()
const mode = ref<'split' | 'wipe'>('split')
const zoom = ref(1)
const x = ref(50)
const y = ref(50)
const divider = ref(50)
const stage = ref<HTMLElement>()
const metrics = ref<ReturnType<typeof comparePrintPixels> | null>(null)
const message = ref('正在加载对照影像…')
const imageError = ref(false)
watch(() => props.output, () => {
  metrics.value = null
  imageError.value = false
  message.value = '正在加载对照影像…'
})
const sources = computed(() => [{ name: '原图', url: props.original }, { name: '增强结果', url: props.output }])
const transform = computed(() => ({ transform: `scale(${zoom.value})`, transformOrigin: `${x.value}% ${y.value}%` }))
const maxBin = computed(() => metrics.value ? Math.max(1, ...metrics.value.originalHistogram, ...metrics.value.outputHistogram) : 1)
function histogramLine(values: number[]) {
  return values.map((v, i) => `${i * 252 / 63},${64 - v * 60 / maxBin.value}`).join(' ')
}
function dragDivider(event: PointerEvent) {
  const rect = stage.value?.getBoundingClientRect()
  if (!rect?.width) { return }
  divider.value = Math.round(Math.max(0, Math.min(100, (event.clientX - rect.left) / rect.width * 100)))
}
function startDrag(event: PointerEvent) {
  if (event.button !== 0) { return }
  ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
  dragDivider(event)
}
function moveDrag(event: PointerEvent) {
  if ((event.currentTarget as HTMLElement).hasPointerCapture(event.pointerId)) { dragDivider(event) }
}
function resetView() { zoom.value = 1; x.value = y.value = divider.value = 50 }
function onError(event: Event) {
  if (!stage.value?.contains(event.target as Node)) { return }
  imageError.value = true
  metrics.value = null
  message.value = '对照影像加载失败，请返回纸张预览'
}
function readMetrics() {
  if (imageError.value || metrics.value) { return }
  const images = Array.from(stage.value?.querySelectorAll('img') || [])
  if (images.length !== 2 || images.some(image => !image.complete || !image.naturalWidth || !image.naturalHeight)) { return }
  const [original, output] = images
  if (original.naturalWidth !== output.naturalWidth || original.naturalHeight !== output.naturalHeight) { message.value = '影像尺寸不一致，无法进行逐位置对照统计'; return }
  const canvas = document.createElement('canvas')
  try {
    const ratio = Math.min(1, PRINT_COMPARE_EDGE / Math.max(original.naturalWidth, original.naturalHeight))
    canvas.width = Math.max(1, Math.round(original.naturalWidth * ratio))
    canvas.height = Math.max(1, Math.round(original.naturalHeight * ratio))
    const ctx = canvas.getContext('2d', { alpha: false, willReadFrequently: true })
    if (!ctx) { throw new Error('canvas') }
    const sample = (image: HTMLImageElement) => {
      ctx.fillStyle = '#fff'
      ctx.fillRect(0, 0, canvas.width, canvas.height)
      ctx.drawImage(image, 0, 0, canvas.width, canvas.height)
      return ctx.getImageData(0, 0, canvas.width, canvas.height).data
    }
    metrics.value = comparePrintPixels(sample(original), sample(output))
    message.value = ''
  }
  catch { message.value = '浏览器限制读取影像像素或统计不可用，仍可目视对照' }
  finally { canvas.width = canvas.height = 0 }
}
function percent(n: number) { return metrics.value ? `${(100 * n / metrics.value.count).toFixed(1)}%` : '—' }
</script>

<template>
  <section v-if="output" class="image-compare" aria-label="影像效果对照">
    <div class="compare-toolbar">
      <div class="compare-modes" role="group" aria-label="对照模式">
        <el-button size="small" :type="mode === 'split' ? 'primary' : 'default'" :aria-pressed="mode === 'split'" @click="mode = 'split'">
          左右分屏
        </el-button>
        <el-button size="small" :type="mode === 'wipe' ? 'primary' : 'default'" :aria-pressed="mode === 'wipe'" @click="mode = 'wipe'">
          滑动对照
        </el-button>
      </div>
      <label class="compare-control"><span>同步缩放 {{ Math.round(zoom * 100) }}%</span><input v-model.number="zoom" type="range" min="1" max="4" step="0.25" aria-label="同步缩放"></label>
      <el-button size="small" @click="resetView">
        复位
      </el-button>
    </div>
    <div ref="stage" class="compare-stage" :class="`mode-${mode}`" :style="{ '--wipe': `${divider}%` }">
      <div v-for="(source, i) in sources" :key="source.name" class="compare-pane" :class="`pane-${i}`">
        <img :src="source.url" :alt="source.name" referrerpolicy="no-referrer" :style="transform" @load="readMetrics" @error="onError">
        <div v-if="securityMark" class="compare-watermark" :style="{ opacity: securityOpacity / 100 }" aria-hidden="true">
          <span v-for="n in 9" :key="n">{{ securityMark.slice(0, 120) }}</span>
        </div>
      </div>
      <div v-if="mode === 'wipe'" class="compare-divider" aria-hidden="true" @pointerdown.prevent="startDrag" @pointermove="moveDrag" />
      <span class="compare-tag tag-original">原图</span>
      <span class="compare-tag tag-output">增强结果</span>
    </div>
    <div class="compare-toolbar compare-position">
      <label v-if="mode === 'wipe'" class="compare-control"><span>分界位置</span><input v-model.number="divider" type="range" min="0" max="100" aria-label="对照分界位置"></label>
      <label class="compare-control"><span>水平位置</span><input v-model.number="x" type="range" min="0" max="100" :disabled="zoom === 1" aria-label="同步水平位置"></label>
      <label class="compare-control"><span>垂直位置</span><input v-model.number="y" type="range" min="0" max="100" :disabled="zoom === 1" aria-label="同步垂直位置"></label>
    </div>
    <div class="compare-statistics">
      <p v-if="message" role="status" class="compare-note">
        {{ message }}
      </p>
      <template v-if="metrics">
        <div class="compare-histogram-heading">
          <strong>灰度分布</strong><span>原图（虚线） / 增强（实线）</span>
        </div>
        <svg viewBox="0 0 252 66" preserveAspectRatio="none" class="compare-histogram" role="img" aria-label="原图与增强结果灰度直方图">
          <path d="M0 64H252" stroke="currentColor" opacity=".25" />
          <polyline :points="histogramLine(metrics.originalHistogram)" fill="none" stroke="currentColor" stroke-dasharray="3 2" opacity=".7" />
          <polyline :points="histogramLine(metrics.outputHistogram)" fill="none" stroke="var(--color-primary)" />
        </svg>
        <div class="compare-values" aria-label="对照统计">
          <span>颜色变化 <b>{{ percent(metrics.changed) }}</b></span><span>新增纯黑 <b>{{ percent(metrics.newBlack) }}</b></span><span>新增纯白 <b>{{ percent(metrics.newWhite) }}</b></span><span>平均灰度差 <b>{{ metrics.meanDifference.toFixed(1) }}</b></span>
        </div>
        <p class="compare-note">
          最长边 512 像素的缩小样本（{{ metrics.count }} 点），并非原始像素级损失证明；新增极值需人工核对。
        </p>
      </template>
      <p class="compare-note">
        仅检查影像内容，不展示纸张排版或附加打印装饰；返回纸张预览后才可输出。
      </p>
    </div>
  </section>
</template>

<style scoped>
.image-compare { display: flex; flex: 1; flex-direction: column; gap: 8px; min-width: 0; min-height: 0; padding: 8px 12px; overflow: auto; }
.compare-toolbar { display: flex; flex: none; flex-wrap: wrap; gap: 8px; align-items: center; }
.compare-modes { display: flex; gap: 4px; }
.compare-modes > :deep(.el-button + .el-button) { margin-left: 0; }
.compare-control { display: flex; flex: 1; gap: 6px; align-items: center; min-width: 100px; font-size: 12px; white-space: nowrap; }
.compare-control input { width: 100%; min-width: 36px; accent-color: var(--color-primary); }
.compare-stage { position: relative; display: grid; flex: 1; grid-template-columns: 1fr 1fr; gap: 4px; min-height: 180px; overflow: hidden; background: var(--surface-muted); }
.compare-pane { position: relative; min-width: 0; min-height: 0; overflow: hidden; background: #fff; }
.compare-pane img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: contain; }
.mode-wipe { grid-template-columns: 1fr; }
.mode-wipe .compare-pane { grid-area: 1 / 1; }
.mode-wipe .pane-1 { clip-path: inset(0 0 0 var(--wipe)); }
.compare-divider { position: absolute; inset-block: 0; left: var(--wipe); z-index: 2; width: 16px; touch-action: none; cursor: ew-resize; transform: translateX(-50%); }
.compare-divider::before { position: absolute; inset-block: 0; left: 7px; width: 2px; content: ""; background: var(--color-primary); }
.compare-divider::after { position: absolute; top: 50%; left: 0; width: 16px; height: 28px; content: ""; background: var(--color-primary); border: 2px solid #fff; border-radius: 5px; transform: translateY(-50%); }
.compare-tag { position: absolute; top: 6px; z-index: 1; padding: 3px 7px; font-size: 11px; color: #fff; pointer-events: none; background: rgb(30 41 59 / 78%); border-radius: 3px; }
.tag-original { left: 6px; }
.tag-output { right: 6px; }
.compare-watermark { position: absolute; inset: 0; display: grid; grid-template-rows: repeat(3, 1fr); grid-template-columns: repeat(3, 1fr); place-items: center; overflow: hidden; font-size: 12px; color: #222; pointer-events: none; }
.compare-watermark span { max-width: 100%; text-align: center; overflow-wrap: anywhere; transform: rotate(-25deg); }
.compare-statistics { display: grid; flex: none; gap: 4px; }
.compare-histogram-heading { display: flex; gap: 8px; align-items: center; justify-content: space-between; font-size: 12px; }
.compare-histogram-heading span { font-size: 11px; color: var(--text-secondary); }
.compare-histogram { width: 100%; height: 66px; }
.compare-values { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 4px 8px; font-size: 12px; }
.compare-values span { display: flex; gap: 4px; justify-content: space-between; color: var(--text-secondary); }
.compare-values b { font-variant-numeric: tabular-nums; color: var(--mrr-card-foreground); }
.compare-note { margin: 0; font-size: 11px; color: var(--text-secondary); }
</style>
