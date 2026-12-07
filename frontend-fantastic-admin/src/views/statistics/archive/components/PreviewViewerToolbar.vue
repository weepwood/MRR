<script setup lang="ts">
import type { ToolbarDirection } from '../utils/floating-toolbar'
import type { ToolbarItemId } from '../utils/toolbar-registry'
import type { ToolCommand } from './ReaderToolbarTool.vue'
import { Check, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, Ellipsis, GripVertical, ListFilter, Minus, PanelLeft, PanelTop, RotateCcw, ScanLine, Settings2 } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'
import { normalizeToolbarItems, reorderToolbarItems, splitToolbarItems, TOOLBAR_ITEMS, TOOLBAR_PRESETS } from '../utils/toolbar-registry'
import ReaderToolbarTool from './ReaderToolbarTool.vue'

const props = defineProps<{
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
const emit = defineEmits<{ seek: [index: number], command: [command: ToolCommand], resetPosition: [], toggleDirection: [], toggleCollapsed: [], toggleAutoLong: [], openMore: [] }>()
const ITEMS_KEY = 'MRR-ADMIN:archive-viewer-toolbar-items'
const configured = ref<ToolbarItemId[]>(normalizeToolbarItems(null))
try { configured.value = normalizeToolbarItems(JSON.parse(localStorage.getItem(ITEMS_KEY) || 'null')) }
catch { /* invalid preferences fall back to default */ }
const windowSize = ref({ width: window.innerWidth, height: window.innerHeight })
const vertical = computed(() => props.direction === 'vertical')
const pageWidth = computed(() => Math.max(44, 16 + String(Math.max(1, props.total)).length * 16))
const available = computed(() => vertical.value
  ? windowSize.value.height - (windowSize.value.width <= 720 ? 16 : 32) - 196
  : windowSize.value.width - (windowSize.value.width <= 720 ? 16 : 32) - (pageWidth.value + 136))
const items = computed(() => splitToolbarItems(configured.value, props.direction, available.value))
const hiddenActiveTools = computed(() =>
  (props.magnifier && items.value.overflow.includes('magnifier'))
  || (props.enhanced && items.value.overflow.includes('enhance')),
)
const toolState = computed(() => ({
  longMode: props.longMode,
  isLong: props.isLong,
  original: props.original,
  magnifier: props.magnifier,
  enhanced: props.enhanced,
  adjustmentsOpen: props.adjustmentsOpen,
}))
function resize() {
  windowSize.value = { width: window.innerWidth, height: window.innerHeight }
}
onMounted(() => window.addEventListener('resize', resize))
onBeforeUnmount(() => window.removeEventListener('resize', resize))

const editingPage = ref(false)
const pageInput = ref('')
const pageField = ref<HTMLInputElement | null>(null)
function startSeek() {
  pageInput.value = String(props.activeIndex + 1)
  editingPage.value = true
  void nextTick(() => { pageField.value?.focus(); pageField.value?.select() })
}
function commitSeek() {
  const page = Number(pageInput.value)
  editingPage.value = false
  if (Number.isInteger(page) && page >= 1 && page <= props.total) { emit('seek', page - 1) }
}
function turn(delta: number, event: MouseEvent) {
  const target = props.activeIndex + delta
  if (target >= 0 && target < props.total) { emit('seek', target) }
  restoreReaderFocusAfterPointer(event)
}

const moreOpen = ref(false)
const customizing = ref(false)
const draft = ref<ToolbarItemId[]>([])
const dragged = ref<ToolbarItemId | null>(null)
const moreButton = ref<HTMLButtonElement | null>(null)
const morePanel = ref<HTMLElement | null>(null)
const toolbarRoot = ref<HTMLElement | null>(null)
let menuObserver: ResizeObserver | undefined
function positionMore() {
  const anchor = moreButton.value?.getBoundingClientRect()
  const root = toolbarRoot.value?.getBoundingClientRect()
  const panel = morePanel.value
  if (!anchor || !root || !panel) { return }
  const inset = 8
  const gap = 8
  const toolbar = toolbarRoot.value?.closest('.mrr-floating-viewer-toolbar')?.getBoundingClientRect() ?? root
  const w = panel.offsetWidth
  const right = window.innerWidth - toolbar.right - gap - inset
  const left = toolbar.left - gap - inset
  const bottom = window.innerHeight - toolbar.bottom - gap - inset
  const top = toolbar.top - gap - inset
  const side = vertical.value && Math.max(right, left) >= w
  // Prefer free space around the entire strip. In short viewports the body
  // scrolls instead of covering the controls; only overlap if neither side
  // can accommodate even the panel header and footer.
  const freeHeight = side ? window.innerHeight - 2 * inset : Math.max(top, bottom)
  panel.style.maxHeight = `${Math.min(560, freeHeight >= 160 ? freeHeight : window.innerHeight - 2 * inset)}px`
  const h = panel.offsetHeight
  let x = anchor.right - w
  let y = bottom >= h || bottom >= top ? toolbar.bottom + gap : toolbar.top - h - gap
  if (side) {
    x = right >= left ? toolbar.right + gap : toolbar.left - w - gap
    y = anchor.top
  }
  x = Math.max(inset, Math.min(window.innerWidth - w - inset, x))
  y = Math.max(inset, Math.min(window.innerHeight - h - inset, y))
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
  dragged.value = null
}
function openCustomize() {
  draft.value = [...configured.value]
  customizing.value = true
}
function toggleItem(id: ToolbarItemId, checked: boolean) {
  draft.value = checked ? [...draft.value, id] : draft.value.filter(item => item !== id)
}
function moveItem(id: ToolbarItemId, delta: number) {
  const index = draft.value.indexOf(id)
  draft.value = reorderToolbarItems(draft.value, index, index + delta)
}
function dropItem(id: ToolbarItemId) {
  if (dragged.value) {
    draft.value = reorderToolbarItems(draft.value, draft.value.indexOf(dragged.value), draft.value.indexOf(id))
  }
  dragged.value = null
}
function applyCustomize() {
  configured.value = normalizeToolbarItems(draft.value)
  try { localStorage.setItem(ITEMS_KEY, JSON.stringify(configured.value)) }
  catch { /* storage unavailable */ }
  closeMore()
  void nextTick(() => moreButton.value?.focus())
}
function command(id: ToolCommand, event: MouseEvent, fromMenu = false) {
  if (fromMenu) { closeMore(); void nextTick(() => moreButton.value?.focus()) }
  emit('command', id)
  if (!fromMenu) { restoreReaderFocusAfterPointer(event) }
}
function closeWithFocus() {
  closeMore()
  void nextTick(() => moreButton.value?.focus())
}
watch(moreOpen, (open) => {
  if (open) { emit('openMore') }
  else { customizing.value = false; dragged.value = null }
})
watch(() => props.activeIndex, closeMore)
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
        <input v-if="editingPage" ref="pageField" v-model="pageInput" class="viewer-page-input" inputmode="numeric" aria-label="跳转页码" @keydown.enter.stop.prevent="commitSeek" @keydown.esc.stop="editingPage = false" @keydown.stop @blur="editingPage = false">
        <button v-else type="button" class="viewer-page-button" title="跳转页码" @click="startSeek" @keydown.space.stop @keydown.enter.stop>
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
    <button ref="moreButton" type="button" class="viewer-action reader-more-trigger" title="更多工具" aria-label="更多工具" :aria-expanded="moreOpen" @click.stop="moreOpen = !moreOpen" @keydown.space.stop @keydown.enter.stop @keydown.esc="escapeMore">
      <Ellipsis :size="20" />
      <i v-if="hiddenActiveTools" class="reader-more-indicator" aria-hidden="true" />
    </button>
    <section v-if="moreOpen" ref="morePanel" class="reader-more-panel reader-more-popper" :class="{ 'reader-more-panel--customizing': customizing }" :aria-label="customizing ? '自定义工具栏' : '更多工具'" @keydown.stop @keydown.esc.prevent="closeWithFocus" @wheel.stop>
      <template v-if="!customizing">
        <ReaderToolbarTool v-for="id in items.overflow" v-bind="toolState" :id="id" :key="id" menu @command="(id, event) => command(id, event, true)">
          <template #business="slotProps">
            <slot name="business" v-bind="slotProps" />
          </template>
        </ReaderToolbarTool>
        <div class="reader-menu-divider" />
        <button type="button" class="reader-menu-button" @click="openCustomize">
          <Settings2 :size="16" />自定义工具栏
        </button>
        <button type="button" class="reader-menu-button" @click="closeMore(); emit('toggleDirection')">
          <component :is="vertical ? PanelTop : PanelLeft" :size="16" />{{ vertical ? '切换横向工具栏' : '切换纵向工具栏' }}
        </button>
        <button type="button" class="reader-menu-button" @click="closeMore(); emit('toggleCollapsed')">
          <Minus :size="16" />收起工具栏
        </button>
        <button type="button" class="reader-menu-button" @click="closeMore(); emit('resetPosition')">
          <RotateCcw :size="16" />恢复工具栏默认位置
        </button>
        <div class="reader-menu-divider" />
        <div class="reader-menu-heading">
          全屏默认阅读方式
        </div>
        <button type="button" class="reader-menu-button" :aria-pressed="!props.autoLong" @click="props.autoLong && emit('toggleAutoLong'); closeWithFocus()">
          <ScanLine :size="16" /><span>整图预览</span><Check v-if="!props.autoLong" class="reader-menu-check" :size="15" />
        </button>
        <button type="button" class="reader-menu-button" :aria-pressed="props.autoLong" @click="!props.autoLong && emit('toggleAutoLong'); closeWithFocus()">
          <ListFilter :size="16" /><span>自动长图阅读</span><Check v-if="props.autoLong" class="reader-menu-check" :size="15" />
        </button>
      </template>
      <template v-else>
        <header class="reader-custom-header">
          <strong>自定义工具栏</strong>
          <span>选择常驻功能，拖动或使用箭头调整顺序。</span>
        </header>
        <div class="reader-custom-body">
          <div class="reader-custom-heading">
            布局预设
          </div>
          <div class="reader-preset-list">
            <button v-for="preset in TOOLBAR_PRESETS" :key="preset.name" type="button" :aria-pressed="draft.join(',') === preset.items.join(',')" @click="draft = [...preset.items]">
              {{ preset.name }}
            </button>
          </div>
          <div class="reader-custom-heading">
            常驻工具 <span>{{ draft.length }} 项</span>
          </div>
          <div class="reader-custom-list">
            <div v-for="(id, index) in draft" :key="id" class="reader-custom-row" :data-custom-id="id" draggable="true" @dragstart="dragged = id; $event.dataTransfer?.setData('text/plain', id)" @dragend="dragged = null" @dragover.prevent @drop.prevent="dropItem(id)">
              <GripVertical :size="14" class="reader-custom-grip" aria-hidden="true" />
              <el-checkbox :model-value="true" @change="toggleItem(id, false)">
                {{ TOOLBAR_ITEMS.find(item => item.id === id)?.label }}
              </el-checkbox>
              <div class="reader-custom-order">
                <button type="button" :disabled="index === 0" :aria-label="`上移${TOOLBAR_ITEMS.find(item => item.id === id)?.label}`" @click="moveItem(id, -1)">
                  <ChevronUp :size="15" />
                </button>
                <button type="button" :disabled="index === draft.length - 1" :aria-label="`下移${TOOLBAR_ITEMS.find(item => item.id === id)?.label}`" @click="moveItem(id, 1)">
                  <ChevronDown :size="15" />
                </button>
              </div>
            </div>
            <div v-if="!draft.length" class="reader-custom-empty">
              从下方添加工具
            </div>
          </div>
          <div class="reader-custom-heading">
            更多菜单 <span>{{ TOOLBAR_ITEMS.length - draft.length }} 项</span>
          </div>
          <div class="reader-custom-list">
            <div v-for="item in TOOLBAR_ITEMS.filter(item => !draft.includes(item.id))" :key="item.id" class="reader-custom-row reader-custom-unpinned">
              <span class="reader-custom-grip-spacer" aria-hidden="true" />
              <el-checkbox :model-value="false" @change="toggleItem(item.id, true)">
                {{ item.label }}
              </el-checkbox>
            </div>
            <div v-if="draft.length === TOOLBAR_ITEMS.length" class="reader-custom-empty">
              全部工具已加入常驻栏
            </div>
          </div>
        </div>
        <footer class="reader-custom-footer">
          <el-button size="small" @click="customizing = false">
            取消
          </el-button>
          <el-button type="primary" size="small" @click="applyCustomize">
            应用布局
          </el-button>
        </footer>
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

.reader-more-trigger {
  position: relative;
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
  padding: 3px 8px;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.reader-menu-check {
  flex: none;
  margin-left: auto;
  color: var(--mrr-primary);
}

.reader-menu-button:hover,
.reader-custom-row button:hover,
.reader-preset-list button:hover {
  background: var(--mrr-control-bg-hover);
}

.reader-custom-header {
  display: grid;
  flex: none;
  gap: 4px;
  padding: 4px 8px 8px;
}

.reader-custom-header strong {
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
}

.reader-custom-header span {
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.reader-custom-body {
  min-height: 0;
  padding-inline: 4px;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.reader-custom-heading {
  display: flex;
  justify-content: space-between;
  padding: 8px 4px 4px;
  font-size: var(--mrr-font-size-xs);
  font-weight: 500;
  color: var(--text-secondary);
}

.reader-custom-heading span {
  font-variant-numeric: tabular-nums;
}

.reader-preset-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px;
}

.reader-preset-list button {
  min-height: 30px;
  padding: 4px;
  color: var(--text-primary);
  cursor: pointer;
  background: var(--surface);
  border: 1px solid var(--divider);
  border-radius: var(--mrr-control-radius);
}

.reader-preset-list button[aria-pressed="true"] {
  color: var(--mrr-primary);
  background: var(--mrr-control-bg-hover);
  border-color: var(--mrr-primary);
}

.reader-custom-list {
  display: grid;
  gap: 2px;
}

.reader-custom-row {
  display: flex;
  gap: 6px;
  align-items: center;
  min-height: 32px;
  padding: 0 4px;
  border-radius: var(--mrr-control-radius);
}

.reader-custom-row:hover {
  background: var(--mrr-control-bg-hover);
}

.reader-custom-row :deep(.el-checkbox) {
  flex: 1;
  min-width: 0;
  height: 32px;
  margin: 0;
}

.reader-custom-row :deep(.el-checkbox__label) {
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: var(--mrr-font-size-sm);
  white-space: nowrap;
}

.reader-custom-order {
  display: flex;
  flex: none;
  gap: 2px;
}

.reader-custom-row button {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  padding: 0;
  color: var(--text-secondary);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.reader-custom-row button:disabled {
  cursor: default;
  opacity: 0.3;
}

.reader-custom-grip,
.reader-custom-grip-spacer {
  flex: none;
  width: 14px;
  color: var(--text-secondary);
}

.reader-custom-grip {
  cursor: grab;
}

.reader-custom-empty {
  padding: 6px 4px;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.reader-custom-footer {
  display: flex;
  flex: none;
  gap: 8px;
  justify-content: flex-end;
  padding: 8px 4px 2px;
  margin-top: 8px;
  border-top: 1px solid var(--divider);
}
</style>
