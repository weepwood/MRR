<script setup lang="ts">
import type { ToolbarDirection } from '../utils/floating-toolbar'
import type { ToolbarItemId } from '../utils/toolbar-registry'
import type { ToolCommand } from './ReaderToolbarTool.vue'
import { Check, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, Ellipsis, Expand, EyeOff, ListFilter, Minus, PanelLeft, PanelTop, RotateCcw, ScanLine, Settings, Settings2 } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { keepToolbarOpen } from '../composables/useToolbarAutoHide'
import { canUseReaderTool } from '../utils/reader-access'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'
import { openReadingSettings, READER_PREFERENCES_CHANGED, readingSettingsOpen, readReaderPreferences, useReaderBehavior, writeReaderPreferences } from '../utils/reader-settings'
import { normalizeToolbarItems, splitToolbarItems, toolbarSpace } from '../utils/toolbar-registry'
import ReaderToolbarEditor from './ReaderToolbarEditor.vue'
import ReaderToolbarTool from './ReaderToolbarTool.vue'

const props = defineProps<{
  showTypeCode?: boolean
  inline?: boolean
  scale?: number
  ready?: boolean
  pagePrint?: 'enabled' | 'disabled'
  canZoomIn?: boolean
  canZoomOut?: boolean
  activeIndex: number
  total: number
  direction: ToolbarDirection
  collapsed?: boolean
  autoLong: boolean
  isLong: boolean
  longMode: boolean
  original: boolean
  magnifier: boolean
  enhanced: boolean
  adjustmentsOpen: boolean
}>()
const emit = defineEmits<{ seek: [index: number], command: [command: ToolCommand], resetPosition: [], toggleDirection: [], toggleCollapsed: [], toggleAutoLong: [], openMore: [], fullscreen: [] }>()
const defaults = readReaderPreferences()
const configured = ref<ToolbarItemId[]>(defaults.items)
const { autoHide } = useReaderBehavior()
function syncReaderPreferences(event: Event) {
  const patch = (event as CustomEvent<Partial<typeof defaults>>).detail
  if (patch?.items) { configured.value = normalizeToolbarItems(patch.items) }
}
onMounted(() => window.addEventListener(READER_PREFERENCES_CHANGED, syncReaderPreferences))
onBeforeUnmount(() => window.removeEventListener(READER_PREFERENCES_CHANGED, syncReaderPreferences))
const windowSize = ref({ width: window.innerWidth, height: window.innerHeight })
const toolbarRoot = ref<HTMLElement | null>(null)
const hostSize = ref({ width: window.innerWidth, height: window.innerHeight })
let hostObserver: ResizeObserver | undefined
let resizeFrame: number | undefined
// 工具栏折叠会改变自身尺寸，避免在同一次观察回调中再次触发布局。
function scheduleHostResize() {
  if (resizeFrame !== undefined) { return }
  resizeFrame = requestAnimationFrame(() => {
    resizeFrame = undefined
    resize()
  })
}
const vertical = computed(() => props.direction === 'vertical')
const pageWidth = computed(() => Math.max(44, 16 + String(Math.max(1, props.total)).length * 16))
const scaleLabel = computed(() => props.ready ? `${Math.round((props.scale ?? 1) * 100)}%` : '—')
const items = computed(() => {
  // 先过滤不适用于当前阅读模式的操作，避免占用常驻栏或在更多菜单中重复出现。
  const applicable = (id: ToolbarItemId) => canUseReaderTool(id) && (id !== 'printPage' || !!(props.inline && props.pagePrint))
  // 单页没有旋转和长图模式切换，保留在更多菜单中提示全屏可用。
  const candidates = configured.value.filter(id => applicable(id) && !(props.inline && (id === 'rotate' || id === 'mode')))
  const { available, scaleInMenu } = toolbarSpace(hostSize.value, props.direction, pageWidth.value, !!props.inline, candidates)
  const { pinned, overflow } = splitToolbarItems(candidates, props.direction, available, 4, props.showTypeCode)
  return { pinned, overflow: overflow.filter(applicable), scaleInMenu }
})
const hiddenActiveTools = computed(() =>
  (props.magnifier && items.value.overflow.includes('magnifier'))
  || (props.enhanced && items.value.overflow.includes('enhance')),
)
const toolState = computed(() => ({
  showTypeCode: props.showTypeCode,
  inline: props.inline,
  scale: props.scale,
  ready: props.ready,
  pagePrint: props.pagePrint,
  canZoomIn: props.canZoomIn,
  canZoomOut: props.canZoomOut,
  longMode: props.longMode,
  isLong: props.isLong,
  original: props.original,
  magnifier: props.magnifier,
  enhanced: props.enhanced,
  adjustmentsOpen: props.adjustmentsOpen,
}))
function resize() {
  windowSize.value = { width: window.innerWidth, height: window.innerHeight }
  const host = toolbarRoot.value?.closest<HTMLElement>(props.inline ? '.preview-panel' : '.el-image-viewer__wrapper')
  hostSize.value = host ? { width: host.clientWidth, height: host.clientHeight } : windowSize.value
}
onMounted(() => {
  resize()
  window.addEventListener('resize', resize)
  const host = toolbarRoot.value?.closest('.preview-panel')
  if (props.inline && host && typeof ResizeObserver !== 'undefined') {
    hostObserver = new ResizeObserver(scheduleHostResize)
    hostObserver.observe(host)
  }
})
onBeforeUnmount(() => {
  hostObserver?.disconnect()
  if (resizeFrame !== undefined) { cancelAnimationFrame(resizeFrame) }
  window.removeEventListener('resize', resize)
})

const editingPage = ref(false)
const pageInput = ref('')
const pageField = ref<HTMLInputElement | null>(null)
const pageButton = ref<HTMLButtonElement | null>(null)
function startSeek() {
  pageInput.value = String(props.activeIndex + 1)
  editingPage.value = true
  void nextTick(() => { pageField.value?.focus(); pageField.value?.select() })
}
function finishSeek(commit = false, restoreFocus = false) {
  if (!editingPage.value) { return }
  const page = Number(pageInput.value)
  if (commit && (!/^\d+$/.test(pageInput.value.trim()) || !Number.isInteger(page) || page < 1 || page > props.total)) {
    const field = pageField.value
    field?.setCustomValidity(`请输入 1 至 ${props.total} 之间的页码`)
    field?.reportValidity()
    field?.select()
    return
  }
  editingPage.value = false
  if (commit) { emit('seek', page - 1) }
  if (restoreFocus) { void nextTick(() => pageButton.value?.focus({ preventScroll: true })) }
}
function stepPage(event: KeyboardEvent) {
  // 全屏保留查看器的方向键处理。页码输入中左右键只移动光标。
  if (!props.inline || event.isComposing || event.altKey || event.metaKey || event.ctrlKey || event.shiftKey) { return }
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') { return }
  event.preventDefault()
  turn(event.key === 'ArrowLeft' ? -1 : 1)
}
function turn(delta: number, event?: MouseEvent) {
  const target = props.activeIndex + delta
  if (target >= 0 && target < props.total) { emit('seek', target) }
  if (event) { restoreReaderFocusAfterPointer(event) }
}

const moreOpen = ref(false)
keepToolbarOpen(() => moreOpen.value || editingPage.value || props.adjustmentsOpen || readingSettingsOpen.value)
const customizing = ref(false)
const moreButton = ref<HTMLButtonElement | null>(null)
const morePanel = ref<HTMLElement | null>(null)
let menuObserver: ResizeObserver | undefined
function positionMore() {
  const anchor = moreButton.value?.getBoundingClientRect()
  const root = toolbarRoot.value?.getBoundingClientRect()
  const panel = morePanel.value
  if (!anchor || !root || !panel) { return }
  const inset = 8
  const gap = 8
  const toolbar = toolbarRoot.value?.closest('.mrr-floating-viewer-toolbar')?.getBoundingClientRect() ?? root
  const host = props.inline ? toolbarRoot.value?.closest('.preview-panel')?.getBoundingClientRect() : null
  const limits = host ?? { left: 0, top: 0, right: window.innerWidth, bottom: window.innerHeight, width: window.innerWidth, height: window.innerHeight }
  panel.style.maxWidth = `${Math.max(0, limits.width - 2 * inset)}px`
  const w = panel.offsetWidth
  const right = limits.right - toolbar.right - gap - inset
  const left = toolbar.left - limits.left - gap - inset
  const bottom = limits.bottom - toolbar.bottom - gap - inset
  const top = toolbar.top - limits.top - gap - inset
  const side = vertical.value && Math.max(right, left) >= w
  // Prefer free space around the entire strip. In short viewports the body
  // scrolls instead of covering the controls; only overlap if neither side
  // can accommodate even the panel header and footer.
  const freeHeight = side ? limits.height - 2 * inset : Math.max(top, bottom)
  panel.style.maxHeight = `${Math.min(560, freeHeight >= 160 ? freeHeight : limits.height - 2 * inset)}px`
  const h = panel.offsetHeight
  let x = anchor.right - w
  let y = bottom >= h || bottom >= top ? toolbar.bottom + gap : toolbar.top - h - gap
  if (side) {
    x = right >= left ? toolbar.right + gap : toolbar.left - w - gap
    y = anchor.top
  }
  x = Math.max(limits.left + inset, Math.min(limits.right - w - inset, x))
  y = Math.max(limits.top + inset, Math.min(limits.bottom - h - inset, y))
  panel.style.left = `${x - root.left}px`
  panel.style.top = `${y - root.top}px`
}
watch(morePanel, (panel) => {
  menuObserver?.disconnect()
  if (!panel) { return }
  positionMore()
  if (typeof ResizeObserver !== 'undefined') {
    menuObserver = new ResizeObserver(positionMore)
    menuObserver.observe(panel)
  }
}, { flush: 'post' })
onMounted(() => {
  window.addEventListener('resize', positionMore)
  document.addEventListener('mrr-toolbar-position', positionMore)
})
onBeforeUnmount(() => {
  menuObserver?.disconnect()
  window.removeEventListener('resize', positionMore)
  document.removeEventListener('mrr-toolbar-position', positionMore)
})
function escapeMore(event: KeyboardEvent) {
  if (moreOpen.value) {
    event.stopPropagation()
    event.preventDefault()
    closeWithFocus()
  }
}
function outsideMore(event: PointerEvent) {
  if (!moreOpen.value || !(event.target instanceof Element)) { return }
  // The classification dropdown is teleported to body; allow its interactions.
  if (moreButton.value?.contains(event.target) || morePanel.value?.contains(event.target) || event.target.closest('.preview-type-popper, .el-dialog, .el-overlay, .el-message-box')) { return }
  closeMore()
}
onMounted(() => document.addEventListener('pointerdown', outsideMore, true))
onBeforeUnmount(() => document.removeEventListener('pointerdown', outsideMore, true))
function closeMore() {
  moreOpen.value = false
  customizing.value = false
}
function openCustomize() { customizing.value = true }
function applyCustomize(items: ToolbarItemId[]) {
  configured.value = normalizeToolbarItems(items)
  writeReaderPreferences({ items: configured.value })
  closeMore()
  void nextTick(() => moreButton.value?.focus())
}
function openSettings() {
  closeMore()
  moreButton.value?.focus()
  openReadingSettings()
}
function command(id: ToolCommand, event: MouseEvent, fromMenu = false) {
  const focusAdjustments = id === 'enhance' && !props.adjustmentsOpen && event.detail === 0
  if (fromMenu) {
    closeMore()
    if (!focusAdjustments) { void nextTick(() => moreButton.value?.focus()) }
  }
  emit('command', id)
  if (focusAdjustments) {
    // 键盘打开时，菜单收起后的焦点直接交给本阅读区的亮度滑块。
    void nextTick(() => toolbarRoot.value?.closest('.mrr-reader-tools-host')
      ?.querySelector<HTMLInputElement>('.reader-adjustments input[type="range"]')
      ?.focus({ preventScroll: true }))
  }
  else if (!fromMenu) { restoreReaderFocusAfterPointer(event) }
}
function closeWithFocus() {
  closeMore()
  void nextTick(() => moreButton.value?.focus())
}
watch(moreOpen, (open) => {
  if (open) { emit('openMore') }
  else { customizing.value = false }
})
watch(() => props.activeIndex, () => { closeMore(); finishSeek() })
watch(() => props.direction, closeMore)
watch(() => props.collapsed, (value) => { if (value) { closeMore() } })
</script>

<template>
  <div ref="toolbarRoot" class="preview-toolbar preview-toolbar--inline reader-unified-tools" :class="{ 'reader-unified-tools--vertical': vertical }" @wheel.stop>
    <div class="reader-page-navigation" :style="{ '--reader-page-width': `${pageWidth}px` }" aria-label="影像翻页">
      <button type="button" class="viewer-action" :disabled="props.activeIndex === 0" title="上一张影像 (←)" aria-label="上一张影像" @keydown.space.stop @keydown.enter.stop @click="turn(-1, $event)">
        <component :is="vertical ? ChevronUp : ChevronLeft" :size="20" />
      </button>
      <span class="viewer-progress">
        <input v-if="editingPage" ref="pageField" v-model="pageInput" class="viewer-page-input" inputmode="numeric" aria-label="跳转页码" @input="pageField?.setCustomValidity('')" @keydown.enter.stop.prevent="finishSeek(true, true)" @keydown.esc.stop.prevent="finishSeek(false, true)" @keydown.stop @blur="finishSeek()">
        <button v-else ref="pageButton" type="button" class="viewer-page-button" title="跳转页码" @click="startSeek" @keydown="stepPage" @keydown.space.stop @keydown.enter.stop>
          <span>{{ props.activeIndex + 1 }}</span><span class="reader-page-separator"> / </span><span>{{ props.total }}</span>
        </button>
      </span>
      <button type="button" class="viewer-action" :disabled="props.activeIndex >= props.total - 1" title="下一张影像 (→)" aria-label="下一张影像" @keydown.space.stop @keydown.enter.stop @click="turn(1, $event)">
        <component :is="vertical ? ChevronDown : ChevronRight" :size="20" />
      </button>
    </div>
    <div v-if="items.pinned.length" class="reader-pinned-tools">
      <ReaderToolbarTool v-for="id in items.pinned" v-bind="toolState" :id="id" :key="id" :vertical="vertical" @command="command">
        <template #business="slotProps">
          <slot name="business" v-bind="slotProps" />
        </template>
      </ReaderToolbarTool>
    </div>
    <span v-if="props.inline && !items.scaleInMenu" class="reader-inline-scale" title="当前影像缩放比例">{{ scaleLabel }}</span>
    <button v-if="props.inline" type="button" class="viewer-action" title="全屏预览" aria-label="全屏" :disabled="!props.ready" @click="emit('fullscreen')" @keydown.space.stop @keydown.enter.stop>
      <Expand :size="18" aria-hidden="true" />
    </button>
    <button ref="moreButton" type="button" class="viewer-action reader-more-trigger" title="更多工具" aria-label="更多工具" :aria-expanded="moreOpen" @click.stop="moreOpen = !moreOpen" @keydown.space.stop @keydown.enter.stop @keydown.esc="escapeMore">
      <Ellipsis :size="20" />
      <i v-if="hiddenActiveTools" class="reader-more-indicator" aria-hidden="true" />
    </button>
    <section v-if="moreOpen" ref="morePanel" class="reader-more-panel reader-more-popper" :class="{ 'reader-more-panel--customizing': customizing }" :aria-label="customizing ? '自定义工具栏' : '更多工具'" @keydown.stop @keydown.esc.prevent="closeWithFocus" @wheel.stop>
      <template v-if="!customizing">
        <div v-if="items.overflow.length || props.inline" class="reader-menu-heading">
          影像工具
          <span v-if="items.scaleInMenu">缩放 <span title="当前影像缩放比例">{{ scaleLabel }}</span></span>
        </div>
        <ReaderToolbarTool v-for="id in items.overflow" v-bind="toolState" :id="id" :key="id" menu @command="(id, event) => command(id, event, true)">
          <template #business="slotProps">
            <slot name="business" v-bind="slotProps" />
          </template>
        </ReaderToolbarTool>
        <button v-if="props.inline" type="button" class="reader-menu-button" :disabled="!props.ready" @click="command('original', $event, true)">
          <ScanLine :size="16" />原始尺寸
        </button>
        <div v-if="items.overflow.length || props.inline" class="reader-menu-divider" />
        <div class="reader-menu-heading">
          工具栏与设置
        </div>
        <button type="button" class="reader-menu-button" @click="openSettings">
          <Settings :size="16" />阅读设置
        </button>
        <button type="button" class="reader-menu-button" @click="openCustomize">
          <Settings2 :size="16" />自定义工具栏
        </button>
        <button type="button" class="reader-menu-button" @click="closeMore(); emit('toggleDirection')">
          <component :is="vertical ? PanelTop : PanelLeft" :size="16" />{{ vertical ? '切换横向工具栏' : '切换纵向工具栏' }}
        </button>
        <button type="button" class="reader-menu-button" role="switch" :aria-checked="autoHide" @click="closeWithFocus(); writeReaderPreferences({ autoHide: !autoHide })">
          <EyeOff :size="16" /><span>自动隐藏工具栏</span><Check v-if="autoHide" class="reader-menu-check" :size="15" />
        </button>
        <button type="button" class="reader-menu-button" @click="closeMore(); emit('toggleCollapsed')">
          <Minus :size="16" />收起工具栏
        </button>
        <button type="button" class="reader-menu-button" @click="closeMore(); emit('resetPosition')">
          <RotateCcw :size="16" />恢复工具栏默认位置
        </button>
        <div v-if="!props.inline" class="reader-menu-divider" />
        <div v-if="!props.inline" class="reader-menu-heading">
          全屏默认阅读方式
        </div>
        <button v-if="!props.inline" type="button" class="reader-menu-button" :aria-pressed="!props.autoLong" @click="props.autoLong && emit('toggleAutoLong'); closeWithFocus()">
          <ScanLine :size="16" /><span>整图预览</span><Check v-if="!props.autoLong" class="reader-menu-check" :size="15" />
        </button>
        <button v-if="!props.inline" type="button" class="reader-menu-button" :aria-pressed="props.autoLong" @click="!props.autoLong && emit('toggleAutoLong'); closeWithFocus()">
          <ListFilter :size="16" /><span>自动长图阅读</span><Check v-if="props.autoLong" class="reader-menu-check" :size="15" />
        </button>
      </template>
      <template v-else>
        <ReaderToolbarEditor :items="configured" @apply="applyCustomize" @cancel="customizing = false" />
      </template>
    </section>
  </div>
</template>

<style scoped>
.reader-unified-tools,
.reader-page-navigation,
.reader-pinned-tools {
  display: flex;
  flex: none;
  gap: 4px;
  align-items: center;
}

.reader-page-navigation {
  gap: 2px;
}

.reader-unified-tools--vertical,
.reader-unified-tools--vertical .reader-page-navigation,
.reader-unified-tools--vertical .reader-pinned-tools {
  flex-direction: column;
  width: 32px;
}

.viewer-progress {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: var(--reader-page-width, 44px);
  height: 32px;
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  white-space: nowrap;
}

.viewer-page-button,
.viewer-page-input {
  box-sizing: border-box;
  width: 100%;
  height: 32px;
  padding: 0;
  font: inherit;
  color: inherit;
  text-align: center;
  background: transparent;
  border: 0;
}

.viewer-page-button {
  cursor: pointer;
}

.viewer-page-button:hover {
  background: var(--mrr-control-bg-hover);
}

.viewer-page-input:focus {
  outline: 1px solid var(--mrr-ring);
  outline-offset: -1px;
  border-color: var(--mrr-primary);
}

.viewer-page-input {
  background: var(--surface);
  border: 1px solid var(--divider);
}

.reader-unified-tools--vertical .viewer-progress {
  width: 32px;
  height: 44px;
  font-size: 10px;
}

.reader-unified-tools--vertical .viewer-page-button {
  display: flex;
  flex-direction: column;
  gap: 2px;
  align-items: center;
  justify-content: center;
  height: 44px;
}

.reader-unified-tools--vertical .reader-page-separator {
  width: 20px;
  height: 1px;
  overflow: hidden;
  color: transparent;
  background: var(--divider);
}

.reader-inline-scale {
  position: relative;
  flex: none;
  width: 44px;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  text-align: center;
}

.reader-inline-scale::before {
  position: absolute;
  top: 50%;
  left: -2px;
  width: 1px;
  height: var(--mrr-space-4);
  content: "";
  background: var(--mrr-border-strong);
  transform: translateY(-50%);
}

.reader-unified-tools--vertical .reader-inline-scale {
  width: 32px;
  font-size: 10px;
}

.reader-unified-tools--vertical .reader-inline-scale::before {
  top: -2px;
  left: 50%;
  width: var(--mrr-space-4);
  height: 1px;
  transform: translateX(-50%);
}

.reader-more-trigger {
  position: relative;
}

.reader-more-trigger[aria-expanded="true"] {
  color: var(--mrr-primary);
  background: var(--mrr-control-bg-hover);
}

.reader-more-indicator {
  position: absolute;
  top: 3px;
  right: 3px;
  width: 5px;
  height: 5px;
  background: var(--mrr-primary);
  border-radius: 50%;
}

.reader-more-panel {
  position: absolute;
  z-index: 4;
  box-sizing: border-box;
  display: grid;
  gap: 2px;
  width: 224px;
  max-height: min(560px, calc(100vh - 24px));
  overflow-y: auto;
  overscroll-behavior: contain;
  font-size: var(--mrr-font-size-sm);
  font-weight: 400;
  line-height: 1.45;
}

.reader-more-panel--customizing {
  display: flex;
  flex-direction: column;
  gap: 0;
  width: 320px;
  overflow: hidden;
}

.reader-menu-divider {
  height: 1px;
  margin-block: 4px;
  background: var(--divider);
}

.reader-menu-button {
  display: flex;
  gap: 8px;
  align-items: center;
  min-height: 32px;
  padding: 4px 8px;
  font: inherit;
  color: var(--text-primary);
  text-align: left;
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.reader-menu-heading {
  display: flex;
  justify-content: space-between;
  padding: 3px 8px;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.reader-menu-check {
  flex: none;
  margin-left: auto;
  color: var(--mrr-primary);
}

.reader-menu-button:not(:disabled):hover {
  background: var(--mrr-control-bg-hover);
}

.reader-menu-button:disabled {
  cursor: default;
  opacity: 0.45;
}
</style>
