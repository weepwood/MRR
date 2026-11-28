<script setup lang="ts">
import type { GalleryImage } from '../../types'
import type { PrintPlan, PrintSettings } from '../../utils/print-document'
import type { PrintPreset } from '../../utils/print-presets'
import { ArrowDownWideNarrow, ArrowLeft, ArrowRight, Printer, X } from 'lucide-vue-next'
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { Z_INDEX } from '@/constants/z-index'
import { getTypeLabel } from '../../constants'
import { buildPrintDocument, createPrintPlan, defaultPrintSettings, preparePrintImages } from '../../utils/print-document'
import { defaultEnhancement, enhancementActive, toneMapping } from '../../utils/print-enhancement'
import { analyzeOriginalImage, prepareEnhancedPlan, supportsDirectPdf } from '../../utils/print-output'
import { capturePrintLayout, MAX_PRINT_PRESETS, readPrintPresets, validatePresetName, writePrintPresets } from '../../utils/print-presets'
import PrintImageCompare from './PrintImageCompare.vue'
import PrintParameterControl from './PrintParameterControl.vue'
import PrintToneLevels from './PrintToneLevels.vue'

const props = defineProps<{
  images: GalleryImage[]
  filename: string
  securityMark: string
  securityOpacity: number
  printing: boolean
  canExportPdf: boolean
}>()
const emit = defineEmits<{ print: [plan: PrintPlan], pdf: [plan: PrintPlan], close: [] }>()
const open = defineModel<boolean>({ required: true })
const originalItems = props.images.map(image => ({ ...image }))
const items = ref(originalItems.slice())
const settings = reactive<PrintSettings>(defaultPrintSettings())
const defaultSettings = defaultPrintSettings()
function setToneLevels([blackPoint, whitePoint]: [number, number]) {
  settings.enhancement = { ...settings.enhancement, blackPoint, whitePoint }
}
const linked = ref(true)
const marginPreset = ref(settings.margins.top)
const advancedSections = ref<string[]>([])
const presets = ref<PrintPreset[]>([])
const activePreset = ref('')
const presetName = ref('')
const presetEditing = ref(false)
const deletePending = ref(false)
const presetStatus = ref('')
const presetError = ref(false)
const presetsAvailable = ref(true)
try {
  presets.value = readPrintPresets(localStorage)
}
catch {
  presetsAvailable.value = false
  presetStatus.value = '无法读取打印预设，原有数据未修改'
}
function presetMessage(message: string, error = false) {
  presetStatus.value = message
  presetError.value = error
}
function commitPresets(next: PrintPreset[]) {
  // Do not mutate the visible list if storage rejects the operation.
  presets.value = writePrintPresets(localStorage, next)
}
function savePreset() {
  try {
    const name = validatePresetName(presetName.value)
    if (presets.value.some(item => item.name === name)) {
      throw new Error('名称已存在，请使用其他名称或更新已有预设')
    }
    createPrintPlan(items.value, settings)
    commitPresets([...presets.value, { name, layout: capturePrintLayout(settings) }])
    activePreset.value = name
    presetEditing.value = false
    presetName.value = ''
    presetMessage('已保存新预设')
  }
  catch (error) { presetMessage(error instanceof Error ? error.message : '无法保存预设', true) }
}
function restorePreset(name: string) {
  deletePending.value = false
  const preset = presets.value.find(item => item.name === name)
  if (!preset) { return }
  try {
    const next = { ...settings, ...capturePrintLayout({ ...defaultPrintSettings(), ...preset.layout }) }
    createPrintPlan(items.value, next, props.securityMark, props.securityOpacity, props.filename)
    Object.assign(settings, next)
    activePreset.value = name
    marginPreset.value = next.margins.top
    linked.value = Object.values(next.margins).every(value => value === next.margins.top)
    presetMessage('已应用预设')
  }
  catch { presetMessage('此预设不适用于当前打印内容', true) }
}
function updatePreset() {
  try {
    createPrintPlan(items.value, settings)
    commitPresets(presets.value.map(item => item.name === activePreset.value ? { name: item.name, layout: capturePrintLayout(settings) } : item))
    presetMessage('已更新当前预设')
  }
  catch { presetMessage('无法更新预设，请检查打印参数或本地存储', true) }
}
function deletePreset() {
  try {
    commitPresets(presets.value.filter(item => item.name !== activePreset.value))
    activePreset.value = ''
    deletePending.value = false
    presetMessage('已删除预设，当前打印参数不变')
  }
  catch { presetMessage('无法删除预设', true) }
}
const index = ref(0)
const viewport = ref<HTMLElement>()
const frame = ref<HTMLIFrameElement>()
const available = ref({ width: 500, height: 600 })
const loaded = ref(false)
const failed = ref(false)
const retry = ref(0)
const previewRevision = ref(0)
let observer: ResizeObserver | undefined
let loadTimer: ReturnType<typeof setTimeout> | undefined
const result = computed(() => {
  try {
    return { plan: createPrintPlan(items.value, settings, props.securityMark, props.securityOpacity, props.filename), error: '' }
  }
  catch (error) {
    return { plan: null, error: error instanceof Error ? error.message : '打印参数无效' }
  }
})
const sourcePlan = computed(() => result.value.plan)
const prepared = ref<GalleryImage[] | null>(null)
const preparing = ref(false)
const enhancementError = ref('')
let controller: AbortController | undefined
let releasePrepared: (() => void) | undefined
const comparingOriginal = ref(false)
const comparisonOpen = ref(false)
const comparisonPair = computed(() => {
  const original = items.value[index.value]?.imageUrl
  const output = prepared.value?.[index.value]?.imageUrl
  return original && output && !preparing.value && !comparingOriginal.value ? { original, output } : null
})
watch(comparisonPair, (pair) => { if (!pair) { comparisonOpen.value = false } }, { flush: 'sync' })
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
watch(() => [open.value, items.value.length, items.value[0]?.id, items.value[0]?.imageUrl], clearAdvice, { flush: 'sync' })
async function requestAdvice() {
  if (!open.value || props.printing || items.value.length !== 1 || !items.value[0].imageUrl) { return }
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
    const result = await analyzeOriginalImage(items.value[0].imageUrl, current.signal)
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
  if (!open.value || props.printing || items.value.length !== 1 || !advice.value || adviceBusy.value) { return }
  settings.enhancement = { ...advice.value.settings }
}

const plan = computed(() => {
  const source = sourcePlan.value
  if (!source || comparingOriginal.value || !enhancementActive(source.settings.enhancement)) { return source }
  if (!prepared.value) { return null }
  return createPrintPlan(prepared.value, source.settings, source.securityMark, source.securityOpacity, source.filename)
})
// Geometry and document decorations do not change the processed pixels.
const processingKey = computed(() => {
  const source = sourcePlan.value
  return source && enhancementActive(source.settings.enhancement)
    ? JSON.stringify([source.images.map(image => [image.id, image.imageUrl]), source.settings.enhancement])
    : ''
})
const processingProgress = ref(0)
watch([processingKey, retry], () => {
  const source = sourcePlan.value
  comparisonOpen.value = false
  comparingOriginal.value = false
  controller?.abort()
  releasePrepared?.()
  releasePrepared = undefined
  prepared.value = null
  enhancementError.value = ''
  preparing.value = false
  processingProgress.value = 0
  if (!source || !enhancementActive(source.settings.enhancement)) { return }
  const current = new AbortController()
  controller = current
  preparing.value = true
  // Let the controls paint before processing and coalesce rapid adjustments.
  setTimeout(async () => {
    if (current.signal.aborted) { return }
    try {
      const output = await prepareEnhancedPlan(source, current.signal, (n) => { if (!current.signal.aborted) { processingProgress.value = n } })
      if (current.signal.aborted) { output.release(); return }
      releasePrepared = output.release
      prepared.value = output.plan.images
    }
    catch (error) {
      if (!current.signal.aborted) { enhancementError.value = error instanceof Error ? error.message : '影像增强失败' }
    }
    finally { if (!current.signal.aborted) { preparing.value = false } }
  }, 180)
}, { immediate: true, flush: 'sync' })
const pdfSupported = computed(() => !!plan.value && supportsDirectPdf(plan.value))
const pdfReady = computed(() => props.canExportPdf && items.value.length <= 20 && !comparingOriginal.value && !comparisonOpen.value && pdfSupported.value && loaded.value && !failed.value && !props.printing)
function exportPdf() {
  if (pdfReady.value && plan.value) { emit('pdf', plan.value) }
}
const toneCurve = computed(() => Array.from({ length: 65 }, (_, i) => {
  const x = i * 255 / 64
  const e = settings.enhancement
  const y = toneMapping(x, e) / 255
  return `${String(10 + i * 220 / 64)},${String(80 - y * 70)}`
}).join(' '))
function resetEnhancement() { settings.enhancement = defaultEnhancement() }
function useTextPreset() { settings.enhancement = { ...defaultEnhancement(), textDarken: 65, cleanBackground: 60, sharpness: 20 } }

const sheet = computed(() => Math.floor(index.value / settings.perPage))
const html = computed(() => plan.value ? buildPrintDocument(plan.value, 0) : '')
const scale = computed(() => plan.value ? Math.min(1, Math.max(0.1, (available.value.width - 24) / (plan.value.width * 96 / 25.4)), Math.max(0.1, (available.value.height - 24) / (plan.value.height * 96 / 25.4))) : 1)
const paperWidth = computed(() => (plan.value?.width || 210) * 96 / 25.4)
const paperHeight = computed(() => (plan.value?.height || 297) * 96 / 25.4)

function updatePreviewSheet() {
  const doc = frame.value?.contentDocument
  if (!doc) { return }
  const style = doc.getElementById('preview-sheet-style')
  if (style) {
    style.textContent = `@media screen { .print-page:not([data-sheet="${sheet.value}"]) { display:none; } }`
  }
}

function frameReady(event: Event) {
  const element = event.target as HTMLIFrameElement
  if (element !== frame.value || !plan.value) { return }
  const doc = element.contentDocument
  if (!doc || !doc.querySelector('.print-page')) { return }
  clearTimeout(loadTimer)
  failed.value = Array.from(doc.images).length !== items.value.length || Array.from(doc.images).some(image => !image.complete || image.naturalWidth <= 0)
  if (!failed.value) {
    preparePrintImages(doc, plan.value)
    updatePreviewSheet()
    loaded.value = true
  }
}
watch([html, retry], () => {
  previewRevision.value++
  loaded.value = false
  failed.value = false
  clearTimeout(loadTimer)
  if (html.value) {
    loadTimer = setTimeout(() => { failed.value = true }, 12000)
  }
}, { immediate: true, flush: 'sync' })
watch(sheet, updatePreviewSheet)
watch(viewport, (element) => {
  observer?.disconnect()
  if (element) {
    observer = new ResizeObserver(() => { available.value = { width: element.clientWidth, height: element.clientHeight } })
    observer.observe(element)
  }
})
onMounted(() => {
  if (viewport.value) { available.value = { width: viewport.value.clientWidth, height: viewport.value.clientHeight } }
})
onUnmounted(() => { clearAdvice(); observer?.disconnect(); clearTimeout(loadTimer); controller?.abort(); releasePrepared?.() })
function remove(i: number) {
  items.value.splice(i, 1)
  index.value = Math.max(0, Math.min(index.value > i ? index.value - 1 : index.value, items.value.length - 1))
}
function sortItems(byType = false) {
  const current = items.value[index.value]
  const originalOrder = (item: GalleryImage) => originalItems.findIndex(original => original === item || (original.id && original.id === item.id) || (original.filename === item.filename && Boolean(original.filename)))
  items.value.sort((a, b) => (byType ? Number(a.btype || 0) - Number(b.btype || 0) : 0) || originalOrder(a) - originalOrder(b))
  index.value = Math.max(0, items.value.indexOf(current))
}

function setMargin(value: number) {
  marginPreset.value = value
  for (const key of ['top', 'bottom', 'left', 'right'] as const) { settings.margins[key] = value }
}
function setSide(side: keyof PrintSettings['margins'], value: number | undefined) {
  if (value === undefined) { return }
  if (linked.value) { setMargin(value) }
  else { settings.margins[side] = value }
}
function reset() {
  Object.assign(settings, defaultPrintSettings())
  marginPreset.value = settings.margins.top
  linked.value = true
  advancedSections.value = []
  activePreset.value = ''
  deletePending.value = false
  presetEditing.value = false
  presetStatus.value = ''
}
function blockWhilePrinting(event: Event) {
  if (props.printing) {
    event.preventDefault()
    event.stopPropagation()
  }
}
function confirm() {
  if (plan.value && loaded.value && !failed.value && !props.printing && !comparingOriginal.value && !comparisonOpen.value) { emit('print', plan.value) }
}
</script>

<template>
  <MrrDialog v-model="open" title="打印预览" width="min(1320px, 96vw)" class="print-studio-dialog" :z-index="Z_INDEX.actionDialog" content-class="print-studio-body" :close-on-click-overlay="false" @closed="emit('close')">
    <template #header>
      <div class="print-dialog-title">
        <h2 class="mrr-overlay-title">
          打印预览
        </h2>
        <span class="mrr-overlay-description">{{ images[0]?.bah ? `病案号 ${images[0].bah}` : '住院病案' }}</span>
      </div>
    </template>
    <div v-loading="printing" class="print-studio" @click.capture="blockWhilePrinting" @keydown.capture="blockWhilePrinting">
      <aside class="print-studio-list">
        <div class="print-section-heading">
          <strong>待打印影像</strong>
          <div class="print-list-tools">
            <span>{{ items.length }} 张</span>
            <el-dropdown popper-class="print-studio-popper" trigger="click" :disabled="items.length < 2 || printing" @command="(command: string) => command === 'reverse' ? (items.reverse(), index = 0) : sortItems(command === 'type')">
              <el-button text size="small" class="print-sort-button" :icon="ArrowDownWideNarrow" :disabled="items.length < 2 || printing" aria-label="排序" title="排序" />
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="original">
                    原始病案顺序
                  </el-dropdown-item>
                  <el-dropdown-item command="type">
                    按分类排序
                  </el-dropdown-item>
                  <el-dropdown-item command="reverse">
                    反向顺序
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
        </div>
        <div class="print-thumbnail-list">
          <div v-for="(image, i) in items" :key="image.id || image.filename || image.imageUrl" class="print-thumbnail-row" :class="{ active: i === index }">
            <button type="button" class="print-thumbnail" :aria-current="i === index ? 'true' : undefined" :aria-label="`预览原始影像 P${image.pages ?? i + 1}`" @click="index = i">
              <img :src="image.imageUrl" alt="" loading="lazy">
              <span><b>P{{ image.pages ?? i + 1 }}</b><small>{{ getTypeLabel(image.btype) }}</small></span>
            </button>
            <el-button text size="small" :icon="X" :aria-label="`移除原始影像 P${image.pages ?? i + 1}`" @click="remove(i)" />
          </div>
        </div>
      </aside>
      <section class="print-preview">
        <div class="print-section-heading">
          <strong>{{ comparisonOpen ? '影像效果对照' : '纸张预览' }}</strong>
          <el-button v-if="comparisonOpen" size="small" @click="comparisonOpen = false">
            返回纸张预览
          </el-button>
          <el-button v-else-if="comparisonPair" size="small" :disabled="!loaded || failed || printing" @click="comparisonOpen = true">
            效果对照
          </el-button>
          <span v-else>{{ settings.paper }} · {{ settings.orientation === 'portrait' ? '纵向' : '横向' }}</span>
        </div>
        <PrintImageCompare v-if="comparisonOpen && comparisonPair" :key="comparisonPair.output" v-bind="comparisonPair" :security-mark="securityMark" :security-opacity="securityOpacity" />
        <div v-show="!comparisonOpen" ref="viewport" class="print-paper-viewport">
          <div v-if="plan" class="print-paper-shell" :style="{ width: `${paperWidth * scale}px`, height: `${paperHeight * scale}px` }">
            <iframe
              :key="previewRevision"
              ref="frame"
              tabindex="-1"
              title="待打印纸张预览"
              class="print-paper-frame"
              sandbox="allow-same-origin"
              :srcdoc="html"
              :style="{ width: `${paperWidth}px`, height: `${paperHeight}px`, transform: `scale(${scale})`, visibility: loaded ? 'visible' : 'hidden' }"
              @load="frameReady"
            />
            <div v-if="!loaded" class="print-preview-status">
              <span>{{ failed ? '影像未完整加载，暂不能打印' : '正在准备打印影像…' }}</span>
              <el-button v-if="failed" size="small" @click="retry++">
                重新加载
              </el-button>
            </div>
          </div>
          <div v-else-if="preparing || enhancementError" class="print-preview-status print-processing-status">
            <span>{{ enhancementError || `正在增强影像 ${processingProgress} / ${items.length}` }}</span>
            <el-button v-if="enhancementError" size="small" @click="resetEnhancement">
              恢复原图
            </el-button>
          </div>
          <el-empty v-else :description="result.error" :image-size="72" />
        </div>
        <div v-show="!comparisonOpen" class="print-navigation">
          <el-button :icon="ArrowLeft" circle size="small" :disabled="sheet === 0" aria-label="上一打印页" @click="index = (sheet - 1) * settings.perPage" />
          <span class="print-page-counter">{{ plan ? sheet + 1 : 0 }} / {{ plan?.sheets.length || 0 }}</span>
          <el-button :icon="ArrowRight" circle size="small" :disabled="!plan || sheet >= plan.sheets.length - 1" aria-label="下一打印页" @click="index = (sheet + 1) * settings.perPage" />
        </div>
      </section>
      <aside class="print-settings">
        <div class="print-section-heading">
          <strong>打印设置</strong><el-button text size="small" @click="reset">
            恢复默认
          </el-button>
        </div>
        <div class="print-settings-scroll">
          <div class="print-preset-panel">
            <el-select :model-value="activePreset" :disabled="!presetsAvailable" popper-class="print-studio-popper" placeholder="选择打印预设" aria-label="打印预设" @update:model-value="restorePreset">
              <el-option v-for="preset in presets" :key="preset.name" :label="preset.name" :value="preset.name" />
            </el-select>
            <div class="print-presets">
              <el-button size="small" :disabled="!presetsAvailable || presets.length >= MAX_PRINT_PRESETS" @click="presetEditing = !presetEditing; deletePending = false">
                另存为
              </el-button>
              <el-button size="small" :disabled="!presetsAvailable || !activePreset" @click="updatePreset">
                更新
              </el-button>
              <el-button size="small" :disabled="!presetsAvailable || !activePreset" @click="deletePending = true; presetEditing = false">
                删除
              </el-button>
            </div>
            <div v-if="presetEditing" class="print-preset-edit">
              <el-input v-model="presetName" maxlength="32" placeholder="预设名称（勿填写患者信息）" aria-label="预设名称" @keydown.enter.prevent="savePreset" />
              <el-button size="small" type="primary" @click="savePreset">
                保存
              </el-button>
            </div>
            <div v-if="deletePending" class="print-preset-edit">
              <span class="print-note">删除「{{ activePreset }}」？</span>
              <el-button size="small" type="danger" plain @click="deletePreset">
                确认删除
              </el-button>
              <el-button size="small" text @click="deletePending = false">
                取消
              </el-button>
            </div>
            <p v-if="presetStatus" class="print-note" :role="presetError ? 'alert' : 'status'">
              {{ presetStatus }}
            </p>
          </div>
          <h3>纸张与排版</h3>
          <label class="print-field"><span>纸张规格</span><el-select v-model="settings.paper" popper-class="print-studio-popper" aria-label="纸张规格"><el-option v-for="paper in ['A4', 'A3', 'A5', 'Letter']" :key="paper" :label="paper" :value="paper" /></el-select></label>
          <label class="print-field"><span>方向</span><el-radio-group v-model="settings.orientation"><el-radio-button value="portrait">纵向</el-radio-button><el-radio-button value="landscape">横向</el-radio-button></el-radio-group></label>
          <label class="print-field"><span>每页影像</span><el-radio-group v-model="settings.perPage"><el-radio-button :value="1">1 张</el-radio-button><el-radio-button :value="2">2 张</el-radio-button><el-radio-button :value="4">4 张</el-radio-button></el-radio-group></label>
          <el-checkbox v-model="settings.autoRotate">
            自动旋转影像
          </el-checkbox>
          <label class="print-field"><span>对齐方式</span><el-radio-group v-model="settings.align"><el-radio-button value="center">居中</el-radio-button><el-radio-button value="top">顶部</el-radio-button></el-radio-group></label>
          <h3>页边距 <small>mm</small></h3>
          <el-select popper-class="print-studio-popper" :model-value="marginPreset" aria-label="页边距预设" @update:model-value="setMargin">
            <el-option v-for="item in [{ value: 0, label: '无 · 0 mm' }, { value: 2, label: '默认 · 2 mm' }, { value: 5, label: '窄 · 5 mm' }, { value: 10, label: '标准 · 10 mm' }, { value: 20, label: '宽 · 20 mm' }]" :key="item.value" v-bind="item" />
          </el-select>
          <el-checkbox v-model="linked">
            四边联动
          </el-checkbox>
          <div class="print-margin-grid">
            <label v-for="side in [{ key: 'top', label: '上' }, { key: 'bottom', label: '下' }, { key: 'left', label: '左' }, { key: 'right', label: '右' }] as const" :key="side.key">
              <span>{{ side.label }}</span><el-input-number :model-value="settings.margins[side.key]" :min="0" :max="50" :controls="false" :aria-label="`${side.label}边距`" @update:model-value="setSide(side.key, $event)" />
            </label>
          </div>
          <h3>打印边框</h3>
          <el-checkbox v-model="settings.borderEnabled">
            显示影像边框
          </el-checkbox>
          <PrintParameterControl v-model="settings.borderWidth" :default-value="defaultSettings.borderWidth" label="边框宽度" unit="mm" :disabled="!settings.borderEnabled" :min="0" :max="10" :step="0.1" :precision="1" />
          <el-collapse v-model="advancedSections" class="print-advanced-settings">
            <el-collapse-item title="页眉与页脚" name="header-footer">
              <div class="print-advanced-content">
                <el-checkbox v-model="settings.pageNumbers">
                  显示打印页码
                </el-checkbox>
                <el-checkbox v-model="settings.originalPages">
                  显示原始影像页码及分类
                </el-checkbox>
                <el-checkbox v-model="settings.header">
                  显示病案号页眉
                </el-checkbox>
                <el-input v-model="settings.footer" maxlength="80" placeholder="自定义页脚（可选）" aria-label="自定义页脚" />
              </div>
            </el-collapse-item>
            <el-collapse-item title="打印水印" name="watermark">
              <div class="print-advanced-content">
                <el-checkbox :model-value="Boolean(securityMark) && settings.showSystemWatermark" :disabled="!securityMark" @update:model-value="settings.showSystemWatermark = $event === true">
                  打印系统水印
                </el-checkbox>
                <p class="print-note">
                  仅影响本次打印内容，不改变档案袋的访问水印。
                </p>
                <el-input v-model="settings.watermarkText" maxlength="120" placeholder="附加水印文字（可选）" aria-label="附加水印文字" />
                <template v-if="settings.watermarkText">
                  <el-radio-group v-model="settings.watermarkLayout" aria-label="水印布局">
                    <el-radio-button value="center">
                      居中
                    </el-radio-button><el-radio-button value="tile">
                      平铺
                    </el-radio-button>
                  </el-radio-group>
                  <PrintParameterControl v-model="settings.watermarkOpacity" :default-value="defaultSettings.watermarkOpacity" :min="5" :max="35" label="透明度" unit="%" />
                  <PrintParameterControl v-model="settings.watermarkSize" :default-value="defaultSettings.watermarkSize" :min="12" :max="40" label="字号" unit="pt" />
                  <PrintParameterControl v-model="settings.watermarkAngle" :default-value="defaultSettings.watermarkAngle" :min="-60" :max="60" label="旋转角度" unit="°" />
                </template>
              </div>
            </el-collapse-item>
            <el-collapse-item title="影像输出效果" name="enhancement">
              <div class="print-advanced-content">
                <div class="print-presets">
                  <el-button size="small" @click="resetEnhancement">
                    原始影像
                  </el-button>
                  <el-button size="small" @click="useTextPreset">
                    文字清晰
                  </el-button>
                </div>
                <el-button size="small" :loading="adviceBusy" :disabled="items.length !== 1 || printing || preparing" @click="requestAdvice">
                  分析原图并推荐参数
                </el-button>
                <p class="print-note">
                  仅单张选页支持分析。基于缩小样本的启发式建议，无法可靠识别所有照片、浅色印章或细笔迹；不自动应用。
                </p>
                <p v-if="adviceError" class="print-note" role="alert">
                  {{ adviceError }}
                </p>
                <div v-if="advice" class="print-advanced-content" role="status" aria-label="原图分析建议">
                  <p class="print-note">
                    {{ advice.reason }}
                  </p>
                  <p class="print-note">
                    纸面背景归一化 {{ advice.settings.backgroundNormalize }} · 局部文字对比度 {{ advice.settings.localContrast }} · 彩色保留
                  </p>
                  <el-button size="small" :disabled="printing || preparing" @click="applyAdvice">
                    应用建议（替换增强参数）
                  </el-button>
                </div>
                <el-checkbox v-if="enhancementActive(settings.enhancement)" v-model="comparingOriginal" :disabled="preparing || !prepared">
                  对照原图（仅预览）
                </el-checkbox>
                <el-select v-model="settings.enhancement.mode" aria-label="影像色彩模式" popper-class="print-studio-popper">
                  <el-option label="彩色" value="color" />
                  <el-option label="灰度" value="gray" />
                  <el-option label="黑白二值化" value="binary" />
                  <el-option label="Otsu 自动二值化" value="otsu" />
                  <el-option label="自适应二值化" value="adaptive" />
                  <el-option label="Sauvola 局部二值化" value="sauvola" />
                </el-select>
                <p v-if="settings.enhancement.mode === 'otsu'" class="print-note">
                  适用于光照均匀、前景背景分离的文档；阴影纸面可能出现大面积黑底。
                </p>
                <p class="print-note">
                  拖动滑块，松开后更新影像；也可直接输入精确数值。
                </p>
                <section class="print-inspector-group" aria-label="基础调整">
                  <h4>基础调整</h4>
                  <PrintParameterControl v-for="field in [{ key: 'brightness', label: '亮度', min: -50, max: 50, step: 1 }, { key: 'contrast', label: '对比度', min: -50, max: 50, step: 1 }, { key: 'gamma', label: '伽马', min: 0.5, max: 2, step: 0.1 }, { key: 'textDarken', label: '文字加深', min: 0, max: 100, step: 5 }, { key: 'cleanBackground', label: '背景净化', min: 0, max: 100, step: 5 }, { key: 'sharpness', label: '锐化', min: 0, max: 100, step: 5 }] as const" :key="field.key" v-model="settings.enhancement[field.key]" :default-value="defaultSettings.enhancement[field.key]" :label="field.label" :min="field.min" :max="field.max" :step="field.step" />
                </section>
                <section class="print-inspector-group" aria-label="专业色阶">
                  <h4>专业色阶</h4>
                  <svg viewBox="0 0 240 90" class="print-tone-curve" role="img" aria-label="亮度、对比度、黑白场及伽马映射曲线">
                    <path d="M10 80H230 M10 80V10 M10 80L230 10" stroke="currentColor" opacity=".25" fill="none" />
                    <polyline :points="toneCurve" fill="none" stroke="var(--color-primary)" stroke-width="2" />
                  </svg>
                  <PrintToneLevels :black="settings.enhancement.blackPoint" :white="settings.enhancement.whitePoint" @update:levels="setToneLevels" />
                </section>
                <section class="print-inspector-group" aria-label="扫描文档增强">
                  <h4>扫描文档增强</h4>
                  <el-checkbox v-model="settings.enhancement.preserveColor" :disabled="settings.enhancement.mode !== 'color'">
                    保护明显彩色印章与笔迹
                  </el-checkbox>
                  <PrintParameterControl v-model="settings.enhancement.backgroundNormalize" :default-value="defaultSettings.enhancement.backgroundNormalize" :min="0" :max="100" :step="5" label="纸面背景归一化" />
                  <p v-if="settings.enhancement.backgroundNormalize" class="print-note">
                    估计纸面亮度并平滑提亮，保留灰阶。深色区域及照片不一定适用；与光照校正叠加可能过亮。
                  </p>
                  <PrintParameterControl v-model="settings.enhancement.illumination" :default-value="defaultSettings.enhancement.illumination" :min="0" :max="100" :step="5" label="光照校正" />
                  <PrintParameterControl v-model="settings.enhancement.denoise" :default-value="defaultSettings.enhancement.denoise" :min="0" :max="100" :step="5" label="中值降噪" />
                  <PrintParameterControl v-model="settings.enhancement.localContrast" :default-value="defaultSettings.enhancement.localContrast" :min="0" :max="100" :step="5" label="局部文字对比度" />
                  <PrintParameterControl v-if="settings.enhancement.mode === 'adaptive' || settings.enhancement.mode === 'sauvola' || settings.enhancement.illumination || settings.enhancement.localContrast" v-model="settings.enhancement.localRadius" :default-value="defaultSettings.enhancement.localRadius" :min="3" :max="127" label="局部窗口半径" />
                  <PrintParameterControl v-if="settings.enhancement.mode === 'sauvola'" v-model="settings.enhancement.sauvolaK" :default-value="defaultSettings.enhancement.sauvolaK" :min="0.05" :max="0.5" :step="0.05" :precision="2" label="Sauvola 系数" />
                  <PrintParameterControl v-if="settings.enhancement.mode === 'binary' || settings.enhancement.mode === 'adaptive'" v-model="settings.enhancement.threshold" :default-value="defaultSettings.enhancement.threshold" :min="0" :max="255" label="二值化阈值" />
                </section>
                <p class="print-note">
                  仅改变输出副本。二值化可能丢失浅色签名、印章及灰阶细节，请核对原图。
                </p>
              </div>
            </el-collapse-item>
            <el-collapse-item v-if="canExportPdf" title="电子文档输出" name="pdf-output">
              <div class="print-advanced-content">
                <el-radio-group v-model="settings.pdfEncoding" aria-label="PDF 编码">
                  <el-radio-button value="lossless">
                    无损
                  </el-radio-button>
                  <el-radio-button value="jpeg">
                    高质量 JPEG
                  </el-radio-button>
                </el-radio-group>
                <p class="print-note">
                  300 DPI 页面栅格化，包含页码、页眉页脚及水印。无损指页面像素无损编码，不代表原始扫描字节或 OCR。
                </p>
              </div>
            </el-collapse-item>
          </el-collapse>
          <p class="print-note">
            影像始终等比适应纸张，不裁切。打印机、份数及单双面在系统打印面板设置。
          </p>
        </div>
      </aside>
    </div>
    <template #footer>
      <div class="print-footer">
        <div class="print-output-summary">
          <span class="print-output-filename" :title="`${filename}.pdf`">{{ filename }}.pdf</span>
          <span>共 {{ items.length }} 张影像 · {{ plan?.sheets.length || 0 }} 页</span>
        </div>
        <span v-if="failed" role="alert">部分影像加载失败</span>
        <div class="print-footer-actions">
          <el-button @click="open = false">
            取消
          </el-button>
          <el-button v-if="canExportPdf" :disabled="!pdfReady" :title="items.length > 20 ? '直接 PDF 最多20张，请分批导出' : '300 DPI 排版 PDF'" @click="exportPdf">
            保存 PDF
          </el-button>
          <el-button type="primary" :icon="Printer" :loading="printing" :disabled="!plan || !loaded || failed || comparingOriginal || comparisonOpen" @click="confirm">
            确认打印
          </el-button>
        </div>
      </div>
    </template>
  </MrrDialog>
</template>

<style scoped>
.print-studio {
  display: grid;
  grid-template-columns: 200px minmax(0, 1fr) 324px;
  height: 100%;
  min-height: 0;
  overflow: hidden;
}

.print-studio-list,
.print-settings,
.print-preview {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.print-studio-list,
.print-settings { gap: 6px; padding: 12px 16px; }
.print-preview { background: var(--surface-muted); border-inline: 1px solid var(--divider); }

.print-section-heading {
  display: flex;
  flex: none;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  min-height: 32px;
  font-size: 13px;
}

.print-section-heading span,
.print-note,
.print-thumbnail small,
.print-footer { font-size: 12px; color: var(--text-secondary); }
.print-preview > .print-section-heading { padding: 8px 16px; }
.print-dialog-title { display: flex; flex-wrap: wrap; gap: 4px 12px; align-items: baseline; min-width: 0; }
.print-dialog-title .mrr-overlay-title { padding-right: 0; }
.print-list-tools { display: flex; flex: none; gap: 4px; align-items: center; white-space: nowrap; }
.print-sort-button { width: 26px; height: 26px; padding: 0; margin: 0; }

/* The image list is a vertical scrolling column, not the preset toolbar. */
.print-thumbnail-list {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  min-height: 0;
  overflow: hidden auto;
}

.print-preset-panel { display: flex; flex-direction: column; gap: 7px; }
.print-presets { display: flex; gap: 6px; }
.print-presets > :deep(.el-button) { flex: 1; }
.print-preset-edit { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.print-preset-edit > :deep(.el-input) { flex: 1; min-width: 100px; }
.print-preset-edit > :deep(.el-button) { margin: 0; }
.print-presets > :deep(.el-button + .el-button) { margin-left: 0; }
.print-settings-scroll { min-height: 0; overflow-y: auto; }
.print-thumbnail-row { display: flex; flex: 0 0 auto; gap: 2px; align-items: center; min-width: 0; padding: 4px; border: 1px solid transparent; border-radius: var(--mrr-radius-md); }
.print-thumbnail-row:hover { background: var(--surface-muted); }
.print-thumbnail-row.active { background: var(--mrr-navigation-active); border-color: var(--color-primary); }
.print-thumbnail { display: flex; flex: 1; gap: 8px; align-items: center; min-width: 0; padding: 4px; color: inherit; text-align: start; cursor: pointer; background: transparent; border: 0; }
.print-thumbnail-row > :deep(.el-button) { flex: none; margin: 0; }
.print-thumbnail img { flex: none; width: 44px; height: 62px; object-fit: contain; background: #fff; border: 1px solid var(--divider); border-radius: 2px; }
.print-thumbnail span { display: grid; gap: 3px; min-width: 0; }
.print-thumbnail b { font-size: 13px; font-variant-numeric: tabular-nums; }
.print-thumbnail small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.print-paper-viewport { display: grid; flex: 1; place-items: center; min-height: 0; overflow: auto; }
.print-paper-shell { position: relative; flex: none; overflow: hidden; background: #fff; box-shadow: var(--mrr-shadow-md); }
.print-paper-frame { position: absolute; top: 0; left: 0; border: 0; transform-origin: top left; }
.print-preview-status { position: absolute; inset: 0; display: flex; flex-direction: column; gap: 8px; align-items: center; justify-content: center; color: #475569; }
.print-tone-curve { width: 100%; height: 90px; }
.print-inspector-group { display: flex; flex-direction: column; gap: 6px; min-width: 0; padding-top: 10px; border-top: 1px solid var(--divider); }
.print-inspector-group h4 { margin: 0 0 2px; font-size: 12px; font-weight: 600; color: var(--mrr-card-foreground); }
.print-processing-status { position: static; padding: 12px; text-align: center; }
.print-navigation { display: flex; gap: 12px; align-items: center; justify-content: center; padding: 10px; font-variant-numeric: tabular-nums; }
.print-settings-scroll { display: flex; flex: 1; flex-direction: column; gap: 7px; padding: 4px; scroll-padding: 4px; }
.print-settings h3 { padding-top: 10px; margin: 6px 0 1px; font-size: 13px; border-top: 1px solid var(--divider); }
.print-settings h3:first-child { padding-top: 0; margin-top: 0; border: 0; }
.print-field { display: flex; gap: 8px; align-items: center; justify-content: space-between; font-size: 12px; }

.print-field > :deep(.el-select),
.print-field > :deep(.el-input-number) { width: 124px; }
.print-settings-scroll > * { flex-shrink: 0; }

/* Element Plus can replace the shared outer shadow with its inset-only
 * select focus style when component styles are loaded later. */
.print-settings-scroll :deep(.el-select__wrapper.is-focused),
.print-settings-scroll :deep(.el-select__wrapper:focus-within) {
  box-shadow: 0 0 0 1px var(--mrr-ring) inset, var(--mrr-focus-ring);
}

/* This is an open settings list, not a rounded card. Leave room for
 * the shared 3px focus ring even inside the animated collapse wrapper. */
.print-advanced-settings {
  margin: 8px -4px 0;
  overflow: visible;
  border-radius: 0;
}
.print-advanced-settings :deep(.el-collapse-item__header) { height: 38px; padding-inline: 4px; font-size: 13px; font-weight: 500; }
.print-advanced-settings :deep(.el-collapse-item__content) { padding: 4px 4px 12px; }
.print-advanced-content { display: flex; flex-direction: column; gap: 8px; }
.print-margin-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.print-margin-grid label { display: flex; gap: 6px; align-items: center; font-size: 12px; }
.print-margin-grid :deep(.el-input-number) { width: 100%; min-width: 0; }

.print-footer,
.print-footer-actions { display: flex; gap: 8px; align-items: center; justify-content: space-between; }

.print-footer { width: 100%; min-width: 0; }
.print-output-summary { display: flex; flex-direction: column; gap: 3px; min-width: 0; text-align: start; }
.print-output-filename { overflow: hidden; text-overflow: ellipsis; font-size: 12px; font-weight: 550; color: var(--mrr-card-foreground); white-space: nowrap; }
.print-footer-actions { flex: none; }
.print-page-counter { min-width: 62px; text-align: center; }

@media (max-width: 850px) {
  .print-studio { grid-template-rows: minmax(200px, 1fr) minmax(180px, 36%); grid-template-columns: 160px minmax(0, 1fr); overflow: hidden; }
  .print-settings { grid-column: 1 / -1; border-top: 1px solid var(--divider); }
  .print-preview { border-inline-end: 0; }
}
</style>

<style>
body .el-dialog.mrr-dialog-shell.print-studio-dialog {
  height: min(860px, calc(100vh - 32px));
}

body .el-dialog.mrr-dialog-shell.print-studio-dialog > .mrr-dialog-body {
  padding: 0;
  overflow: hidden;
}

body .el-dialog.mrr-dialog-shell.print-studio-dialog > .mrr-overlay-footer {
  padding: 12px 20px;
}

@media (max-width: 520px) {
  body .el-dialog.mrr-dialog-shell.print-studio-dialog { height: calc(100vh - 24px); }
  body .el-dialog.mrr-dialog-shell.print-studio-dialog > .mrr-overlay-footer { padding: 10px; }
}
.print-studio-popper { z-index: calc(var(--mrr-z-action-dialog) + 1) !important; }
</style>
