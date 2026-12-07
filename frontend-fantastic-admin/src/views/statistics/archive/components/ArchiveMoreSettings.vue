<script setup lang="ts">
import type {
  ArchiveFitMode,
  ArchiveLayoutMode,
  ArchiveScrollbarMode,
  ArchiveTypeDisplayMode,
  ArchiveWallArrangement,
  ArchiveWallDensity,
} from '../composables/useArchiveLocalPreferences'
import type { ViewMode } from '../types'
import type { ToolbarDirection } from '../utils/floating-toolbar'
import type { ReadingSettingsTab } from '../utils/reader-settings'
import type { ToolbarItemId } from '../utils/toolbar-registry'
import type { ArchivePreviewMode } from '@/utils/system-settings'
import { Bell, ChevronLeft, ChevronRight, Image, Keyboard, LayoutPanelLeft, PanelTop, Settings } from 'lucide-vue-next'
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrIllustration from '@/components/MrrIllustration/index.vue'
import { Z_INDEX } from '@/constants/z-index'
import { openReadingSettings, readingSettingsOpen, readReaderPreferences, writeReaderPreferences } from '../utils/reader-settings'
import { normalizeToolbarItems } from '../utils/toolbar-registry'
import ReaderToolbarEditor from './ReaderToolbarEditor.vue'

const props = defineProps<{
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
function updateDirection(value: unknown) {
  readerPrefs.value.toolbar.direction = value as ToolbarDirection
  writeReaderPreferences({ toolbar: { ...readerPrefs.value.toolbar } })
}
function resetPosition() {
  readerPrefs.value.toolbar.position = null
  writeReaderPreferences({ toolbar: { ...readerPrefs.value.toolbar } })
}
function applyItems(items: ToolbarItemId[]) {
  readerPrefs.value.items = items
  writeReaderPreferences({ items })
  backToOverview()
}
function resetCategory(tab: ReadingSettingsTab) {
  if (tab === 'image') { updateAutoLong('whole') }
  if (tab === 'toolbar') {
    readerPrefs.value.toolbar = { position: null, direction: 'horizontal', collapsed: false }
    readerPrefs.value.items = normalizeToolbarItems(null)
    writeReaderPreferences({ toolbar: { ...readerPrefs.value.toolbar }, items: readerPrefs.value.items })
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
  { keys: ['滚轮'], label: '单页翻页；长图先滚动，边缘继续滚动翻页' },
  { keys: ['双击'], label: '勾选 / 取消该影像' },
]
</script>

<template>
  <div class="archive-more-settings-root">
    <el-button circle :icon="Settings" aria-label="更多显示设置" title="病案阅读设置" @click="openReadingSettings()" />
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
                  <span>工作区布局</span>
                  <el-segmented
                    class="layout-preview-segment"
                    :model-value="props.layoutMode" aria-label="工作区布局"
                    size="small"
                    :options="[
                      { label: '标准浏览', value: 'standard' },
                      { label: '全景平铺', value: 'wall' },
                    ]"
                    @update:model-value="emit('update:layoutMode', $event as ArchiveLayoutMode)"
                  >
                    <template #default="{ item }">
                      <span class="layout-option-preview">
                        <MrrIllustration :variant="item.value === 'wall' ? 'wall' : 'standard'" />
                        <span>{{ item.label }}</span>
                      </span>
                    </template>
                  </el-segmented>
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
                  <div class="settings-row">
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
                <p class="settings-note">
                  半隐藏：悬停或键盘聚焦时显示。三种模式均可滚动，布局尺寸不变。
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

                  <!-- 适应方向只作用于单页预览；滚动模式按容器最大宽度等比显示，没有方向可调 -->
                  <div v-if="props.previewMode === 'single'" class="settings-row">
                    <span>适应方向</span>
                    <el-radio-group class="reader-settings-radio" :model-value="props.fitMode" aria-label="适应方向" @update:model-value="emit('update:fitMode', $event as ArchiveFitMode)">
                      <el-radio value="height">
                        高度
                      </el-radio>
                      <el-radio value="width">
                        宽度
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
                <div class="settings-row">
                  <span>默认全屏阅读方式</span>
                  <el-radio-group class="reader-settings-radio" :model-value="readerPrefs.autoLong ? 'long' : 'whole'" aria-label="默认全屏阅读方式" @update:model-value="updateAutoLong">
                    <el-radio value="whole">
                      整图预览
                    </el-radio>
                    <el-radio value="long">
                      自动长图阅读
                    </el-radio>
                  </el-radio-group>
                </div>
                <p class="settings-note">
                  整图预览优先显示完整影像，自动长图阅读按特殊比例启用滚动阅读。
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
              <div class="settings-group">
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
                  <span>工具栏位置</span>
                  <el-button size="small" @click="resetPosition">
                    恢复默认位置
                  </el-button>
                </div>
                <button ref="toolbarEntry" type="button" class="settings-detail-entry" @click="openDetail('toolbar')">
                  <span>自定义工具栏</span>
                  <span class="settings-entry-meta">{{ readerPrefs.items.length }} 项常驻<ChevronRight :size="16" aria-hidden="true" /></span>
                </button>
              </div>
            </section>
            <section class="settings-category" aria-label="操作反馈">
              <header class="settings-category-header">
                <Bell :size="17" aria-hidden="true" />
                <h3>操作反馈</h3>
                <el-button text size="small" aria-label="恢复操作反馈默认" @click="resetCategory('feedback')">
                  恢复默认
                </el-button>
              </header>
              <div class="settings-group">
                <template v-if="props.selectionEnabled">
                  <div class="settings-row">
                    <span>选中时消息提示</span>
                    <el-switch :model-value="props.notifySelected" aria-label="选中时消息提示" @update:model-value="emit('update:notifySelected', $event === true)" />
                  </div>
                  <div class="settings-row">
                    <span>取消选中时消息提示</span>
                    <el-switch :model-value="props.notifyDeselected" aria-label="取消选中时消息提示" @update:model-value="emit('update:notifyDeselected', $event === true)" />
                  </div>
                </template>
                <p v-else class="settings-note">
                  当前账号未启用影像选择操作。
                </p>
              </div>
            </section>
            <button ref="shortcutEntry" type="button" class="settings-detail-entry settings-shortcuts-entry" @click="openDetail('shortcuts')">
              <Keyboard :size="17" aria-hidden="true" />
              <span>快捷键与操作说明</span>
              <ChevronRight :size="16" aria-hidden="true" />
            </button>
          </div>
          <section v-else-if="detail === 'toolbar'" class="settings-detail" aria-label="自定义工具栏">
            <ReaderToolbarEditor ref="toolbarEditor" :items="readerPrefs.items" hide-heading hide-footer @apply="applyItems" @cancel="backToOverview" />
          </section>
          <section v-else class="settings-category settings-detail" aria-label="快捷键与操作说明">
            <ul class="shortcut-list">
              <li v-for="item in shortcuts" :key="item.label" class="shortcut-row">
                <span class="shortcut-keys"><kbd v-for="key in item.keys" :key="key">{{ key }}</kbd></span>
                <span class="shortcut-label">{{ item.label }}</span>
              </li>
            </ul>

            <div class="shortcut-group-title">
              鼠标手势
            </div>
            <ul class="shortcut-list">
              <li v-for="item in mouseGestures" :key="item.label" class="shortcut-row">
                <span class="shortcut-keys"><kbd v-for="key in item.keys" :key="key">{{ key }}</kbd></span>
                <span class="shortcut-label">{{ item.label }}</span>
              </li>
            </ul>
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
  </div>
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

.settings-back:hover,
.settings-detail-entry:hover {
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
  gap: var(--mrr-space-5);
  align-content: start;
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
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
  color: var(--mrr-card-foreground);
}

.settings-category-header :deep(.el-button) {
  margin-left: auto;
}

.settings-group {
  display: grid;
  gap: var(--mrr-space-2);
  padding: var(--mrr-space-3) var(--mrr-space-4);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-card);
}

.settings-detail-entry {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  width: 100%;
  min-height: 36px;
  padding: 4px 0;
  font: inherit;
  color: var(--mrr-card-foreground);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.settings-entry-meta {
  display: flex;
  gap: var(--mrr-space-1);
  align-items: center;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.settings-shortcuts-entry {
  justify-content: flex-start;
  padding: 12px;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-card);
}

.settings-shortcuts-entry > span {
  flex: 1;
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
  margin-top: 6px;
}

.settings-content :deep(.reader-custom-body) {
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

@media (max-width: 600px) {
  .settings-content {
    padding: 12px;
  }

  .settings-group {
    padding: var(--mrr-space-3);
  }

  .settings-footer {
    gap: 4px;
  }
}

.settings-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.reader-settings-radio {
  display: flex;
  flex: 0 1 220px;
  flex-wrap: wrap;
  gap: 4px 16px;
  justify-content: flex-end;
  min-width: 0;
}

.reader-settings-radio :deep(.el-radio) {
  height: 32px;
  margin: 0;
}

.reader-settings-radio :deep(.el-radio__label) {
  padding-left: 6px;
  font-size: var(--mrr-font-size-sm);
}

.reader-settings-select {
  flex: 0 1 156px;
  width: 156px;
  min-width: 112px;
}

:global(.reader-settings-select-popper.el-popper) {
  z-index: calc(var(--mrr-z-action-dialog) + 1) !important;
}

.settings-row--stacked {
  display: grid;
  gap: var(--mrr-space-2);
  justify-content: stretch;
}

.settings-row--stacked :deep(.el-segmented) {
  width: 100%;
}

.archive-more-settings :deep(.el-segmented.layout-preview-segment) {
  --el-segmented-item-selected-bg-color: var(--mrr-card);
  --el-segmented-item-selected-color: var(--mrr-card-foreground);
  --el-segmented-bg-color: var(--mrr-muted);

  border-radius: var(--mrr-radius-lg);
}

.archive-more-settings :deep(.layout-preview-segment .el-segmented__item),
.archive-more-settings :deep(.layout-preview-segment .el-segmented__item-selected) {
  border-radius: var(--mrr-radius-md);
}

.archive-more-settings :deep(.layout-preview-segment .el-segmented__item-selected) {
  box-shadow: inset 0 0 0 1px var(--mrr-primary);
}

.layout-option-preview {
  display: grid;
  gap: var(--mrr-space-1);
  justify-items: center;
  padding: var(--mrr-space-1);
  white-space: nowrap;
}

.settings-value {
  min-width: 52px;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
  text-align: right;
  white-space: nowrap;
}

.settings-slider-row {
  display: grid;
  gap: 2px;
}

.shortcut-list {
  display: grid;
  gap: var(--mrr-space-2);
  padding: 0;
  margin: 0;
  list-style: none;
}

.shortcut-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.shortcut-keys {
  display: inline-flex;
  flex: none;
  gap: var(--mrr-space-1);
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
  color: var(--mrr-muted-foreground);
  text-align: right;
}

.shortcut-group-title {
  margin-top: 2px;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}
</style>
