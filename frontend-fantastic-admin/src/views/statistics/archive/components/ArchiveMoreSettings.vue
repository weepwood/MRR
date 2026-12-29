<script setup lang="ts">
import type {
  ArchiveFitMode,
  ArchiveLayoutMode,
  ArchiveLocalPreferences,
  ArchiveScrollbarMode,
  ArchiveTypeDisplayMode,
  ArchiveWallArrangement,
  ArchiveWallDensity,
} from '../composables/useArchiveLocalPreferences'
import type { ViewMode } from '../types'
import type { ToolbarDirection } from '../utils/floating-toolbar'
import type { ReadingSettingsTab, ToolbarAppearance } from '../utils/reader-settings'
import type { ToolbarItemId } from '../utils/toolbar-registry'
import type { ArchivePreviewMode, SettingsSource } from '@/utils/system-settings'
import { Bell, ChevronLeft, ChevronRight, Image, LayoutPanelLeft, PanelTop, Printer } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrIllustration from '@/components/MrrIllustration/index.vue'
import { Z_INDEX } from '@/constants/z-index'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { canUseReaderTool } from '../utils/reader-access'
import { DEFAULT_TOOLBAR_APPEARANCE, normalizeToolbarAppearance, readingSettingsOpen, readReaderPreferences, useReaderBehavior, writeReaderPreferences } from '../utils/reader-settings'
import { normalizeToolbarItems } from '../utils/toolbar-registry'
import ReaderToolbarEditor from './ReaderToolbarEditor.vue'

const props = defineProps<{
  local: ArchiveLocalPreferences
  readingSource?: SettingsSource
  overriddenFields?: string
  viewMode: ViewMode
  previewMode: ArchivePreviewMode
  typeDisplayMode: ArchiveTypeDisplayMode
  thumbnailSize: number
  fitMode: ArchiveFitMode
  previewScale: number
  scrollbarMode: ArchiveScrollbarMode
  departmentColorsEnabled: boolean
  layoutMode: ArchiveLayoutMode
  wallCardWidth: number
  wallArrangement: ArchiveWallArrangement
  wallDensity: ArchiveWallDensity
  wallShowMeta: boolean
  showTypeCode: boolean
  notifySelected: boolean
  notifyDeselected: boolean
  selectionEnabled: boolean
}>()

const emit = defineEmits<{
  'localChange': [patch: ArchiveLocalPreferences]
  'followDefaults': []
  'update:viewMode': [mode: ViewMode]
  'update:previewMode': [mode: ArchivePreviewMode]
  'update:typeDisplayMode': [mode: ArchiveTypeDisplayMode]
  'update:thumbnailSize': [size: number]
  'update:fitMode': [mode: ArchiveFitMode]
  'update:previewScale': [scale: number]
  'update:scrollbarMode': [mode: ArchiveScrollbarMode]
  'update:departmentColorsEnabled': [enabled: boolean]
  'update:layoutMode': [mode: ArchiveLayoutMode]
  'update:wallCardWidth': [size: number]
  'update:wallArrangement': [arrangement: ArchiveWallArrangement]
  'update:wallDensity': [density: ArchiveWallDensity]
  'update:wallShowMeta': [enabled: boolean]
  'update:showTypeCode': [enabled: boolean]
  'update:notifySelected': [enabled: boolean]
  'update:notifyDeselected': [enabled: boolean]
  'reset': []
  'resetCategory': [tab: ReadingSettingsTab]
}>()

function updateThumbnailSize(value: number | number[]) {
  emit('update:thumbnailSize', Array.isArray(value) ? value[0] ?? props.thumbnailSize : value)
}

function updateWallCardWidth(value: number | number[]) {
  emit('update:wallCardWidth', Array.isArray(value) ? value[0] ?? props.wallCardWidth : value)
}

function updateDepartmentColorsEnabled(value: unknown) {
  emit('update:departmentColorsEnabled', value === true)
}

function updateWallShowMeta(value: unknown) {
  emit('update:wallShowMeta', value === true)
}

type Detail = 'toolbar' | 'shortcuts'
const detail = ref<Detail | null>(null)
const { autoHide, autoLong, hideOverride, longOverride, follow } = useReaderBehavior()
const readerPrefs = ref(readReaderPreferences())
const content = ref<HTMLElement | null>(null)
const backButton = ref<HTMLButtonElement | null>(null)
const toolbarEntry = ref<HTMLButtonElement | null>(null)
const toolbarEditor = ref<InstanceType<typeof ReaderToolbarEditor> | null>(null)
const shortcutEntry = ref<HTMLButtonElement | null>(null)
let overviewScroll = 0
function openDetail(page: Detail) {
  overviewScroll = content.value?.scrollTop ?? 0
  detail.value = page
  void nextTick(() => {
    if (content.value) { content.value.scrollTop = 0 }
    backButton.value?.focus({ preventScroll: true })
  })
}
function backToOverview() {
  const entry = detail.value === 'toolbar' ? toolbarEntry : shortcutEntry
  detail.value = null
  void nextTick(() => {
    entry.value?.focus({ preventScroll: true })
    if (content.value) { content.value.scrollTop = overviewScroll }
  })
}
let dialog: HTMLElement | null = null
function isolateReaderKeys(event: KeyboardEvent) {
  // Element's native viewer handles arrows/Space at document level.
  // Keep Tab/Escape available to the dialog's focus trap.
  if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', ' '].includes(event.key)) { event.stopPropagation() }
}
function bindDialog() {
  dialog?.removeEventListener('keydown', isolateReaderKeys)
  dialog = content.value?.closest<HTMLElement>('.el-dialog') ?? null
  dialog?.addEventListener('keydown', isolateReaderKeys)
}
function unbindDialog() {
  dialog?.removeEventListener('keydown', isolateReaderKeys)
  dialog = null
}
watch(readingSettingsOpen, (open) => {
  if (open) {
    readerPrefs.value = readReaderPreferences()
    detail.value = null
    overviewScroll = 0
    void nextTick(() => {
      if (content.value) { content.value.scrollTop = 0 }
      bindDialog()
    })
  }
})
onBeforeUnmount(() => { readingSettingsOpen.value = false; unbindDialog() })
function updateAutoLong(value: unknown) {
  readerPrefs.value.autoLong = value === 'long'
  writeReaderPreferences({ autoLong: readerPrefs.value.autoLong })
}
function updateAutoHide(value: boolean) {
  readerPrefs.value.autoHide = value
  if (!value) { readerPrefs.value.toolbar.collapsed = false }
  writeReaderPreferences({ autoHide: value })
}
function updateDirection(value: unknown) {
  readerPrefs.value.toolbar.direction = value as ToolbarDirection
  writeReaderPreferences({ toolbar: { ...readerPrefs.value.toolbar } })
}
function updateAppearance(patch: Partial<ToolbarAppearance>) {
  readerPrefs.value.appearance = normalizeToolbarAppearance({ ...readerPrefs.value.appearance, ...patch })
  writeReaderPreferences({ appearance: readerPrefs.value.appearance })
}
function applyItems(items: ToolbarItemId[]) {
  readerPrefs.value.items = items
  writeReaderPreferences({ items })
  backToOverview()
}
function resetCategory(tab: ReadingSettingsTab) {
  if (tab === 'image') { follow('autoLong') }
  if (tab === 'toolbar') {
    follow('autoHide')
    readerPrefs.value.toolbar = { position: null, direction: 'horizontal', collapsed: false }
    readerPrefs.value.items = normalizeToolbarItems(null).filter(canUseReaderTool)
    readerPrefs.value.appearance = { ...DEFAULT_TOOLBAR_APPEARANCE }
    writeReaderPreferences({ toolbar: { ...readerPrefs.value.toolbar }, inlineToolbar: { position: null, direction: 'horizontal', collapsed: false }, items: readerPrefs.value.items, appearance: readerPrefs.value.appearance })
  }
  emit('resetCategory', tab)
}
function resetAll() {
  resetCategory('image')
  resetCategory('toolbar')
  emit('reset')
}

/* 与 archive.vue onKeydown 的全局快捷键保持一致，改动任一处须同步另一处。 */
const shortcuts: { keys: string[], label: string }[] = [
  { keys: ['Enter'], label: '选中当前影像（重复按下保持选中）' },
  { keys: ['Shift', 'Enter'], label: '取消选中当前影像' },
  { keys: ['Ctrl / ⌘', 'Z'], label: '阅读区域内撤销最近一次选中操作' },
  { keys: ['Space'], label: '开启或关闭全屏预览' },
  { keys: ['W'], label: '上一张' },
  { keys: ['S'], label: '下一张' },
  { keys: ['←', '→'], label: '上一张 / 下一张' },
  { keys: ['↑', '↓'], label: '上一张 / 下一张（单页与平铺）' },
  { keys: ['Home'], label: '跳到第一张' },
  { keys: ['End'], label: '跳到最后一张' },
  { keys: ['Esc'], label: '退出全屏预览' },
]

const mouseGestures: { keys: string[], label: string }[] = [
  { keys: ['滚轮'], label: '整图翻页；放大时移动影像；特殊长图末端继续滚动翻页' },
  { keys: ['Shift', '滚轮'], label: '单页及全屏长图：以指针为中心缩放' },
  { keys: ['拖动'], label: '移动放大影像；当前缩略图定位或拖动视口' },
  { keys: ['双击'], label: '缩略图勾选 / 取消（二维导航区除外）' },
]

const followLabel = computed(() => props.selectionEnabled ? '跟随全院' : '跟随默认')
const shortcutGroups = computed(() => [
  ...(props.selectionEnabled ? [{ name: '影像选择', items: shortcuts.slice(0, 3) }] : []),
  { name: '阅读与导航', items: shortcuts.slice(3) },
  { name: '鼠标手势', items: props.selectionEnabled ? mouseGestures : mouseGestures.slice(0, 3) },
  ...(archiveAccessMode.value === 'external-ticket' ? [{ name: '外部访问', items: [{ keys: ['Alt', 'Shift', 'X'], label: '结束本次外部调阅' }] }] : []),
])
</script>

<template>
  <MrrDialog v-model="readingSettingsOpen" :title="detail === 'toolbar' ? '自定义工具栏' : detail === 'shortcuts' ? '快捷键与操作说明' : '病案阅读设置'" width="620px" class="archive-reading-settings-dialog" :z-index="Z_INDEX.actionDialog" :close-on-click-overlay="false" @opened="bindDialog" @closed="unbindDialog">
    <template #header>
      <div class="settings-window-heading">
        <button v-if="detail" ref="backButton" type="button" class="settings-back" aria-label="返回阅读设置" title="返回阅读设置" @click="backToOverview">
          <ChevronLeft :size="20" aria-hidden="true" />
        </button>
        <h2 class="mrr-overlay-title">
          {{ detail === 'toolbar' ? '自定义工具栏' : detail === 'shortcuts' ? '快捷键与操作说明' : '病案阅读设置' }}
        </h2>
      </div>
    </template>
    <section class="archive-more-settings" aria-label="本地显示设置">
      <div ref="content" class="settings-content">
        <div v-if="!detail" class="settings-overview">
          <div class="reading-source">
            <span>阅读默认值 · {{ props.readingSource === 'server' ? '全院设置' : props.readingSource === 'local' ? '暂用本机缓存' : props.readingSource === 'default' ? '内置默认' : '读取中' }}
              <template v-if="props.overriddenFields"> · 已在本机调整{{ props.overriddenFields }}</template>
            </span>
            <el-button v-if="props.overriddenFields" :disabled="!props.readingSource" link type="primary" size="small" @click="emit('followDefaults')">
              跟随默认值
            </el-button>
          </div>
          <section class="settings-category" aria-label="布局与显示">
            <header class="settings-category-header">
              <LayoutPanelLeft :size="17" aria-hidden="true" />
              <h3>布局与显示</h3>
              <el-button text size="small" aria-label="恢复布局与显示默认" @click="resetCategory('display')">
                恢复默认
              </el-button>
            </header>
            <div class="settings-group">
              <div class="settings-row settings-row--stacked">
                <span>工作区布局
                  <el-button v-if="props.local.archiveLayoutMode" link type="primary" size="small" :aria-label="`布局${followLabel}`" @click="emit('localChange', { archiveLayoutMode: undefined })">{{ followLabel }}</el-button>
                </span>
                <el-radio-group class="settings-layout-cards" :model-value="props.layoutMode" aria-label="工作区布局" @update:model-value="emit('update:layoutMode', $event as ArchiveLayoutMode)">
                  <el-radio v-for="option in [{ value: 'standard', label: '标准浏览', description: '分类、缩略图与单页阅读' }, { value: 'wall', label: '全景平铺', description: '集中浏览多张影像' }] as const" :key="option.value" :value="option.value" class="settings-layout-card">
                    <MrrIllustration :variant="option.value" />
                    <span class="settings-layout-copy">
                      <strong>{{ option.label }}</strong>
                      <small aria-hidden="true">{{ option.description }}</small>
                    </span>
                  </el-radio>
                </el-radio-group>
              </div>

              <template v-if="props.layoutMode === 'standard'">
                <div class="settings-row">
                  <span>缩略图展示</span>
                  <el-radio-group class="reader-settings-radio" :model-value="props.viewMode" aria-label="缩略图展示" @update:model-value="emit('update:viewMode', $event as ViewMode)">
                    <el-radio value="thumb">
                      缩略图
                    </el-radio>
                    <el-radio value="list">
                      列表
                    </el-radio>
                  </el-radio-group>
                </div>

                <div class="settings-slider-row">
                  <span>缩略图宽度</span>
                  <div class="mrr-settings-slider-control">
                    <el-slider
                      :model-value="props.thumbnailSize"
                      :min="160"
                      :max="480"
                      :step="10"
                      :show-tooltip="false"
                      aria-label="缩略图宽度"
                      @update:model-value="updateThumbnailSize($event)"
                    />
                    <span class="settings-value">{{ props.thumbnailSize }} px</span>
                  </div>
                </div>
              </template>

              <template v-else>
                <div class="settings-row settings-row--wide-choice">
                  <span>排列方式</span>
                  <el-radio-group class="reader-settings-radio" :model-value="props.wallArrangement" aria-label="排列方式" @update:model-value="emit('update:wallArrangement', $event as ArchiveWallArrangement)">
                    <el-radio value="uniform">
                      整齐排列
                    </el-radio>
                    <el-radio value="adaptive">
                      自适应排列
                    </el-radio>
                  </el-radio-group>
                </div>
                <div class="settings-row">
                  <span>平铺密度</span>
                  <el-select
                    class="mrr-single-select reader-settings-select" size="small" popper-class="reader-settings-select-popper" :model-value="props.wallDensity" aria-label="平铺密度"
                    :options="[
                      { label: '紧凑', value: 'compact' },
                      { label: '舒适', value: 'comfortable' },
                      { label: '宽松', value: 'spacious' },
                    ]"
                    @update:model-value="emit('update:wallDensity', $event as ArchiveWallDensity)"
                  />
                </div>

                <div class="settings-slider-row">
                  <span>图片宽度</span>
                  <div class="mrr-settings-slider-control">
                    <el-slider
                      :model-value="props.wallCardWidth"
                      :min="160"
                      :max="420"
                      :step="10"
                      :show-tooltip="false"
                      aria-label="平铺图片宽度"
                      @update:model-value="updateWallCardWidth($event)"
                    />
                    <span class="settings-value">{{ props.wallCardWidth }} px</span>
                  </div>
                </div>

                <div class="settings-row">
                  <span>图片信息</span>
                  <el-switch
                    :model-value="props.wallShowMeta"
                    aria-label="显示平铺图片页码和分类"
                    @update:model-value="updateWallShowMeta($event)"
                  />
                </div>
              </template>

              <div class="settings-row">
                <span>分类展示</span>
                <el-radio-group class="reader-settings-radio" :model-value="props.typeDisplayMode" aria-label="分类展示" @update:model-value="emit('update:typeDisplayMode', $event as ArchiveTypeDisplayMode)">
                  <el-radio value="double-column">
                    双栏
                  </el-radio>
                  <el-radio value="single-column">
                    单栏
                  </el-radio>
                </el-radio-group>
              </div>

              <div class="settings-row">
                <span>显示分类编号</span>
                <el-switch
                  :model-value="props.showTypeCode"
                  aria-label="显示分类编号"
                  @update:model-value="emit('update:showTypeCode', $event === true)"
                />
              </div>

              <div class="settings-row">
                <span>科室颜色</span>
                <el-switch
                  :model-value="props.departmentColorsEnabled"
                  aria-label="按科室显示病案背景色"
                  @update:model-value="updateDepartmentColorsEnabled($event)"
                />
              </div>

              <div class="settings-row">
                <span>阅读区滚动条</span>
                <el-select
                  class="mrr-single-select reader-settings-select" size="small" popper-class="reader-settings-select-popper" :model-value="props.scrollbarMode" aria-label="滚动条"
                  :options="[
                    { label: '隐藏', value: 'hidden' },
                    { label: '半隐藏', value: 'semi-hidden' },
                    { label: '始终显示', value: 'visible' },
                  ]"
                  @update:model-value="emit('update:scrollbarMode', $event as ArchiveScrollbarMode)"
                />
              </div>
              <p class="settings-note settings-context-note">
                {{ props.scrollbarMode === 'hidden' ? '隐藏滑块，仍可正常滚动。' : props.scrollbarMode === 'semi-hidden' ? '悬停或键盘聚焦时显示滑块。' : '始终显示滑块。' }} 切换方式不改变阅读区尺寸。
              </p>
            </div>
          </section>
          <section class="settings-category" aria-label="影像阅读">
            <header class="settings-category-header">
              <Image :size="17" aria-hidden="true" />
              <h3>影像阅读</h3>
              <el-button text size="small" aria-label="恢复影像阅读默认" @click="resetCategory('image')">
                恢复默认
              </el-button>
            </header>
            <div class="settings-group">
              <template v-if="props.layoutMode === 'standard'">
                <div class="settings-row">
                  <span>预览方式</span>
                  <el-radio-group class="reader-settings-radio" :model-value="props.previewMode" aria-label="预览方式" @update:model-value="emit('update:previewMode', $event as ArchivePreviewMode)">
                    <el-radio value="single">
                      单页
                    </el-radio>
                    <el-radio value="scroll">
                      滚动
                    </el-radio>
                  </el-radio-group>
                </div>

                <!-- 单页适应窗口时保留原有存储值，只调整显示文案 -->
                <div v-if="props.previewMode === 'single'" class="settings-row">
                  <span>单页小图缩放</span>
                  <el-radio-group class="reader-settings-radio" :model-value="props.fitMode" aria-label="单页小图缩放" @update:model-value="emit('update:fitMode', $event as ArchiveFitMode)">
                    <el-radio value="height">
                      不放大小图
                    </el-radio>
                    <el-radio value="width">
                      允许放大
                    </el-radio>
                  </el-radio-group>
                </div>

                <div v-if="props.previewMode === 'scroll'" class="settings-slider-row">
                  <span>缩放大小</span>
                  <div class="mrr-settings-slider-control">
                    <el-slider
                      :model-value="props.previewScale"
                      :min="50"
                      :max="150"
                      :step="5"
                      :show-tooltip="false"
                      aria-label="滚动预览缩放大小"
                      @update:model-value="emit('update:previewScale', Array.isArray($event) ? $event[0] ?? props.previewScale : $event)"
                    />
                    <span class="settings-value">{{ props.previewScale }}%</span>
                  </div>
                </div>
              </template>
              <p v-else class="settings-note">
                单页及连续滚动设置适用于标准浏览布局。
              </p>
              <div class="settings-row settings-row--wide-choice">
                <span>默认全屏阅读方式
                  <el-button v-if="longOverride !== undefined" link type="primary" size="small" :aria-label="`全屏阅读${followLabel}`" @click="follow('autoLong')">{{ followLabel }}</el-button>
                </span>
                <el-radio-group class="reader-settings-radio" :model-value="autoLong ? 'long' : 'whole'" aria-label="默认全屏阅读方式" @update:model-value="updateAutoLong">
                  <el-radio value="whole">
                    整图预览
                  </el-radio>
                  <el-radio value="long">
                    自动长图阅读
                  </el-radio>
                </el-radio-group>
              </div>
              <p class="settings-note settings-context-note">
                {{ autoLong ? '特殊比例影像自动进入长图滚动阅读。' : '优先显示完整影像，可按需切换长图阅读。' }}
              </p>
            </div>
          </section>
          <section class="settings-category" aria-label="工具栏">
            <header class="settings-category-header">
              <PanelTop :size="17" aria-hidden="true" />
              <h3>工具栏</h3>
              <el-button text size="small" aria-label="恢复工具栏默认" @click="resetCategory('toolbar')">
                恢复默认
              </el-button>
            </header>
            <div class="settings-group settings-group--navigation">
              <div class="settings-row">
                <span>自动隐藏工具栏
                  <el-button v-if="hideOverride !== undefined" link type="primary" size="small" :aria-label="`工具栏自动隐藏${followLabel}`" @click="follow('autoHide')">{{ followLabel }}</el-button>
                </span>
                <el-switch :model-value="autoHide" aria-label="自动隐藏工具栏" @update:model-value="updateAutoHide($event === true)" />
              </div>
              <div class="settings-row">
                <span>排列方向</span>
                <el-radio-group class="reader-settings-radio" :model-value="readerPrefs.toolbar.direction" aria-label="工具栏排列方向" @update:model-value="updateDirection">
                  <el-radio value="horizontal">
                    横向
                  </el-radio>
                  <el-radio value="vertical">
                    纵向
                  </el-radio>
                </el-radio-group>
              </div>
              <div class="settings-row">
                <span>毛玻璃效果</span>
                <el-switch :model-value="readerPrefs.appearance.glass" aria-label="工具栏毛玻璃效果" @update:model-value="updateAppearance({ glass: $event === true })" />
              </div>
              <div class="settings-slider-row settings-appearance-row">
                <span>背景不透明度</span>
                <div class="mrr-settings-slider-control">
                  <el-slider :model-value="readerPrefs.appearance.opacity" :min="70" :max="100" :step="1" :disabled="!readerPrefs.appearance.glass" :show-tooltip="false" aria-label="工具栏背景不透明度" @update:model-value="updateAppearance({ opacity: Number($event) })" />
                  <span class="settings-value">{{ readerPrefs.appearance.opacity }}%</span>
                </div>
              </div>
              <div class="settings-slider-row settings-appearance-row">
                <span>模糊强度</span>
                <div class="mrr-settings-slider-control">
                  <el-slider :model-value="readerPrefs.appearance.blur" :min="0" :max="24" :step="1" :disabled="!readerPrefs.appearance.glass" :show-tooltip="false" aria-label="工具栏模糊强度" @update:model-value="updateAppearance({ blur: Number($event) })" />
                  <span class="settings-value">{{ readerPrefs.appearance.blur }} px</span>
                </div>
              </div>
              <button ref="toolbarEntry" type="button" class="settings-detail-entry" @click="openDetail('toolbar')">
                <span class="settings-entry-label">自定义工具栏</span>
                <span class="settings-entry-meta">{{ readerPrefs.items.length }} 项常驻<ChevronRight :size="16" class="settings-entry-chevron" aria-hidden="true" /></span>
              </button>
            </div>
          </section>
          <section v-if="props.selectionEnabled" class="settings-category" aria-label="查询与输出">
            <header class="settings-category-header">
              <Printer :size="17" aria-hidden="true" />
              <h3>查询与输出</h3>
              <el-button text size="small" aria-label="恢复查询与输出默认" @click="resetCategory('workflow')">
                恢复默认
              </el-button>
            </header>
            <div class="settings-group">
              <div class="settings-row">
                <span>初始打印排版</span>
                <el-select class="mrr-single-select reader-settings-select" size="small" popper-class="reader-settings-select-popper" :model-value="props.local.archivePrintLayout ?? 'follow'" aria-label="初始打印排版" @update:model-value="emit('localChange', { archivePrintLayout: $event === 'follow' ? undefined : $event })">
                  <el-option label="跟随全院" value="follow" />
                  <el-option label="本机 A4 单图" value="single" />
                  <el-option label="本机 A4 双图" value="double" />
                  <el-option label="本机 A4 四图" value="four" />
                </el-select>
              </div>
              <p class="settings-note settings-context-note">
                本机排版使用内置参数。已保存的打印预设可在预览中手动应用。
              </p>
              <div class="settings-row">
                <span>空白页默认折叠最近查询</span>
                <el-switch :model-value="!!props.local.archiveRecentCollapsed" aria-label="空白页默认折叠最近查询" @update:model-value="emit('localChange', { archiveRecentCollapsed: $event === true })" />
              </div>
              <div class="settings-row">
                <span>空白页初始焦点</span>
                <el-select class="mrr-single-select reader-settings-select" size="small" popper-class="reader-settings-select-popper" :model-value="props.local.archiveSearchFocus ?? 'none'" aria-label="空白页初始焦点" @update:model-value="emit('localChange', { archiveSearchFocus: $event === 'none' ? undefined : $event })">
                  <el-option label="不自动聚焦" value="none" />
                  <el-option label="病案号" value="bah" />
                  <el-option label="上架号" value="sjh" />
                  <el-option label="身份证号" value="idCard" />
                </el-select>
              </div>
              <div class="settings-row">
                <span>紧凑导出提示</span>
                <el-switch :model-value="!!props.local.archiveCompactExport" aria-label="紧凑导出提示" @update:model-value="emit('localChange', { archiveCompactExport: $event === true })" />
              </div>
            </div>
          </section>
          <section v-if="props.selectionEnabled" class="settings-category" aria-label="操作反馈">
            <header class="settings-category-header">
              <Bell :size="17" aria-hidden="true" />
              <h3>操作反馈</h3>
              <el-button text size="small" aria-label="恢复操作反馈默认" @click="resetCategory('feedback')">
                恢复默认
              </el-button>
            </header>
            <div class="settings-group">
              <div class="settings-row">
                <span>选中时消息提示</span>
                <el-switch :model-value="props.notifySelected" aria-label="选中时消息提示" @update:model-value="emit('update:notifySelected', $event === true)" />
              </div>
              <div class="settings-row">
                <span>取消选中时消息提示</span>
                <el-switch :model-value="props.notifyDeselected" aria-label="取消选中时消息提示" @update:model-value="emit('update:notifyDeselected', $event === true)" />
              </div>
            </div>
          </section>
          <button ref="shortcutEntry" type="button" class="settings-detail-entry settings-shortcuts-entry" @click="openDetail('shortcuts')">
            <span class="settings-entry-label">快捷键与操作说明</span>
            <span class="settings-entry-meta"><ChevronRight :size="16" class="settings-entry-chevron" aria-hidden="true" /></span>
          </button>
        </div>
        <section v-else-if="detail === 'toolbar'" class="settings-detail" aria-label="自定义工具栏">
          <ReaderToolbarEditor ref="toolbarEditor" :items="readerPrefs.items" hide-heading hide-footer @apply="applyItems" @cancel="backToOverview" />
        </section>
        <section v-else class="settings-category settings-detail" aria-label="快捷键与操作说明">
          <div v-for="group in shortcutGroups" :key="group.name" class="shortcut-section">
            <h3 class="shortcut-group-title">
              {{ group.name }}
            </h3>
            <ul class="shortcut-list">
              <li v-for="item in group.items" :key="item.label" class="shortcut-row">
                <span class="shortcut-label">{{ item.label }}</span>
                <span class="shortcut-keys">
                  <template v-for="(key, index) in item.keys" :key="key">
                    <span v-if="index" class="shortcut-separator" aria-hidden="true">{{ item.keys[0] === '←' || item.keys[0] === '↑' ? '/' : '+' }}</span>
                    <kbd>{{ key }}</kbd>
                  </template>
                </span>
              </li>
            </ul>
          </div>
        </section>
      </div>
    </section>
    <template #footer>
      <div v-if="!detail" class="settings-footer">
        <el-button text size="small" @click="resetAll">
          恢复全部默认
        </el-button>
        <span class="settings-saved">自动保存至当前浏览器</span>
        <el-button type="primary" size="small" @click="readingSettingsOpen = false">
          完成
        </el-button>
      </div>
      <div v-else-if="detail === 'toolbar'" class="settings-footer">
        <span class="settings-saved">应用后保存</span>
        <div class="settings-detail-actions">
          <el-button size="small" @click="backToOverview">
            取消
          </el-button>
          <el-button type="primary" size="small" @click="toolbarEditor?.applyCustomize()">
            应用布局
          </el-button>
        </div>
      </div>
      <div v-else class="settings-footer">
        <span class="settings-saved">键盘与鼠标操作说明</span>
        <el-button size="small" @click="backToOverview">
          返回设置
        </el-button>
      </div>
    </template>
  </MrrDialog>
</template>

<style scoped>
:global(.archive-reading-settings-dialog.el-dialog) {
  height: min(680px, calc(100vh - 24px));
}

:global(body .archive-reading-settings-dialog > .mrr-dialog-body) {
  display: flex;
  padding: 0;
  overflow: hidden;
}

.archive-more-settings {
  display: flex;
  flex: 1;
  min-width: 0;
  min-height: 0;
}

.settings-window-heading {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.settings-back {
  display: grid;
  flex: none;
  place-items: center;
  width: 30px;
  height: 30px;
  padding: 0;
  color: var(--text-secondary);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.settings-back:hover {
  background: var(--mrr-control-bg-hover);
}

.settings-back:focus-visible,
.settings-detail-entry:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}

.settings-content {
  flex: 1;
  min-width: 0;
  min-height: 0;
  padding: 16px 24px;
  overflow: auto;
  scrollbar-gutter: stable;
  overscroll-behavior: contain;
}

.settings-overview {
  display: grid;
  gap: 18px;
  align-content: start;
}

.reading-source {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.settings-category {
  display: grid;
  gap: var(--mrr-space-2);
  align-content: start;
}

.settings-category-header {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  color: var(--mrr-muted-foreground);
}

.settings-category-header h3 {
  flex: 1;
  margin: 0;
  font-size: var(--mrr-font-size-md);
  font-weight: 600;
  color: var(--mrr-card-foreground);
}

.settings-category-header :deep(.el-button) {
  height: 28px;
  padding-inline: 4px;
  margin-left: auto;
  font-weight: 400;
  color: var(--mrr-muted-foreground);
}

.settings-category-header :deep(.el-button:hover) {
  color: var(--mrr-primary);
}

.settings-group {
  --settings-row-inset: 16px;

  display: grid;
  gap: 4px;
  padding: 12px var(--settings-row-inset);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-card);
}

/* Navigation rows fill the entire group width. No nested floating hover
   rectangle or differing label inset between embedded and standalone rows. */
.settings-group--navigation {
  gap: 0;
  padding: 0;
}

.settings-group--navigation > .settings-row,
.settings-group--navigation > .settings-appearance-row {
  min-height: 48px;
  padding: 6px var(--settings-row-inset);
}

.settings-detail-entry {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  width: 100%;
  min-height: 44px;
  padding: 8px var(--settings-row-inset, 16px);
  font: inherit;
  color: var(--mrr-card-foreground);
  text-align: left;
  cursor: pointer;
  background: var(--mrr-muted);
  border: 0;
  border-radius: 0 0 var(--mrr-radius-card) var(--mrr-radius-card);
}

.settings-detail-entry:hover {
  background: var(--mrr-navigation-rail-hover);
}

@supports (background: color-mix(in srgb, white, black)) {
  .settings-detail-entry:hover {
    background: color-mix(in srgb, var(--mrr-muted) 94%, var(--mrr-card-foreground));
  }
}

.settings-detail-entry:focus-visible {
  outline-offset: -2px;
}

.settings-entry-label {
  flex: 1;
  min-width: 0;
  line-height: 1.5;
}

.settings-entry-meta {
  display: flex;
  flex: none;
  gap: var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.settings-entry-chevron {
  flex: none;
  color: var(--mrr-muted-foreground);
}

.settings-shortcuts-entry {
  border-radius: var(--mrr-radius-card);
}

.settings-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.settings-footer {
  display: flex;
  flex: 1;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
}

.settings-saved {
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.settings-content :deep(.reader-toolbar-editor) {
  --reader-editor-inset: 16px;
  --reader-editor-row-height: 38px;
}

.settings-content :deep(.reader-custom-body) {
  padding: 2px 0;
  overflow: visible;
}

.settings-detail-actions {
  display: flex;
  flex: none;
  gap: var(--mrr-space-2);
  margin-left: auto;
}

.settings-detail-actions :deep(.el-button) {
  margin: 0;
}

.settings-row,
.settings-slider-row {
  display: flex;
  gap: 16px;
  align-items: center;
  justify-content: space-between;
  min-height: 36px;
}

.settings-row > span:first-child,
.settings-slider-row > span:first-child {
  flex: 1;
  min-width: 0;
  line-height: 1.5;
}

.reader-settings-radio {
  display: grid;
  flex: 0 1 232px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px 12px;
  align-items: center;
  min-width: 0;
}

.reader-settings-radio :deep(.el-radio) {
  min-width: 0;
  height: 32px;
  margin: 0;
}

.reader-settings-radio :deep(.el-radio__label) {
  padding-left: 6px;
  font-size: var(--mrr-font-size-sm);
  white-space: nowrap;
}

.reader-settings-select {
  flex: 0 1 232px;
  width: 232px;
  min-width: 112px;
}

.settings-slider-row .mrr-settings-slider-control {
  flex: 0 1 232px;
  min-width: 0;
}

.settings-context-note {
  padding-block: 0 6px;
  line-height: 1.5;
}

:global(.reader-settings-select-popper.el-popper) {
  z-index: calc(var(--mrr-z-action-dialog) + 1) !important;
}

.settings-row--stacked {
  display: grid;
  gap: var(--mrr-space-2);
  justify-content: stretch;
  padding-bottom: 6px;
}

.settings-layout-cards {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  align-items: stretch;
  width: 100%;
}

.settings-layout-card.el-radio {
  display: flex;
  flex-direction: row-reverse;
  gap: 6px;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  height: auto;
  min-height: 72px;
  padding: 6px 10px;
  margin: 0;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.settings-layout-card.el-radio.is-checked {
  border-color: var(--mrr-primary);
}

.settings-layout-card.el-radio:hover {
  border-color: var(--mrr-border-strong);
}

.settings-layout-card.el-radio.is-checked:hover {
  border-color: var(--mrr-primary);
}

.settings-layout-card:focus-within {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}

.settings-layout-card :deep(.el-radio__label) {
  display: flex;
  flex: 1;
  gap: 6px;
  align-items: center;
  min-width: 0;
  padding: 0;
  color: var(--mrr-card-foreground);
  white-space: normal;
}

.settings-layout-card :deep(.mrr-illustration) {
  flex: 0 0 72px;
  width: 72px;
  margin: 0;
}

.settings-layout-copy {
  display: grid;
  gap: 3px;
  min-width: 0;
  line-height: 1.4;
}

.settings-layout-copy strong {
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
}

.settings-layout-copy small {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

@media (max-width: 600px) {
  .settings-content {
    padding: 12px;
  }

  .settings-group {
    --settings-row-inset: 12px;

    padding: var(--mrr-space-3);
  }

  .settings-group--navigation {
    padding: 0;
  }

  .settings-shortcuts-entry {
    --settings-row-inset: 12px;
  }

  .settings-footer {
    gap: 4px;
  }

  .settings-layout-card :deep(.el-radio__label) {
    flex-direction: column;
    gap: 2px;
    align-items: flex-start;
  }

  .settings-layout-card :deep(.mrr-illustration) {
    flex: none;
    width: 64px;
  }

  .settings-row,
  .settings-slider-row {
    gap: 8px;
  }

  .reader-settings-radio,
  .reader-settings-select {
    flex-basis: 156px;
  }

  .reader-settings-radio {
    grid-template-columns: repeat(2, auto);
    gap: 4px 10px;
    justify-content: end;
  }

  .settings-row--wide-choice,
  .settings-slider-row {
    display: grid;
    gap: 2px;
    justify-content: stretch;
  }

  .settings-row--wide-choice .reader-settings-radio {
    justify-content: start;
  }

  .settings-layout-card.el-radio {
    min-height: 108px;
    padding: 6px 8px;
  }
}

.settings-value {
  min-width: 52px;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
  text-align: right;
  white-space: nowrap;
}

.shortcut-list {
  display: grid;
  gap: 2px;
  padding: 8px 12px;
  margin: 0;
  list-style: none;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-card);
}

.shortcut-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
  min-height: 32px;
}

.shortcut-keys {
  display: inline-flex;
  flex: none;
  gap: var(--mrr-space-1);
  align-items: center;
}

.shortcut-separator {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.shortcut-keys kbd {
  min-width: 22px;
  padding: 2px var(--mrr-space-2);
  font-family: inherit;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-primary);
  text-align: center;
  background: var(--surface);
  border: 1px solid var(--divider);
  border-bottom-width: 2px;
  border-radius: var(--mrr-radius-sm);
}

.shortcut-label {
  min-width: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.5;
  color: var(--mrr-card-foreground);
}

.shortcut-section {
  display: grid;
  gap: 6px;
}

.shortcut-group-title {
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
  color: var(--mrr-muted-foreground);
}
</style>
