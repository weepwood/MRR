<script setup lang="ts">
import type { PrintPreparation } from '../../composables/useArchivePrint'
import type { GalleryImage } from '../../types'
import type { InitialPrintLayout, PrintPlan, PrintSettings } from '../../utils/print-document'
import type { PrintPreset } from '../../utils/print-presets'
import { useEventListener, useIntersectionObserver, useRefHistory } from '@vueuse/core'
import { ArrowDownWideNarrow, ArrowLeft, ArrowRight, CircleAlert, Ellipsis, GripVertical, PanelLeft, PanelRight, Pencil, Printer, X } from 'lucide-vue-next'
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, shallowRef, toRaw, toRef, watch } from 'vue'
import MrrCommandMenu from '@/components/MrrCommandMenu/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { Z_INDEX } from '@/constants/z-index'
import { ARCHIVE_LAYOUT_PDF_MAX_IMAGES } from '@/utils/archive-export-budget'
import { getTypeLabel } from '../../constants'
import { preferenceKey } from '../../utils/preference-key'
import { buildPrintDocument, createPrintPlan, defaultPrintSettings, preparePrintImages, PRINT_PAPERS } from '../../utils/print-document'
import { defaultEnhancement, enhancementActive } from '../../utils/print-enhancement'
import { prepareEnhancedPlan, supportsDirectPdf } from '../../utils/print-output'
import { capturePrintLayout, LEGACY_PRINT_PRESET_KEY, MAX_PRINT_PRESETS, PRINT_PRESETS_KEY, readPrintPresets, validatePresetName, writePrintPresets } from '../../utils/print-presets'
import { marginPresetValue, movePrintItem, PRINT_MARGIN_PRESETS, resolvePrintFilename } from '../../utils/print-ui'
import ParameterControl from '../ParameterControl.vue'
import PrintImageCompare from './PrintImageCompare.vue'
import PrintImageSettings from './PrintImageSettings.vue'
import PrintMarginMap from './PrintMarginMap.vue'

const props = defineProps<{
  initial: InitialPrintLayout
  images: GalleryImage[]
  loadedIndices: () => number[]
  retainedSelection: number | null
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
const sourceOrder = new Map(originalItems.map((item, i) => [item, i]))
function originalIndex(image: GalleryImage) {
  return sourceOrder.get(toRaw(image))!
}
// 根据原始快照消歧，删除同页值的另一张或调整顺序后仍使用原选图编号。
const sourceCounts = new Map<number, number>()
for (const image of originalItems) {
  if (image.pages != null) { sourceCounts.set(image.pages, (sourceCounts.get(image.pages) ?? 0) + 1) }
}
function sourcePage(image: GalleryImage) {
  const origin = `选图 ${originalIndex(image) + 1}`
  if (image.pages == null) { return origin }
  return sourceCounts.get(image.pages) === 1 ? `P${image.pages}` : `${origin} · P${image.pages}`
}
const removed: { image: GalleryImage, position: number }[] = reactive([])
const thumbnails = ref<HTMLElement>()
// 原图响应可能禁止缓存。仅延迟清单中较远的副本，纸张预览和输出仍逐张加载、核对。
const thumbnailSlots = ref<HTMLImageElement[]>([])
const initialThumbnailCount = 8
const deferThumbnails = originalItems.length > initialThumbnailCount && typeof IntersectionObserver === 'function'
const startedThumbnails = reactive(new Set(deferThumbnails ? props.loadedIndices() : []))
if (deferThumbnails) {
  useIntersectionObserver(thumbnailSlots, (entries, observer) => {
    for (const { target, isIntersecting } of entries) {
      if (!isIntersecting || !open.value || !thumbnails.value?.contains(target)) { continue }
      startedThumbnails.add(Number((target as HTMLImageElement).dataset.thumbnailIndex))
      observer.unobserve(target)
    }
  }, { root: thumbnails, rootMargin: '80px' })
}
function thumbnailSource(image: GalleryImage) {
  const original = originalIndex(image)
  return !deferThumbnails || original < initialThumbnailCount || startedThumbnails.has(original) ? image.imageUrl : undefined
}

const settingsScroll = ref<HTMLElement>()
// 编辑与恢复均从打开时的同一份参数复制，不跟随后台更新。
const initial = props.initial
function freshSettings(): PrintSettings {
  return { ...defaultPrintSettings(), ...initial.layout, margins: { ...initial.layout.margins } }
}
const settings = reactive<PrintSettings>(freshSettings())
const defaultSettings = defaultPrintSettings()
// 每次提交都整体替换增强参数。仅保留本次打印的数值与选项，不记录影像或患者资料。
const { undo, redo, canUndo, canRedo, clear: clearImageHistory } = useRefHistory(toRef(settings, 'enhancement'), { capacity: 20, flush: 'sync' })
const linked = ref(true)
const marginPreset = computed(() => marginPresetValue(settings.margins))
const settingsTab = ref<'layout' | 'image' | 'output'>('layout')
const showList = ref(true)
const showSettings = ref(true)
const zoom = ref(1)
const filename = ref(props.filename)
const filenameEditing = ref(false)
const filenameDraft = ref('')
const filenameError = ref('')
function editFilename() { filenameDraft.value = filename.value; filenameError.value = ''; filenameEditing.value = true }
function saveFilename() {
  try { filename.value = resolvePrintFilename(filenameDraft.value); filenameEditing.value = false; filenameError.value = '' }
  catch (error) { filenameError.value = error instanceof Error ? error.message : '文件名无效' }
}
function cancelFilename() { filenameEditing.value = false; filenameError.value = '' }

const advancedSections = ref<string[]>([])
const presets = ref<PrintPreset[]>([])
const activePreset = ref('')
const presetModified = computed(() => {
  const preset = presets.value.find(item => item.name === activePreset.value)
  return Boolean(preset && JSON.stringify(preset.layout) !== JSON.stringify(capturePrintLayout(settings)))
})
const presetName = ref('')
const presetEditing = ref(false)
const deletePending = ref(false)
const presetStatus = ref('')
const presetError = ref(false)
const presetsAvailable = ref(true)
const presetWriting = ref(false)
const presetDisabled = computed(() => !presetsAvailable.value || presetWriting.value || props.printing)
let studioActive = true
onUnmounted(() => { studioActive = false })
function presetCommand(command: string) {
  if (presetDisabled.value) { return }
  if (command === 'save') { presetEditing.value = !presetEditing.value; deletePending.value = false }
  else if (command === 'update') { void commitPreset('update') }
  else if (command === 'delete') { deletePending.value = true; presetEditing.value = false }
}
function presetMessage(message: string, error = false) {
  presetStatus.value = message
  presetError.value = error
}
// 刷新已落盘的列表，保留预览中的排版。选中项在其他窗口被改动时禁止用旧参数覆盖。
function refreshPresets() {
  const name = activePreset.value
  const expected = presets.value.find(item => item.name === name)
  try {
    presets.value = readPrintPresets(localStorage)
    if (!presetsAvailable.value) { presetMessage('') }
    presetsAvailable.value = true
  }
  catch {
    presetsAvailable.value = false
    presetMessage('无法读取打印预设，原有数据未修改', true)
    return false
  }
  const actual = presets.value.find(item => item.name === name)
  if (name && (!actual || JSON.stringify(expected?.layout) !== JSON.stringify(actual.layout))) {
    activePreset.value = ''
    deletePending.value = false
    presetMessage('预设已在其他页面更改，请重新选择或使用新名称', true)
    return false
  }
  return true
}
refreshPresets()
useEventListener(window, 'storage', (event) => {
  if (!event.key || event.key.startsWith(PRINT_PRESETS_KEY) || event.key.startsWith(LEGACY_PRINT_PRESET_KEY)) {
    refreshPresets()
  }
})

function onPresetEnter(event: Event) {
  if (!(event instanceof KeyboardEvent) || event.isComposing || event.repeat) { return }
  event.preventDefault()
  void commitPreset('create')
}

async function commitPreset(action: 'create' | 'update' | 'delete') {
  if (presetDisabled.value || !open.value) { return }
  presetWriting.value = true
  try {
    const key = preferenceKey(PRINT_PRESETS_KEY)
    const name = action === 'create' ? validatePresetName(presetName.value) : activePreset.value
    if (!name) { return }
    if (action !== 'delete') { createPrintPlan(items.value, settings) }
    const layout = action === 'delete' ? undefined : capturePrintLayout(settings)

    function write() {
      if (!studioActive || !open.value || props.printing || key !== preferenceKey(PRINT_PRESETS_KEY)) { return }
      if (action === 'create' ? !presetEditing.value : activePreset.value !== name) { return }
      if (action === 'delete' && !deletePending.value) { return }
      if (!refreshPresets()) { return }
      const next = presets.value.slice()
      const index = next.findIndex(item => item.name === name)
      if (action === 'create' && index >= 0) {
        presetMessage('名称已存在，请使用其他名称或更新已有预设', true)
        return
      }
      if (action !== 'create' && index < 0) { return }
      if (!layout) { next.splice(index, 1) }
      else if (action === 'create') { next.push({ name, layout }) }
      else { next[index] = { name, layout } }
      presets.value = writePrintPresets(localStorage, next)
      activePreset.value = action === 'delete' ? '' : name
      deletePending.value = false
      if (action === 'create') {
        presetEditing.value = false
        presetName.value = ''
      }
      presetMessage(action === 'create' ? '已保存新预设' : action === 'update' ? '已更新当前预设' : '已删除预设，当前打印参数不变')
    }

    // 不排队执行过期操作。没有 Web Locks 的内网站点仍执行写前合并与写后核对。
    if (typeof navigator.locks?.request !== 'function') { write(); return }
    await navigator.locks.request(key, { ifAvailable: true }, (lock) => {
      if (!lock) {
        presetMessage('其他页面正在保存打印预设，请稍后重试', true)
        return
      }
      write()
    })
  }
  catch (error) {
    presetMessage(error instanceof Error && !(error instanceof DOMException) ? error.message : '无法保存预设，请核对本机存储后重试', true)
  }
  finally { presetWriting.value = false }
}

function restorePreset(name: string) {
  if (presetDisabled.value) { return }
  deletePending.value = false
  const preset = presets.value.find(item => item.name === name)
  if (!preset) { return }
  try {
    const next = { ...settings, ...capturePrintLayout({ ...defaultPrintSettings(), ...preset.layout }) }
    createPrintPlan(items.value, next, props.securityMark, props.securityOpacity, filename.value)
    Object.assign(settings, next)
    clearImageHistory()
    activePreset.value = name
    linked.value = Object.values(next.margins).every(value => value === next.margins.top)
    presetMessage('已应用预设')
  }
  catch { presetMessage('此预设不适用于当前打印内容', true) }
}
const index = ref(0)
const dragIndex = ref<number | null>(null)
const dropIndex = ref<number | null>(null)
function finishDrag() { dragIndex.value = null; dropIndex.value = null }
function reorder(from: number, to: number) {
  if (props.printing || from === to || from < 0 || to < 0 || from >= items.value.length || to >= items.value.length) { return }
  const selected = items.value[index.value]
  items.value = movePrintItem(items.value, from, to)
  index.value = Math.max(0, items.value.indexOf(selected))
}
function startDrag(i: number, event: DragEvent) {
  if (props.printing || items.value.length < 2) { event.preventDefault(); return }
  dragIndex.value = i
  if (event.dataTransfer) { event.dataTransfer.effectAllowed = 'move'; event.dataTransfer.setData('text/plain', 'print-order') }
}
function dragOver(i: number, event: DragEvent) { if (dragIndex.value !== null && !props.printing) { event.preventDefault(); dropIndex.value = i; if (event.dataTransfer) { event.dataTransfer.dropEffect = 'move' } } }
function drop(i: number, event: DragEvent) { if (dragIndex.value !== null) { event.preventDefault(); reorder(dragIndex.value, i); finishDrag() } }

const viewport = ref<HTMLElement>()
const frame = ref<HTMLIFrameElement>()
const available = ref({ width: 500, height: 600 })
const loaded = ref(false)
const previewError = ref('')
const failed = computed(() => !!previewError.value)
const preparation = defineModel<PrintPreparation | null>('preparation', { default: null })
const printError = computed(() => preparation.value && preparation.value.state !== 'waiting')
const preparationText = computed(() => {
  const status = preparation.value
  if (!status) { return '' }
  const image = status.index != null && items.value[status.index]
  if (!image) { return '打印影像清单不符，未送印，请重新打开预览' }
  const source = sourcePage(image)
  if (status.state === 'waiting') { return `已就绪 ${status.ready}/${status.total}，等待${source}` }
  return `${source} ${status.state === 'timeout' ? '加载超时' : '加载失败'}，未送印`
})
const retry = ref(0)
const previewRevision = ref(0)
let observer: ResizeObserver | undefined
let loadTimer: ReturnType<typeof setTimeout> | undefined
const result = computed(() => {
  try {
    return { plan: createPrintPlan(items.value, settings, props.securityMark, props.securityOpacity, filename.value), error: '' }
  }
  catch (error) {
    return { plan: null, error: error instanceof Error ? error.message : '打印参数无效' }
  }
})
const sourcePlan = computed(() => result.value.plan)
// 同一份打印快照内，按原选图序号绑定副本，不依赖可能重复的页码或当前显示下标。
const originalSlots = computed(() => items.value.map(originalIndex))
const preparedBySlot = shallowRef<Map<number, GalleryImage> | null>(null)
const prepared = computed(() => {
  const copies = preparedBySlot.value
  if (!copies || copies.size !== items.value.length) { return null }
  const ordered: GalleryImage[] = []
  for (const slot of originalSlots.value) {
    const copy = copies.get(slot)
    if (!copy) { return null }
    ordered.push(copy)
  }
  return ordered
})
const preparing = ref(false)
const enhancementError = ref('')
const comparingOriginal = ref(false)
const comparisonOpen = ref(false)
const comparisonPair = computed(() => {
  const original = items.value[index.value]?.imageUrl
  if (!original || comparingOriginal.value) { return null }
  const output = loaded.value && !failed.value && !preparing.value ? prepared.value?.[index.value]?.imageUrl : undefined
  return { original, output }
})

const plan = computed(() => {
  const source = sourcePlan.value
  if (!source || comparingOriginal.value || !enhancementActive(source.settings.enhancement)) { return source }
  if (!prepared.value) { return null }
  return createPrintPlan(prepared.value, source.settings, source.securityMark, source.securityOpacity, source.filename)
})
// 仅重排或调整纸张时沿用本批副本。增删选图、修改参数和重试均取消旧任务并释放副本。
const processingKey = computed(() => {
  const source = sourcePlan.value
  if (!source || !enhancementActive(source.settings.enhancement)) { return '' }
  return JSON.stringify([[...originalSlots.value].sort((a, b) => a - b), source.settings.enhancement])
})
const processingProgress = ref(0)
watch([processingKey, retry], ([key], _, onCleanup) => {
  const source = sourcePlan.value
  comparingOriginal.value = false
  preparedBySlot.value = null
  enhancementError.value = ''
  preparing.value = false
  processingProgress.value = 0
  if (!key || !source) { comparisonOpen.value = false; return }
  // 记录任务启动时的顺序。处理中也可以排序，返回的第 i 张始终归属于启动时的选图。
  const slots = originalSlots.value
  const current = new AbortController()
  preparing.value = true
  // 失败定位要用实际完成数，界面只按批更新，避免每张小图都重绘整个工作台。
  let completed = 0
  let progressTimer: ReturnType<typeof setTimeout> | undefined
  function reportProgress(n: number) {
    if (current.signal.aborted) { return }
    completed = n
    if (progressTimer !== undefined) { return }
    progressTimer = setTimeout(() => {
      progressTimer = undefined
      processingProgress.value = completed
    }, 120)
  }
  let release: (() => void) | undefined
  const start = setTimeout(async () => {
    try {
      const output = await prepareEnhancedPlan(source, current.signal, reportProgress)
      if (current.signal.aborted) { output.release(); return }
      release = output.release
      preparedBySlot.value = new Map(output.plan.images.map((image, i) => [slots[i], image]))
    }
    catch (error) {
      if (!current.signal.aborted) {
        const image = originalItems[slots[completed]]
        const reason = error instanceof TypeError ? '无法读取原图，请检查网络后重试' : error instanceof Error && !(error instanceof DOMException) ? error.message : '影像增强失败'
        enhancementError.value = image ? `${sourcePage(image)} · ${reason}` : reason
      }
    }
    finally {
      clearTimeout(progressTimer)
      if (!current.signal.aborted) { preparing.value = false }
    }
  }, 180)
  onCleanup(() => {
    clearTimeout(start)
    clearTimeout(progressTimer)
    current.abort()
    release?.()
  })
}, { immediate: true, flush: 'sync' })
const pdfSupported = computed(() => !!plan.value && supportsDirectPdf(plan.value))
const pdfReady = computed(() => props.canExportPdf && items.value.length <= ARCHIVE_LAYOUT_PDF_MAX_IMAGES && !comparingOriginal.value && !comparisonOpen.value && !filenameEditing.value && pdfSupported.value && loaded.value && !failed.value && !props.printing)
function exportPdf() {
  if (pdfReady.value && plan.value && verifyPreview()) { emit('pdf', plan.value) }
}
function resetEnhancement() { settings.enhancement = defaultEnhancement() }

// Pagination describes the selected layout, not the lifetime of the processed image URLs.
const totalPages = computed(() => Math.ceil(items.value.length / settings.perPage))
const sheet = computed(() => Math.max(0, Math.min(totalPages.value - 1, Math.floor(index.value / settings.perPage))))
const sheetSources = computed(() => {
  const start = sheet.value * settings.perPage
  return items.value.slice(start, start + settings.perPage).map(sourcePage).join(' · ')
})
// 反向排序可能保持下标为 0，但当前影像已改变。
watch([index, showList, () => items.value.length, () => items.value[index.value]], async () => {
  // 弹窗插槽内的 v-show 要等本轮更新完成，隐藏时滚动不会生效。
  await nextTick()
  if (!open.value || !showList.value) { return }
  const active = thumbnails.value?.querySelector<HTMLElement>('.print-thumbnail-row.active')
  active?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
})
watch(settingsTab, () => {
  if (settingsScroll.value) { settingsScroll.value.scrollTop = 0 }
}, { flush: 'post' })
const html = computed(() => plan.value ? buildPrintDocument(plan.value, 0) : '')
const fitScale = computed(() => plan.value ? Math.min(1, Math.max(0.1, (available.value.width - 24) / (plan.value.width * 96 / 25.4)), Math.max(0.1, (available.value.height - 24) / (plan.value.height * 96 / 25.4))) : 1)
const scale = computed(() => fitScale.value * zoom.value)
const pageNumber = computed(() => totalPages.value ? sheet.value + 1 : 0)
function jumpPage(value: number | undefined) {
  if (value !== undefined && Number.isFinite(value) && sourcePlan.value && totalPages.value && !props.printing) {
    const target = Math.max(1, Math.min(totalPages.value, Math.round(value)))
    if (target !== pageNumber.value) { index.value = (target - 1) * settings.perPage }
  }
}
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

function previewFailure(doc: Document | null | undefined, timeout = false) {
  const images = Array.from(doc?.images ?? [])
  if (images.length !== items.value.length) {
    return timeout ? '预览加载超时' : '预览清单数量不符'
  }
  const expected = plan.value?.images
  if (!expected || images.some((image, i) => image.getAttribute('src') !== expected[i]?.imageUrl)) {
    return '预览影像与当前清单不一致'
  }
  const index = images.findIndex(image => !image.complete || image.naturalWidth <= 0 || image.naturalHeight <= 0)
  if (index < 0) { return timeout ? '预览加载超时' : '' }
  return `${sourcePage(items.value[index])} ${timeout ? '加载超时' : '加载失败'}`
}

function verifyPreview() {
  const element = frame.value
  if (!open.value || !element || element.dataset.revision !== String(previewRevision.value)) { return false }
  const problem = previewFailure(element.contentDocument)
  if (!problem) { return true }
  loaded.value = false
  previewError.value = problem
  return false
}

function frameReady(event: Event) {
  const element = event.target as HTMLIFrameElement
  if (element !== frame.value || element.dataset.revision !== String(previewRevision.value) || !plan.value) { return }
  const doc = element.contentDocument
  if (!doc || !doc.querySelector('.print-page')) { return }
  clearTimeout(loadTimer)
  previewError.value = previewFailure(doc)
  loaded.value = false
  if (!failed.value) {
    preparePrintImages(doc, plan.value)
    updatePreviewSheet()
    loaded.value = true
  }
}
watch([html, retry], () => {
  previewRevision.value++
  loaded.value = false
  previewError.value = ''
  if (!props.printing) { preparation.value = null }
  clearTimeout(loadTimer)
  if (html.value) {
    loadTimer = setTimeout(() => { previewError.value = previewFailure(frame.value?.contentDocument, true) }, 12000)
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
onUnmounted(() => { observer?.disconnect(); clearTimeout(loadTimer) })
function remove(i: number) {
  if (props.printing || !items.value[i]) { return }
  removed.push({ image: items.value[i], position: i })
  items.value.splice(i, 1)
  index.value = Math.max(0, Math.min(index.value > i ? index.value - 1 : index.value, items.value.length - 1))
}
function undoRemove() {
  if (props.printing) { return }
  const entry = removed.pop()
  if (!entry) { return }
  index.value = Math.min(entry.position, items.value.length)
  items.value.splice(index.value, 0, entry.image)
}

function sortItems(command: string) {
  if (props.printing) { return }
  const current = items.value[index.value]
  const next = [...items.value]
  if (command === 'reverse') { next.reverse() }
  else { next.sort((a, b) => (command === 'type' ? Number(a.btype || 0) - Number(b.btype || 0) : 0) || originalIndex(a) - originalIndex(b)) }
  // 一次替换，避免同步观察器读到排序途中的重复项。
  items.value = next
  index.value = command === 'reverse' ? 0 : Math.max(0, next.indexOf(current))
}

function setMargin(value: number) {
  settings.margins = { top: value, bottom: value, left: value, right: value }
}
function setSide(side: keyof PrintSettings['margins'], value: number | undefined) {
  if (value === undefined) { return }
  if (linked.value) { setMargin(value) }
  else { settings.margins[side] = value }
}
function reset() {
  Object.assign(settings, freshSettings())
  clearImageHistory()
  linked.value = true
  advancedSections.value = []
  settingsTab.value = 'layout'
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
// The parent must still own this exact preview after an asynchronous permission check.
defineExpose({
  ownsPlan(candidate: PrintPlan) {
    return plan.value === candidate && loaded.value && !failed.value && verifyPreview()
  },
})

function confirm() {
  if (plan.value && loaded.value && !failed.value && !props.printing && !comparingOriginal.value && !comparisonOpen.value && !filenameEditing.value && verifyPreview()) { emit('print', plan.value) }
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
        <strong v-if="retainedSelection !== null">仅本页<template v-if="retainedSelection">，原已选 {{ retainedSelection }} 张保留</template></strong>
        <span class="mrr-overlay-description print-header-summary">共 {{ items.length }} 张影像 · {{ totalPages }} 页</span>
      </div>
    </template>
    <div v-loading="printing" class="print-studio" :class="{ 'list-hidden': !showList, 'settings-hidden': !showSettings }" @click.capture="blockWhilePrinting" @keydown.capture="blockWhilePrinting">
      <aside v-show="showList" class="print-studio-list">
        <div class="print-section-heading">
          <strong>待打印影像</strong>
          <div class="print-list-tools">
            <span>{{ items.length }} 张</span>
            <MrrCommandMenu popper-class="print-studio-popper" :disabled="items.length < 2 || printing" @command="sortItems">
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
            </MrrCommandMenu>
          </div>
        </div>
        <div ref="thumbnails" class="print-thumbnail-list">
          <div v-for="(image, i) in items" :key="originalIndex(image)" class="print-thumbnail-row" :class="{ 'active': i === index, 'on-sheet': Math.floor(i / settings.perPage) === sheet, 'drop-target': dropIndex === i && dragIndex !== i }" @dragover="dragOver(i, $event)" @drop="drop(i, $event)">
            <button type="button" class="print-drag" :draggable="items.length > 1 && !printing" :disabled="items.length < 2 || printing" :aria-label="`排序影像 ${sourcePage(image)}`" title="拖动排序；Alt+方向键移动" @dragstart="startDrag(i, $event)" @dragend="finishDrag" @keydown.alt.up.prevent="reorder(i, i - 1)" @keydown.alt.down.prevent="reorder(i, i + 1)">
              <GripVertical :size="14" />
            </button>
            <button type="button" class="print-thumbnail" :aria-current="i === index ? 'true' : undefined" :aria-label="`预览原始影像 ${sourcePage(image)}`" @click="index = i">
              <img ref="thumbnailSlots" :data-thumbnail-index="originalIndex(image)" :src="thumbnailSource(image)" alt="" loading="lazy" draggable="false">
              <span><b>{{ sourcePage(image) }}</b><small :title="getTypeLabel(image.btype)">{{ getTypeLabel(image.btype) }}</small><small v-if="settings.perPage > 1">打印页 {{ Math.floor(i / settings.perPage) + 1 }}</small></span>
            </button>
            <el-button text size="small" :icon="X" :aria-label="`移除原始影像 ${sourcePage(image)}`" @click="remove(i)" />
          </div>
        </div>
        <el-button v-if="removed.length" class="print-undo" text type="primary" size="small" :disabled="printing" @click="undoRemove">
          撤销移除（{{ removed.length }}）
        </el-button>
      </aside>
      <section class="print-preview">
        <div class="print-section-heading">
          <div class="print-preview-tools">
            <el-button text size="small" :icon="PanelLeft" aria-label="切换影像列表" :aria-pressed="showList" @click="showList = !showList" /><strong>{{ comparisonOpen ? '影像效果对照' : '纸张预览' }}</strong>
          </div>
          <div class="print-preview-tools">
            <el-button v-if="comparisonOpen" size="small" @click="comparisonOpen = false">
              返回纸张预览
            </el-button>
            <el-button v-else-if="comparisonPair?.output" size="small" :disabled="printing" @click="comparisonOpen = true">
              效果对照
            </el-button>
            <span v-else>{{ settings.paper }} · {{ settings.orientation === 'portrait' ? '纵向' : '横向' }}</span>
            <el-button v-if="enhancementActive(settings.enhancement) && prepared && !comparisonOpen" text size="small" aria-label="对照原图（仅预览）" :aria-pressed="comparingOriginal" @click="comparingOriginal = !comparingOriginal">
              {{ comparingOriginal ? '返回增强' : '原图' }}
            </el-button>
            <el-button text size="small" :icon="PanelRight" aria-label="切换打印设置" :aria-pressed="showSettings" @click="showSettings = !showSettings" />
          </div>
        </div>
        <div v-if="sheetSources && !comparisonOpen" class="print-source-pages" role="status">
          <span>本页原图</span><strong>{{ sheetSources }}</strong>
        </div>
        <!-- 同一选图调参时保留对照位置，等待新副本期间只展示进度或错误。 -->
        <PrintImageCompare v-if="comparisonOpen && comparisonPair" :key="originalSlots[index]" v-bind="comparisonPair" :security-mark="securityMark" :security-opacity="securityOpacity" />
        <div v-show="!comparisonOpen || !comparisonPair?.output" ref="viewport" class="print-paper-viewport">
          <div v-if="plan" class="print-paper-shell" :style="{ width: `${paperWidth * scale}px`, height: `${paperHeight * scale}px` }">
            <iframe
              :key="previewRevision"
              ref="frame"
              :data-revision="previewRevision"
              tabindex="-1"
              title="待打印纸张预览"
              class="print-paper-frame"
              sandbox="allow-same-origin"
              :srcdoc="html"
              :style="{ width: `${paperWidth}px`, height: `${paperHeight}px`, transform: `scale(${scale})`, visibility: loaded ? 'visible' : 'hidden' }"
              @load="frameReady"
            />
            <div v-if="!loaded" class="print-preview-status">
              <span>{{ failed ? `${previewError}，暂不能打印` : '正在准备打印影像…' }}</span>
              <el-button v-if="failed" size="small" @click="retry++">
                重新加载
              </el-button>
            </div>
          </div>
          <div v-else-if="preparing || enhancementError" class="print-preview-status print-processing-status">
            <div v-if="enhancementError" role="alert" class="print-processing-error">
              <strong><CircleAlert :size="17" />增强中断，尚未输出</strong>
              <span>{{ enhancementError }}</span>
            </div>
            <template v-else>
              <strong>正在增强影像 {{ processingProgress }} / {{ items.length }}</strong>
              <progress :value="processingProgress" :max="items.length" aria-label="增强影像进度" />
            </template>
            <div class="print-processing-actions">
              <el-button v-if="enhancementError" size="small" type="primary" @click="retry++">
                重新增强
              </el-button>
              <el-button size="small" @click="resetEnhancement">
                {{ enhancementError ? '恢复原图' : '取消增强' }}
              </el-button>
            </div>
          </div>
          <AppError v-else class="print-plan-error" :message="result.error" :retryable="false" size="compact" />
        </div>
        <div v-show="!comparisonOpen" class="print-navigation">
          <el-button :icon="ArrowLeft" circle size="small" :disabled="!sourcePlan || printing || sheet === 0" aria-label="上一打印页" @click="jumpPage(pageNumber - 1)" />
          <div class="print-page-counter">
            <el-input-number :model-value="pageNumber" :min="totalPages ? 1 : 0" :max="totalPages" :disabled="!sourcePlan || printing" :controls="false" size="small" aria-label="跳转打印页" @update:model-value="jumpPage" /><span>/ {{ totalPages }}</span>
          </div>
          <el-button :icon="ArrowRight" circle size="small" :disabled="!sourcePlan || printing || sheet >= totalPages - 1" aria-label="下一打印页" @click="jumpPage(pageNumber + 1)" />
          <el-button size="small" text @click="zoom = 1">
            适应页面
          </el-button>
          <label class="print-zoom"><input v-model.number="zoom" type="range" min="1" max="3" step="0.25" aria-label="纸张预览缩放"><span>{{ Math.round(zoom * 100) }}%</span></label>
        </div>
      </section>
      <aside v-show="showSettings" class="print-settings">
        <div class="print-section-heading">
          <strong>打印设置</strong><el-button text size="small" @click="reset">
            恢复默认
          </el-button>
        </div>
        <div class="print-preset-panel">
          <el-select :model-value="activePreset" :disabled="presetDisabled" popper-class="print-studio-popper" placeholder="选择打印预设" aria-label="打印预设" @update:model-value="restorePreset">
            <el-option v-for="preset in presets" :key="preset.name" :label="preset.name" :value="preset.name" />
          </el-select>
          <div class="print-preset-actions">
            <span v-if="presetModified" class="print-modified" role="status">已修改</span><MrrCommandMenu popper-class="print-studio-popper" :disabled="presetDisabled" @command="presetCommand">
              <el-button text size="small" :icon="Ellipsis" aria-label="预设管理" :disabled="presetDisabled" /><template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="save" :disabled="presets.length >= MAX_PRINT_PRESETS">
                    另存为
                  </el-dropdown-item><el-dropdown-item command="update" :disabled="!activePreset || !presetModified">
                    更新
                  </el-dropdown-item><el-dropdown-item command="delete" data-menu-tone="danger" :disabled="!activePreset">
                    删除
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </MrrCommandMenu>
          </div>
          <div v-if="presetEditing" class="print-preset-edit">
            <el-input v-model="presetName" maxlength="32" placeholder="预设名称（勿填写患者信息）" aria-label="预设名称" :disabled="presetDisabled" @keydown.enter="onPresetEnter" />
            <el-button size="small" type="primary" :disabled="presetDisabled" @click="commitPreset('create')">
              保存
            </el-button>
          </div>
          <div v-if="deletePending" class="print-preset-edit">
            <span class="print-note">删除「{{ activePreset }}」？</span>
            <el-button size="small" type="danger" plain :disabled="presetDisabled" @click="commitPreset('delete')">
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
        <el-segmented v-model="settingsTab" aria-label="打印设置分区" :options="[{ label: '排版', value: 'layout' }, { label: '影像', value: 'image' }, { label: '输出', value: 'output' }]" block class="print-settings-tabs" />
        <div ref="settingsScroll" class="print-settings-scroll">
          <div v-show="settingsTab === 'layout'" class="print-settings-section">
            <h3>纸张与排版 <small>初始 · {{ initial.label }}</small></h3>
            <label class="print-field print-paper-size"><span>纸张规格</span><el-select v-model="settings.paper" popper-class="print-studio-popper" aria-label="纸张规格"><el-option v-for="paper in Object.keys(PRINT_PAPERS)" :key="paper" :label="`${paper} · ${PRINT_PAPERS[paper as keyof typeof PRINT_PAPERS].join(' × ')} mm`" :value="paper" /></el-select></label>
            <span class="print-setting-label">方向</span><el-radio-group v-model="settings.orientation" class="print-visual-options" aria-label="打印方向">
              <el-radio-button v-for="direction in (['portrait', 'landscape'] as const)" :key="direction" :value="direction">
                <svg viewBox="0 0 48 32" aria-hidden="true"><rect :x="direction === 'portrait' ? 15 : 8" :y="direction === 'portrait' ? 2 : 7" :width="direction === 'portrait' ? 18 : 32" :height="direction === 'portrait' ? 28 : 18" rx="1" fill="none" stroke="currentColor" /></svg>{{ direction === 'portrait' ? '纵向' : '横向' }}
              </el-radio-button>
            </el-radio-group>
            <span class="print-setting-label">每页影像</span><el-radio-group v-model="settings.perPage" class="print-visual-options" aria-label="每页影像">
              <el-radio-button v-for="n in ([1, 2, 4] as const)" :key="n" :value="n">
                <svg viewBox="0 0 48 32" aria-hidden="true"><svg :x="settings.orientation === 'portrait' ? 14 : 8" :y="settings.orientation === 'portrait' ? 2 : 6" :width="settings.orientation === 'portrait' ? 20 : 32" :height="settings.orientation === 'portrait' ? 28 : 20" viewBox="0 0 100 100" preserveAspectRatio="none"><rect x="2" y="2" width="96" height="96" rx="3" fill="none" stroke="currentColor" stroke-width="3" /><rect v-for="i in n" :key="i" :x="10 + ((n === 4 || (n === 2 && settings.orientation === 'landscape')) ? (i - 1) % 2 * 42 : 0)" :y="10 + (n === 4 ? Math.floor((i - 1) / 2) * 42 : n === 2 && settings.orientation === 'portrait' ? (i - 1) * 42 : 0)" :width="n === 4 || (n === 2 && settings.orientation === 'landscape') ? 38 : 80" :height="n === 4 || (n === 2 && settings.orientation === 'portrait') ? 38 : 80" fill="currentColor" opacity=".45" /></svg></svg>{{ n }} 张
              </el-radio-button>
            </el-radio-group>
            <el-checkbox v-model="settings.autoRotate">
              自动旋转影像
            </el-checkbox>
            <label class="print-field"><span>对齐方式</span><el-segmented v-model="settings.align" aria-label="对齐方式" :options="[{ label: '居中', value: 'center' }, { label: '顶部', value: 'top' }]" /></label>
            <h3>页边距 <small>mm</small></h3>
            <div class="print-margin-presets" role="group" aria-label="页边距预设">
              <el-button v-for="value in PRINT_MARGIN_PRESETS" :key="value" size="small" :type="marginPreset === value ? 'primary' : 'default'" :aria-pressed="marginPreset === value" @click="setMargin(value)">
                {{ value }}
              </el-button>
            </div>
            <span class="print-note">{{ marginPreset === undefined ? '自定义边距' : `当前边距 ${marginPreset} mm` }}</span>
            <PrintMarginMap :margins="settings.margins" :paper="settings.paper" :orientation="settings.orientation" :linked="linked" :disabled="printing" @change="settings.margins = $event" />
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
            <ParameterControl v-model="settings.borderWidth" :default-value="defaultSettings.borderWidth" label="边框宽度" unit="mm" :disabled="!settings.borderEnabled" :min="0" :max="10" :step="0.1" :precision="1" />
          </div>
          <PrintImageSettings
            v-show="settingsTab === 'image'" v-model="settings.enhancement"
            :count="items.length" :single-source="open && items.length === 1 ? items[0] : null"
            :printing="printing" :preparing="preparing" :can-undo="canUndo" :can-redo="canRedo"
            @undo="undo" @redo="redo"
          />
          <el-collapse v-show="settingsTab === 'output'" v-model="advancedSections" class="print-advanced-settings">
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
                  <el-segmented v-model="settings.watermarkLayout" aria-label="水印布局" :options="[{ label: '居中', value: 'center' }, { label: '平铺', value: 'tile' }]" />
                  <ParameterControl v-model="settings.watermarkOpacity" :default-value="defaultSettings.watermarkOpacity" :min="5" :max="35" label="透明度" unit="%" />
                  <ParameterControl v-model="settings.watermarkSize" :default-value="defaultSettings.watermarkSize" :min="12" :max="40" label="字号" unit="pt" />
                  <ParameterControl v-model="settings.watermarkAngle" :default-value="defaultSettings.watermarkAngle" :min="-60" :max="60" label="旋转角度" unit="°" />
                </template>
              </div>
            </el-collapse-item>
            <el-collapse-item v-if="canExportPdf" title="电子文档输出" name="pdf-output">
              <div class="print-advanced-content">
                <el-segmented v-model="settings.pdfEncoding" aria-label="PDF 编码" :options="[{ label: '无损', value: 'lossless' }, { label: '高质量 JPEG', value: 'jpeg' }]" />
                <p class="print-note">
                  300 DPI 页面栅格化，包含页码、页眉页脚及水印。无损指页面像素无损编码，不代表原始扫描字节或 OCR。
                </p>
              </div>
            </el-collapse-item>
          </el-collapse>
          <p v-if="settingsTab !== 'image'" class="print-note">
            影像始终等比适应纸张，不裁切。打印机、份数及单双面在系统打印面板设置。
          </p>
        </div>
      </aside>
    </div>
    <template #footer>
      <div class="print-footer">
        <div class="print-output-summary">
          <div v-if="filenameEditing" class="print-filename-edit is-editing">
            <el-input v-model="filenameDraft" size="small" aria-label="输出文件名称" @keydown.enter.prevent="saveFilename" @keydown.esc.stop="cancelFilename" /><el-button size="small" @click="saveFilename">
              确定名称
            </el-button><el-button text size="small" @click="cancelFilename">
              取消编辑
            </el-button>
          </div>
          <div v-else class="print-filename-edit">
            <span class="print-output-label">输出文件</span>
            <span class="print-output-filename" :title="`${filename}.pdf`">{{ filename }}.pdf</span><el-button text size="small" :icon="Pencil" aria-label="修改输出文件名称" :disabled="printing" @click="editFilename" />
          </div>
          <span v-if="preparationText" :role="printError ? 'alert' : 'status'">{{ preparationText }}</span>
          <span v-if="filenameError" role="alert">{{ filenameError }}</span>
          <span v-if="preparing" role="status">正在增强影像，暂不可输出</span>
        </div>
        <span v-if="failed" role="alert">部分影像加载失败</span>
        <span v-else-if="comparisonOpen || comparingOriginal" role="status">退出对照后可输出</span>
        <span v-else-if="canExportPdf && items.length > ARCHIVE_LAYOUT_PDF_MAX_IMAGES" role="status">排版 PDF 每次最多 {{ ARCHIVE_LAYOUT_PDF_MAX_IMAGES }} 张</span>
        <div class="print-footer-actions">
          <el-button @click="open = false">
            取消
          </el-button>
          <el-button v-if="canExportPdf" :disabled="!pdfReady" :title="items.length > ARCHIVE_LAYOUT_PDF_MAX_IMAGES ? `排版 PDF 最多 ${ARCHIVE_LAYOUT_PDF_MAX_IMAGES} 张，请分批导出` : '300 DPI 排版 PDF'" @click="exportPdf">
            保存排版 PDF
          </el-button>
          <el-button type="primary" :icon="Printer" :loading="printing" :disabled="!plan || !loaded || failed || comparingOriginal || comparisonOpen || filenameEditing" @click="confirm">
            {{ printError ? '重试打印' : '确认打印' }}
          </el-button>
        </div>
      </div>
    </template>
  </MrrDialog>
</template>

<style scoped>
.print-studio {
  display: grid;
  grid-template-columns: 216px minmax(0, 1fr) 324px;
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
.print-studio.list-hidden { grid-template-columns: minmax(0, 1fr) 324px; }
.print-studio.settings-hidden { grid-template-columns: 216px minmax(0, 1fr); }
.print-studio.list-hidden.settings-hidden { grid-template-columns: minmax(0, 1fr); }
.print-preview { background: var(--surface-muted); border-inline: 1px solid var(--divider); }

.print-section-heading {
  display: flex;
  flex: none;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  min-height: 38px;
  font-size: var(--mrr-font-size-md);
  color: var(--mrr-card-foreground);
}

.print-section-heading span,
.print-note,
.print-thumbnail small,
.print-footer { font-size: 12px; color: var(--text-secondary); }
.print-preview > .print-section-heading { padding: 8px 16px; }

.print-studio-list > .print-section-heading,
.print-settings > .print-section-heading {
  padding-bottom: var(--mrr-space-2);
  border-bottom: 1px solid var(--mrr-border);
}

.print-source-pages {
  display: flex;
  flex: none;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  justify-content: center;
  margin-bottom: var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.print-source-pages strong { color: var(--mrr-card-foreground); }
.print-output-label { flex: none; padding-right: var(--mrr-space-1); color: var(--mrr-muted-foreground); }
.print-undo { align-self: center; }
.print-footer-actions :deep(.el-button + .el-button) { margin-left: 0; }

.print-dialog-title { display: flex; flex-wrap: wrap; gap: 4px 12px; align-items: baseline; min-width: 0; }
.print-dialog-title .mrr-overlay-title { padding-right: 0; }
.print-header-summary { white-space: nowrap; }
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

.print-preset-panel { position: relative; display: flex; flex: none; flex-wrap: wrap; gap: 6px; align-items: center; padding: 4px; }
.print-preset-panel > :deep(.el-select) { flex: 1; min-width: 0; }
.print-preset-actions { display: flex; gap: 4px; align-items: center; }

.print-preset-panel > .print-note,
.print-preset-panel > .print-preset-edit { flex-basis: 100%; }
.print-modified { font-size: 11px; color: var(--text-secondary); white-space: nowrap; }
.print-settings-tabs { flex: none; }
.print-settings-section { display: flex; flex-direction: column; gap: 7px; }
.print-setting-label { font-size: 12px; }
.print-visual-options { display: flex; }
.print-visual-options :deep(.el-radio-button) { flex: 1; }
.print-visual-options :deep(.el-radio-button__inner) { display: flex; flex-direction: column; gap: 4px; align-items: center; width: 100%; padding: 6px; }
.print-visual-options svg { width: 40px; height: 28px; }
.print-margin-presets { display: flex; gap: 4px; }
.print-margin-presets > :deep(.el-button) { flex: 1; min-width: 0; padding: 4px; margin: 0; }
.print-preview-tools { display: flex; flex-wrap: wrap; gap: 4px; align-items: center; }
.print-preview-tools :deep(.el-button) { margin: 0; }
.print-drag { display: flex; flex: none; align-items: center; justify-content: center; width: 16px; padding: 0; color: var(--text-secondary); cursor: grab; background: transparent; border: 0; }
.print-drag:focus-visible { outline: 2px solid var(--color-primary); outline-offset: 1px; border-radius: 3px; }
.print-drag:disabled { cursor: default; opacity: 0.3; }
.print-thumbnail-row.on-sheet:not(.active) { background: var(--surface-muted); }
.print-thumbnail-row.drop-target { border-color: var(--color-primary); border-style: dashed; }
.print-filename-edit { display: flex; gap: 4px; align-items: center; min-width: 0; }
.print-filename-edit :deep(.el-button) { flex: none; margin: 0; }
.print-filename-edit > :deep(.el-input) { flex: 1; min-width: 100px; }
.print-zoom { display: flex; gap: 4px; align-items: center; font-size: 11px; }
.print-zoom input { width: 64px; accent-color: var(--color-primary); }

.print-preset-edit { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.print-preset-edit > :deep(.el-input) { flex: 1; min-width: 100px; }
.print-preset-edit > :deep(.el-button) { margin: 0; }
.print-thumbnail-row { display: flex; flex: 0 0 auto; gap: 2px; align-items: center; min-width: 0; padding: 4px; border: 1px solid transparent; border-radius: var(--mrr-radius-md); }
.print-thumbnail-row:hover { background: var(--surface-muted); }
.print-thumbnail-row.active { background: var(--mrr-tone-primary-soft); border-color: var(--color-primary); }
.print-thumbnail { display: flex; flex: 1; gap: 8px; align-items: center; min-width: 0; padding: 4px; color: inherit; text-align: start; cursor: pointer; background: transparent; border: 0; }
.print-thumbnail-row > :deep(.el-button) { flex: none; margin: 0; }
.print-thumbnail img { flex: none; width: 44px; height: 62px; object-fit: contain; background: #fff; border: 1px solid var(--divider); border-radius: 2px; }
.print-thumbnail span { display: grid; gap: 3px; min-width: 0; }
.print-thumbnail b { font-size: 13px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.print-thumbnail small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.print-paper-viewport { display: flex; flex: 1; min-height: 0; overflow: auto; }
.print-plan-error { width: 100%; margin: auto; }
.print-paper-shell { position: relative; flex: none; margin: auto; overflow: hidden; background: #fff; box-shadow: var(--mrr-shadow-md); }
.print-paper-frame { position: absolute; top: 0; left: 0; border: 0; transform-origin: top left; }
.print-preview-status { position: absolute; inset: 0; display: flex; flex-direction: column; gap: 8px; align-items: center; justify-content: center; color: #475569; }
.print-processing-status { position: static; gap: 12px; width: min(340px, 100%); min-width: 0; padding: 12px; margin: auto; font-variant-numeric: tabular-nums; color: var(--text-primary); text-align: center; overflow-wrap: anywhere; }
.print-processing-status progress { width: min(220px, 100%); height: 6px; overflow: hidden; appearance: none; accent-color: var(--mrr-primary); border: 0; border-radius: 6px; }
.print-processing-status progress::-webkit-progress-bar { background: var(--divider); }
.print-processing-status progress::-webkit-progress-value { background: var(--mrr-primary); border-radius: 6px; }
.print-processing-error { display: grid; gap: 6px; }
.print-processing-error strong { display: flex; gap: 6px; align-items: center; justify-content: center; color: var(--mrr-tone-warning-ink); }
.print-processing-actions { display: flex; flex-wrap: wrap; gap: 8px; justify-content: center; margin-top: 4px; }
.print-processing-actions :deep(.el-button) { margin: 0; }
.print-navigation { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: center; padding: 10px; font-variant-numeric: tabular-nums; }
.print-settings-scroll { display: flex; flex: 1; flex-direction: column; gap: 7px; min-height: 0; padding: 4px; overflow-y: auto; scroll-padding: 4px; }
.print-settings h3 { padding-top: 10px; margin: 6px 0 1px; font-size: 13px; border-top: 1px solid var(--divider); }
.print-settings h3:first-child { padding-top: 0; margin-top: 0; border: 0; }
.print-field { display: flex; gap: 8px; align-items: center; justify-content: space-between; font-size: 12px; }

.print-field > :deep(.el-select),
.print-field > :deep(.el-input-number) { width: 124px; }
.print-paper-size > :deep(.el-select) { flex: 1; width: auto; min-width: 0; }
.print-paper-size > span { flex: none; }
.print-settings-scroll > * { flex-shrink: 0; }

/* Element Plus can replace the shared outer shadow with its inset-only
 * select focus style when component styles are loaded later. */
.print-settings :deep(.el-select__wrapper.is-focused),
.print-settings :deep(.el-select__wrapper:focus-within) {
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

.print-advanced-settings :deep(.el-collapse-item__wrap),
.print-advanced-settings :deep(.el-collapse-item__header) { background: transparent; }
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
.print-page-counter { display: flex; gap: 4px; align-items: center; white-space: nowrap; }
.print-page-counter :deep(.el-input-number) { width: 48px; }
.print-page-counter :deep(.el-input__wrapper) { padding: 0 4px; }

@media (max-width: 850px) {
  .print-studio { grid-template-rows: minmax(200px, 1fr) minmax(180px, 36%); grid-template-columns: 160px minmax(0, 1fr); overflow: hidden; }
  .print-studio.list-hidden { grid-template-columns: minmax(0, 1fr); }
  .print-studio.settings-hidden { grid-template-rows: minmax(0, 1fr); grid-template-columns: 160px minmax(0, 1fr); }
  .print-studio.list-hidden.settings-hidden { grid-template-columns: minmax(0, 1fr); }
  .print-settings { grid-column: 1 / -1; border-top: 1px solid var(--divider); }
  .print-preview { border-inline-end: 0; }
}

@media (max-width: 520px) {
  .print-studio,
  .print-studio.settings-hidden { grid-template-columns: minmax(0, 1fr); }
  .print-studio:not(.list-hidden) { grid-template-rows: 112px minmax(100px, 1fr) minmax(180px, 38%); }
  .print-studio:not(.list-hidden).settings-hidden { grid-template-rows: 122px minmax(0, 1fr); }
  .print-studio.list-hidden.settings-hidden { grid-template-rows: minmax(0, 1fr); }
  .print-studio-list { position: relative; padding: 4px 8px; }
  .print-undo { position: absolute; top: 4px; right: 68px; padding-inline: 2px; }
  .print-section-heading { min-height: 28px; font-size: var(--mrr-font-size-sm); }
  .print-source-pages { gap: 4px; margin: 0; font-size: var(--mrr-font-size-xs); }
  .print-output-label { display: none; }
  .print-navigation { gap: 4px; padding: 4px; }
  .print-footer-actions :deep(.el-button) { padding-inline: 8px; }
  .print-thumbnail-list { flex-direction: row; overflow: auto hidden; }
  .print-thumbnail-row { width: 168px; padding: 2px; }
  .print-thumbnail { padding: 2px; }
  .print-thumbnail small + small { display: none; }
  .print-thumbnail img { width: 32px; height: 44px; }
  .print-settings { padding: 8px; overflow-y: auto; }
  .print-settings-scroll { flex: none; overflow: visible; }
  .print-settings-tabs { position: sticky; top: 0; z-index: 2; }
  .print-preview { min-width: 0; }
  .print-footer { flex-wrap: wrap; }
  .print-output-summary { flex-basis: 100%; }
  .print-footer-actions { justify-content: flex-end; width: 100%; }
  .print-filename-edit.is-editing { flex-wrap: wrap; }
}

@media (max-width: 850px) and (max-height: 700px) {
  .print-studio { overflow-y: auto; }
  .print-studio:not(.settings-hidden) { grid-template-rows: minmax(220px, 1fr) 260px; }
}

@media (max-width: 520px) and (max-height: 760px) {
  .print-studio { overflow-y: auto; }
  .print-studio:not(.list-hidden):not(.settings-hidden) { grid-template-rows: 112px 280px 260px; }
  .print-studio.list-hidden:not(.settings-hidden) { grid-template-rows: 280px 260px; }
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
