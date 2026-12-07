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
import { Bell, Image, Keyboard, LayoutPanelLeft, PanelTop, Settings } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrIllustration from '@/components/MrrIllustration/index.vue'
import { Z_INDEX } from '@/constants/z-index'
import { openReadingSettings, readingSettingsOpen, readingSettingsTab, readReaderPreferences, saveReadingSettingsTab, writeReaderPreferences } from '../utils/reader-settings'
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

const tabs = [
  { id: 'display', name: '布局与显示', icon: LayoutPanelLeft, description: '调整工作区、分类及影像缩略图的展示。' },
  { id: 'image', name: '影像阅读', icon: Image, description: '选择适合当前工作习惯的阅读方式。' },
  { id: 'toolbar', name: '工具栏', icon: PanelTop, description: '管理全屏工具栏的常驻功能与排列。' },
  { id: 'feedback', name: '操作反馈', icon: Bell, description: '按需显示操作结果，不打断连续阅读。' },
  { id: 'shortcuts', name: '快捷键', icon: Keyboard, description: '键盘快捷键与鼠标手势。' },
] as const
const currentTab = computed(() => tabs.find(tab => tab.id === readingSettingsTab.value) ?? tabs[0])
const readerPrefs = ref(readReaderPreferences())
const editorVersion = ref(0)
const content = ref<HTMLElement | null>(null)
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
    editorVersion.value++
    void nextTick(bindDialog)
  }
})
watch(readingSettingsTab, () => { if (content.value) { content.value.scrollTop = 0 } })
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
}
function resetCategory(tab: ReadingSettingsTab) {
  if (tab === 'image') { updateAutoLong('whole') }
  if (tab === 'toolbar') {
    readerPrefs.value.toolbar = { position: null, direction: 'horizontal', collapsed: false }
    readerPrefs.value.items = normalizeToolbarItems(null)
    writeReaderPreferences({ toolbar: { ...readerPrefs.value.toolbar }, items: readerPrefs.value.items })
    editorVersion.value++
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
    <MrrDialog v-model="readingSettingsOpen" title="病案阅读设置" width="720px" class="archive-reading-settings-dialog" :z-index="Z_INDEX.actionDialog" :close-on-click-overlay="false" @opened="bindDialog" @closed="unbindDialog">
      <section class="archive-more-settings" aria-label="本地显示设置">
        <nav class="settings-nav" aria-label="阅读设置分类">
          <button v-for="tab in tabs" :key="tab.id" type="button" class="mrr-navigation-control mrr-nav-leaf mrr-directory-nav-item" :aria-current="readingSettingsTab === tab.id ? 'true' : undefined" @click="saveReadingSettingsTab(tab.id)">
            <component :is="tab.icon" class="mrr-directory-nav-icon" aria-hidden="true" />
            <strong class="mrr-directory-nav-label">{{ tab.name }}</strong>
          </button>
        </nav>
        <div ref="content" class="settings-content">
          <section :key="readingSettingsTab" class="settings-category" :aria-label="currentTab.name">
            <header class="settings-category-header">
              <span class="settings-section-icon"><component :is="currentTab.icon" :size="20" aria-hidden="true" /></span>
              <div>
                <h3>{{ currentTab.name }}</h3>
                <p>{{ currentTab.description }}</p>
              </div>
            </header>
            <template v-if="readingSettingsTab === 'display'">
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
                  <el-segmented
                    :model-value="props.viewMode" aria-label="缩略图展示"
                    size="small"
                    :options="[
                      { label: '缩略图', value: 'thumb' },
                      { label: '列表', value: 'list' },
                    ]"
                    @update:model-value="emit('update:viewMode', $event as ViewMode)"
                  />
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
                <div class="settings-row settings-row--stacked">
                  <span>排列方式</span>
                  <el-segmented
                    :model-value="props.wallArrangement" aria-label="排列方式"
                    :options="[
                      { label: '整齐排列', value: 'uniform' },
                      { label: '自适应排列', value: 'adaptive' },
                    ]"
                    @update:model-value="emit('update:wallArrangement', $event as ArchiveWallArrangement)"
                  />
                </div>
                <div class="settings-row settings-row--stacked">
                  <span>平铺密度</span>
                  <el-segmented
                    :model-value="props.wallDensity" aria-label="平铺密度"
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
                <el-segmented
                  :model-value="props.typeDisplayMode" aria-label="分类展示"
                  size="small"
                  :options="[
                    { label: '双栏', value: 'double-column' },
                    { label: '单栏', value: 'single-column' },
                  ]"
                  @update:model-value="emit('update:typeDisplayMode', $event as ArchiveTypeDisplayMode)"
                />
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

              <div class="settings-row settings-row--stacked">
                <span>阅读区滚动条</span>
                <el-segmented
                  :model-value="props.scrollbarMode" aria-label="滚动条"
                  :options="[
                    { label: '隐藏', value: 'hidden' },
                    { label: '半隐藏', value: 'semi-hidden' },
                    { label: '始终显示', value: 'visible' },
                  ]"
                  @update:model-value="emit('update:scrollbarMode', $event as ArchiveScrollbarMode)"
                />
                <p class="settings-note">
                  隐藏：不显示滑块；半隐藏：悬停或键盘聚焦时显示；始终显示：保持可见。三种模式均可正常滚动，不改变阅读区尺寸。
                </p>
              </div>
            </template>
            <template v-else-if="readingSettingsTab === 'image'">
              <template v-if="props.layoutMode === 'standard'">
                <div class="settings-row">
                  <span>预览方式</span>
                  <el-segmented
                    :model-value="props.previewMode" aria-label="预览方式"
                    size="small"
                    :options="[
                      { label: '单页', value: 'single' },
                      { label: '滚动', value: 'scroll' },
                    ]"
                    @update:model-value="emit('update:previewMode', $event as ArchivePreviewMode)"
                  />
                </div>

                <!-- 适应方向只作用于单页预览；滚动模式按容器最大宽度等比显示，没有方向可调 -->
                <div v-if="props.previewMode === 'single'" class="settings-row">
                  <span>适应方向</span>
                  <el-segmented
                    :model-value="props.fitMode" aria-label="适应方向"
                    size="small"
                    :options="[
                      { label: '高度', value: 'height' },
                      { label: '宽度', value: 'width' },
                    ]"
                    @update:model-value="emit('update:fitMode', $event as ArchiveFitMode)"
                  />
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
              <div class="settings-row settings-row--stacked">
                <span>默认全屏阅读方式</span>
                <el-segmented :model-value="readerPrefs.autoLong ? 'long' : 'whole'" aria-label="默认全屏阅读方式" :options="[{ label: '整图预览', value: 'whole' }, { label: '自动长图阅读', value: 'long' }]" @update:model-value="updateAutoLong" />
              </div>
              <p class="settings-note">
                整图预览优先显示完整影像，自动长图阅读按特殊比例启用滚动阅读。
              </p>
            </template>
            <template v-else-if="readingSettingsTab === 'toolbar'">
              <div class="settings-row">
                <span>排列方向</span>
                <el-segmented :model-value="readerPrefs.toolbar.direction" aria-label="工具栏排列方向" :options="[{ label: '横向', value: 'horizontal' }, { label: '纵向', value: 'vertical' }]" @update:model-value="updateDirection" />
              </div>
              <div class="settings-row">
                <span>工具栏位置</span>
                <el-button size="small" @click="resetPosition">
                  恢复默认位置
                </el-button>
              </div>
              <ReaderToolbarEditor :key="editorVersion" :items="readerPrefs.items" @apply="applyItems" @cancel="editorVersion++" />
            </template>
            <template v-else-if="readingSettingsTab === 'feedback'">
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
            </template>
            <template v-else>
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
            </template>
          </section>
        </div>
      </section>
      <template #footer>
        <div class="settings-footer">
          <div class="settings-footer-actions">
            <el-button text size="small" :disabled="readingSettingsTab === 'shortcuts'" @click="resetCategory(readingSettingsTab)">
              恢复本类默认
            </el-button>
            <el-button text size="small" @click="resetAll">
              恢复全部默认
            </el-button>
          </div>
          <span class="settings-saved">自动保存至当前浏览器</span>
          <el-button type="primary" size="small" @click="readingSettingsOpen = false">
            完成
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

.settings-nav {
  display: flex;
  flex: none;
  flex-direction: column;
  gap: 4px;
  width: 160px;
  padding: var(--mrr-space-3);
  overflow: auto;
  background: var(--mrr-card);
  border-right: 1px solid var(--mrr-border);
}

.settings-content {
  flex: 1;
  min-width: 0;
  min-height: 0;
  padding: 20px 24px;
  overflow: auto;
  overscroll-behavior: contain;
}

.settings-category {
  display: grid;
  gap: 14px;
  align-content: start;
}

.settings-category-header {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  margin-bottom: var(--mrr-space-2);
}

.settings-section-icon {
  display: grid;
  flex: 0 0 40px;
  place-items: center;
  width: 40px;
  height: 40px;
  color: var(--mrr-navigation-active-foreground);
  background: var(--mrr-muted);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-control-radius);
}

.settings-category-header h3 {
  margin: 0;
  font-size: var(--mrr-font-size-lg);
  font-weight: 650;
  line-height: 1.4;
  color: var(--mrr-card-foreground);
}

.settings-category-header p,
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

.settings-footer-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  align-items: center;
}

.settings-footer-actions :deep(.el-button) {
  margin: 0;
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

.settings-content :deep(.reader-custom-footer) {
  padding-bottom: 8px;
}

@media (max-width: 600px) {
  .archive-more-settings {
    flex-direction: column;
  }

  .settings-nav {
    flex-direction: row;
    width: 100%;
    padding: 6px 8px;
    overflow-x: auto;
    border-right: 0;
    border-bottom: 1px solid var(--divider);
  }

  .settings-nav button {
    flex: none;
    width: auto;
  }

  .settings-content {
    padding: 12px;
  }

  .settings-footer {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 6px;
  }

  .settings-footer-actions {
    grid-column: 1 / -1;
  }
}

.settings-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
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
