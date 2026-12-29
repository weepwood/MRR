<script setup lang="ts">
import type { SelectionIntent } from '../composables/useSelection'
import type { GalleryImage } from '../types'
import { ElMessage } from 'element-plus'
import { ArrowLeft, ArrowRight, Pencil, Square, SquareCheck } from 'lucide-vue-next'
import { computed, onScopeDispose, ref, watch } from 'vue'
import { actionDialog } from '@/ui/components/ActionDialog'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { hasPermission } from '@/utils/session'
import { keepToolbarOpen } from '../composables/useToolbarAutoHide'
import { getTypeLabel, TYPE_OPTIONS } from '../constants'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'
import { useToolbarAppearance } from '../utils/reader-settings'
import { handleSelectionControlKey } from '../utils/selection-shortcuts'
import { categoryWidths } from '../utils/toolbar-registry'

defineOptions({ name: 'PreviewActionBar' })

const props = withDefaults(defineProps<{
  inline?: boolean
  item?: 'category' | 'selection'
  compact?: boolean
  menu?: boolean
  image: GalleryImage | null
  ready: boolean
  index: number
  total: number
  isSelected?: boolean
  showSelectionStatus?: boolean
  savingType?: boolean
  showTypeCode?: boolean
}>(), {
  showTypeCode: false,
  isSelected: false,
  showSelectionStatus: true,
  savingType: false,
})

const emit = defineEmits<{
  saveType: [image: GalleryImage, type: number]
  navigate: [delta: number]
  toggle: [intent?: SelectionIntent]
}>()

const categoryOpen = ref(false)
keepToolbarOpen(() => categoryOpen.value)

function navigate(delta: number, event: MouseEvent) {
  emit('navigate', delta)
  restoreReaderFocusAfterPointer(event)
}

function selectionKey(event: KeyboardEvent) {
  handleSelectionControlKey(event, intent => emit('toggle', intent))
}

function toggle(event: MouseEvent) {
  emit('toggle')
  restoreReaderFocusAfterPointer(event)
}

const { surfaceStyle } = useToolbarAppearance()
const categorySize = computed(() => categoryWidths(props.showTypeCode))
const categoryPopperStyle = computed(() => ({
  ...surfaceStyle.value,
  width: `min(${categorySize.value.menu}px, calc(100vw - 16px))`,
  minWidth: '0',
  maxWidth: 'calc(100vw - 16px)',
}))
const pendingType = ref(0)

const currentType = computed(() => Number(props.image?.btype || 0))

const canEdit = computed(() => props.ready && archiveAccessMode.value === 'internal' && hasPermission('record:edit') && !props.savingType)
const selectionDisabled = computed(() => !props.showSelectionStatus || !props.image || (!props.ready && !props.isSelected))
let revision = 0
let disposed = false
onScopeDispose(() => { disposed = true; revision++ })

async function confirmType() {
  const version = ++revision
  const image = props.image
  const type = pendingType.value
  if (!canEdit.value || !image || type === currentType.value) {
    return
  }
  const label = getTypeLabel(type, props.showTypeCode)
  try {
    await actionDialog.confirm(
      `确认将第 ${props.index + 1} 张影像的分类切换为“${label}”吗？`,
      '确认分类变更',
      { confirmButtonText: '确认切换', cancelButtonText: '取消', type: 'warning' },
    )
    if (version === revision && canEdit.value) { emit('saveType', image, type) }
    else if (!disposed && canEdit.value && image !== props.image) { ElMessage.warning('当前影像已切换，请重新确认分类') }
  }
  catch { /* 用户取消 */ }
  finally {
    if (version === revision) { pendingType.value = currentType.value }
  }
}

watch([() => props.image, canEdit], () => {
  revision++
  pendingType.value = currentType.value
}, { immediate: true, flush: 'sync' })
</script>

<template>
  <div :class="{ 'preview-toolbar': !props.item, 'preview-toolbar--inline': props.inline, 'preview-toolbar--single-item': props.item, 'preview-toolbar--navigation-only': !props.showSelectionStatus, 'preview-toolbar--compact': props.compact, 'preview-toolbar--menu': props.menu }" :style="props.inline && props.item ? { '--reader-category-width': `${categorySize.trigger}px` } : undefined">
    <span v-if="props.menu && props.item === 'category'" class="reader-menu-category-label">{{ canEdit ? '修改本页分类' : '本页分类' }}</span>
    <el-select
      v-if="archiveAccessMode === 'internal' && (!props.item || props.item === 'category')"
      v-model="pendingType"
      class="preview-type-select"
      :popper-class="props.inline && props.item ? 'preview-type-popper reader-toolbar-category-popper' : 'preview-type-popper'"
      :popper-style="props.inline && props.item ? categoryPopperStyle : undefined"
      :offset="props.inline && props.item ? 16 : 12"
      :aria-label="props.compact ? `影像分类：${getTypeLabel(currentType, props.showTypeCode)}` : '影像分类'"
      :title="`${canEdit ? '修改本页分类' : '本页分类'} · ${getTypeLabel(currentType, props.showTypeCode)}`"
      :placement="props.compact ? 'right-start' : 'bottom-start'"
      :fallback-placements="props.compact ? ['left-start', 'bottom-start', 'top-start'] : ['top-start', 'right-start', 'left-start']"
      :disabled="!canEdit" :loading="props.savingType"
      size="small"
      @visible-change="categoryOpen = $event"
      @change="confirmType"
    >
      <template v-if="props.compact" #prefix>
        <Pencil :size="16" aria-hidden="true" />
      </template>
      <el-option v-for="option in TYPE_OPTIONS" :key="option.value" :label="getTypeLabel(option.value, props.showTypeCode)" :value="option.value" />
    </el-select>

    <div
      v-if="props.item !== 'category'"
      class="preview-controls"
      :class="{ 'preview-controls--navigation-only': !props.showSelectionStatus }"
    >
      <div v-if="!props.item" class="page-navigation" aria-label="影像翻页">
        <el-button :circle="!props.inline" size="small" :icon="ArrowLeft" :disabled="props.index === 0" aria-label="上一张影像" @keydown.space.stop @keydown.enter.stop @click="navigate(-1, $event)" />
        <el-button :circle="!props.inline" size="small" :icon="ArrowRight" :disabled="props.index >= props.total - 1" aria-label="下一张影像" @keydown.space.stop @keydown.enter.stop @click="navigate(1, $event)" />
      </div>
      <button v-if="props.item === 'selection'" type="button" class="viewer-action viewer-selection-action" :disabled="selectionDisabled" :aria-pressed="props.isSelected" :aria-label="`P${props.image?.pages ?? '-'} ${props.isSelected ? '已选' : '选中'}`" aria-keyshortcuts="Enter Shift+Enter Space" title="Enter 选中 · Shift + Enter 取消 · 点击切换" @keydown="selectionKey" @click="toggle">
        <component :is="props.isSelected ? SquareCheck : Square" :size="props.menu ? 16 : 18" />
        <span v-if="props.menu">{{ props.isSelected ? '取消选中影像' : '选中影像' }}</span>
      </button>
      <el-button v-else-if="props.showSelectionStatus" size="small" type="primary" :disabled="selectionDisabled" :plain="!props.isSelected" aria-keyshortcuts="Enter Shift+Enter Space" title="Enter 选中 · Shift + Enter 取消 · 点击切换" @keydown="selectionKey" @click="toggle">
        P{{ props.image?.pages ?? '-' }} {{ props.isSelected ? '已选' : '选中' }}
      </el-button>
    </div>
  </div>
</template>

<style scoped>
/* 分类下拉挂在 body 上，默认 z-index 只有 2000 出头；工具条是 fixed 且 z-index 3001，
 * 全屏时下拉向上展开会被工具条盖住、下半截点不动。这里抬到工具条之上。
 * 层级梯度：影像查看器 3000 < 预览工具条 3001 < 下拉 3002 < 确认弹窗 3200（ActionDialog）< 提示条 3300 < 水印 4000。 */
:global(.preview-type-popper) {
  z-index: calc(var(--mrr-z-viewer) + 2) !important;
}

/* 全屏影像之上留一层悬浮工具条：边看大图边改分类。层级梯度见上方说明。 */
.preview-toolbar {
  position: fixed;
  right: 16px;
  bottom: 16px;
  z-index: calc(var(--mrr-z-viewer) + 1);
  display: grid;
  gap: var(--mrr-space-2);
  width: min(180px, calc(100vw - 32px));
  min-width: 0;
  padding: 8px;
  background: var(--mrr-popover);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  box-shadow: var(--mrr-shadow-md);
}

.preview-controls,
.page-navigation {
  display: flex;
  align-items: center;
}

.preview-controls {
  gap: var(--mrr-space-2);
  justify-content: space-between;
  width: 100%;
}

.preview-controls--navigation-only {
  justify-content: flex-start;
}

.preview-toolbar--navigation-only {
  width: auto;
}

.preview-toolbar--navigation-only .preview-controls {
  width: auto;
}

.page-navigation {
  flex: none;
  gap: var(--mrr-space-1);
}

.page-navigation :deep(.el-button) {
  margin: 0;
}

.preview-type-select {
  width: 100%;
}

.preview-type-select :deep(.el-select__wrapper) {
  min-height: var(--mrr-input-height);
}

@media (max-width: 720px) {
  .preview-toolbar {
    right: 8px;
    bottom: 8px;
    width: min(180px, calc(100vw - 16px));
  }

  .preview-controls {
    gap: 4px;
  }
}

/* The fullscreen variant is a group within the reading strip, not a second
 * independently positioned surface. */
.preview-toolbar--inline {
  position: static;
  z-index: auto;
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1);
  align-items: center;
  justify-content: center;
  width: auto;
  max-width: 100%;
  padding: 0;
  background: transparent;
  border: 0;
  box-shadow: none;
}

.preview-toolbar--inline .preview-type-select {
  width: 132px;
  max-width: 100%;
}

.preview-toolbar--inline .preview-type-select :deep(.el-select__wrapper) {
  height: 32px;
  min-height: 32px;
}

.preview-toolbar--inline .preview-type-select :deep(.el-select__wrapper) {
  padding-inline: 8px;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
  box-shadow: none;
}

.preview-toolbar--inline .preview-type-select :deep(.el-select__wrapper:hover),
.preview-toolbar--inline .preview-type-select :deep(.el-select__wrapper.is-focused) {
  background: var(--reader-hover-fill, var(--mrr-control-bg-hover));
  box-shadow: none;
}

.preview-toolbar--inline .preview-type-select :deep(.el-select__wrapper.is-focused) {
  outline: 1px solid var(--mrr-primary);
  outline-offset: -1px;
  background: var(--reader-active-fill, var(--mrr-control-bg-hover));
}

.preview-toolbar--inline .preview-type-select :deep(.el-select__selected-item) {
  color: var(--text-primary);
}

.preview-toolbar--inline .preview-controls {
  width: auto;
}

.preview-toolbar--inline.preview-toolbar--single-item {
  flex: none;
  min-width: 0;
}

.preview-toolbar--single-item .preview-type-select {
  flex: none;
  width: var(--reader-category-width);
}

.preview-toolbar--single-item:not(.preview-toolbar--compact) .preview-type-select :deep(.el-select__wrapper) {
  position: relative;
  justify-content: flex-start;

  /* Match the popper's 1px border + 6px list + 6px row inset. */
  padding-inline: 13px 26px;
}

.preview-toolbar--single-item:not(.preview-toolbar--compact) .preview-type-select :deep(.el-select__selection) {
  justify-content: flex-start;
  min-width: 0;
}

.preview-toolbar--single-item:not(.preview-toolbar--compact) .preview-type-select :deep(.el-select__selected-item) {
  width: 100%;
  font-variant-numeric: tabular-nums;
  text-align: left;
}

.preview-toolbar--single-item:not(.preview-toolbar--compact) .preview-type-select :deep(.el-select__selected-item > span) {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.preview-toolbar--single-item:not(.preview-toolbar--compact) .preview-type-select :deep(.el-select__suffix) {
  position: absolute;
  top: 50%;
  right: 8px;
  margin: 0;
  transform: translateY(-50%);
}

.preview-toolbar--compact .preview-type-select {
  width: 32px;
}

.preview-toolbar--compact .preview-type-select :deep(.el-select__wrapper) {
  display: flex;
  justify-content: center;
  padding: 0;
}

.preview-toolbar--compact .preview-type-select :deep(.el-select__selection),
.preview-toolbar--compact .preview-type-select :deep(.el-select__suffix) {
  position: absolute;
  width: 1px;
  pointer-events: none;
  opacity: 0;
}

.preview-toolbar--compact .preview-type-select :deep(.el-select__prefix) {
  margin: 0;
}

.preview-toolbar--menu,
.preview-toolbar--menu .preview-controls,
.preview-toolbar--menu .preview-type-select {
  width: 100%;
}

.preview-toolbar--menu {
  gap: 4px;
  justify-content: flex-start;
}

.reader-menu-category-label {
  padding-inline: 8px;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.preview-toolbar--menu .viewer-selection-action {
  justify-content: flex-start;
  width: 100%;
  padding-inline: 8px;
}

.viewer-selection-action[aria-pressed="true"] {
  color: var(--mrr-primary);
  background: var(--reader-active-fill, var(--mrr-control-bg-hover));
}
</style>
