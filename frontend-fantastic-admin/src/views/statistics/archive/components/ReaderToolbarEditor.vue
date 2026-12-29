<script setup lang="ts">
import type { ToolbarItemId } from '../utils/toolbar-registry'
import { BookOpen, Check, ChevronDown, ChevronUp, GripVertical, Images, Layers, List, Printer } from 'lucide-vue-next'
import { computed, ref } from 'vue'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { canUseReaderTool } from '../utils/reader-access'
import { normalizeToolbarItems, reorderToolbarItems, TOOLBAR_ITEMS, TOOLBAR_PRESETS } from '../utils/toolbar-registry'

const props = defineProps<{ items: ToolbarItemId[], hideHeading?: boolean, hideFooter?: boolean }>()
const emit = defineEmits<{ apply: [items: ToolbarItemId[]], cancel: [] }>()
const tools = computed(() => TOOLBAR_ITEMS.filter(item => canUseReaderTool(item.id)))
const draft = ref<ToolbarItemId[]>(props.items.filter(canUseReaderTool))
const dragged = ref<ToolbarItemId | null>(null)
const dropTarget = ref<ToolbarItemId | null>(null)
const presetIcons = [Printer, BookOpen, List, Images, Layers] as const
const presets = computed(() => TOOLBAR_PRESETS
  .map((preset, index) => ({ ...preset, icon: presetIcons[index], items: preset.items.filter(canUseReaderTool) }))
  .filter(preset => archiveAccessMode.value === 'internal' || preset.external))
function leaveDropTarget(event: DragEvent) {
  if (event.currentTarget instanceof HTMLElement && event.relatedTarget instanceof Node && event.currentTarget.contains(event.relatedTarget)) { return }
  dropTarget.value = null
}
function finishDrag() {
  dragged.value = null
  dropTarget.value = null
}
function toggleItem(id: ToolbarItemId, checked: boolean) {
  draft.value = checked ? [...draft.value, id] : draft.value.filter(item => item !== id)
}
function moveItem(id: ToolbarItemId, delta: number) {
  const index = draft.value.indexOf(id)
  draft.value = reorderToolbarItems(draft.value, index, index + delta)
}
function dropItem(id: ToolbarItemId) {
  if (dragged.value) { draft.value = reorderToolbarItems(draft.value, draft.value.indexOf(dragged.value), draft.value.indexOf(id)) }
  finishDrag()
}
function applyCustomize() { emit('apply', normalizeToolbarItems(draft.value).filter(canUseReaderTool)) }
defineExpose({ applyCustomize })
</script>

<template>
  <div class="reader-toolbar-editor">
    <header class="reader-custom-header">
      <strong v-if="!props.hideHeading">自定义工具栏</strong>
      <span>选择常驻功能，拖动或使用箭头调整顺序。</span>
    </header>
    <div class="reader-custom-body">
      <section class="reader-custom-section" aria-label="布局预设">
        <h3 class="reader-custom-heading">
          布局预设
        </h3>
        <div class="reader-preset-list">
          <button v-for="preset in presets" :key="preset.name" type="button" :aria-pressed="draft.join(',') === preset.items.join(',')" @click="draft = [...preset.items]">
            <component :is="preset.icon" :size="16" class="reader-preset-icon" aria-hidden="true" />
            <span>{{ preset.name }}</span>
            <Check :size="15" class="reader-preset-check" aria-hidden="true" />
          </button>
        </div>
      </section>
      <section class="reader-custom-section" aria-label="常驻工具">
        <h3 class="reader-custom-heading">
          常驻工具 <span>{{ draft.length }} 项</span>
        </h3>
        <div class="reader-custom-list">
          <div v-for="(id, index) in draft" :key="id" class="reader-custom-row" :class="{ 'is-dragging': dragged === id, 'is-drop-before': dropTarget === id && dragged !== null && draft.indexOf(dragged) > index, 'is-drop-after': dropTarget === id && dragged !== null && draft.indexOf(dragged) < index }" :data-custom-id="id" draggable="true" @dragstart="dragged = id; $event.dataTransfer?.setData('text/plain', id)" @dragend="finishDrag" @dragover.prevent="dropTarget = dragged ? id : null" @dragleave="leaveDropTarget" @drop.prevent="dropItem(id)">
            <GripVertical :size="14" class="reader-custom-grip" aria-hidden="true" />
            <el-checkbox :model-value="true" @change="toggleItem(id, false)">
              {{ TOOLBAR_ITEMS.find(item => item.id === id)?.label }}
            </el-checkbox>
            <div class="reader-custom-order">
              <button type="button" :disabled="index === 0" :aria-label="`上移${TOOLBAR_ITEMS.find(item => item.id === id)?.label}`" @click="moveItem(id, -1)">
                <ChevronUp :size="16" />
              </button>
              <button type="button" :disabled="index === draft.length - 1" :aria-label="`下移${TOOLBAR_ITEMS.find(item => item.id === id)?.label}`" @click="moveItem(id, 1)">
                <ChevronDown :size="16" />
              </button>
            </div>
          </div>
          <div v-if="!draft.length" class="reader-custom-empty">
            从下方添加工具
          </div>
        </div>
      </section>
      <section class="reader-custom-section" aria-label="更多菜单">
        <h3 class="reader-custom-heading">
          更多菜单 <span>{{ tools.length - draft.length }} 项</span>
        </h3>
        <div class="reader-custom-list">
          <div v-for="item in tools.filter(item => !draft.includes(item.id))" :key="item.id" class="reader-custom-row reader-custom-unpinned">
            <span class="reader-custom-grip-spacer" aria-hidden="true" />
            <el-checkbox :model-value="false" @change="toggleItem(item.id, true)">
              {{ item.label }}
            </el-checkbox>
            <span class="reader-custom-order-spacer" aria-hidden="true" />
          </div>
          <div v-if="draft.length === tools.length" class="reader-custom-empty">
            全部工具已加入常驻栏
          </div>
        </div>
      </section>
    </div>
    <footer v-if="!props.hideFooter" class="reader-custom-footer">
      <el-button size="small" @click="emit('cancel')">
        取消
      </el-button>
      <el-button type="primary" size="small" @click="applyCustomize">
        应用布局
      </el-button>
    </footer>
  </div>
</template>

<style scoped>
.reader-toolbar-editor {
  --reader-editor-inset: 10px;
  --reader-editor-row-height: 36px;

  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  min-height: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.5;
}

.reader-custom-header {
  display: grid;
  flex: none;
  gap: 3px;
  padding: 2px 0 0;
}

.reader-custom-header strong {
  font-weight: 600;
  color: var(--mrr-card-foreground);
}

.reader-custom-header span {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.reader-custom-body {
  display: grid;
  gap: 14px;
  min-height: 0;
  padding: 2px;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.reader-custom-section {
  display: grid;
  gap: 6px;
  min-width: 0;
}

.reader-custom-heading {
  display: flex;
  gap: 8px;
  align-items: baseline;
  justify-content: space-between;
  padding-inline: 2px;
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
  color: var(--mrr-card-foreground);
}

.reader-custom-heading span {
  font-size: var(--mrr-font-size-xs);
  font-weight: 400;
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.reader-preset-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}

.reader-preset-list button:first-child {
  grid-column: 1 / -1;
}

.reader-preset-list button {
  display: grid;
  grid-template-columns: 16px minmax(0, 1fr) 15px;
  gap: 6px;
  align-items: center;
  min-width: 0;
  min-height: 38px;
  padding: 6px 10px;
  font: inherit;
  color: var(--mrr-card-foreground);
  text-align: left;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-control-radius);
}

.reader-preset-list button:hover {
  background: var(--mrr-muted);
}

.reader-preset-icon,
.reader-preset-check {
  color: var(--mrr-muted-foreground);
}

.reader-preset-check {
  visibility: hidden;
}

.reader-preset-list button[aria-pressed="true"] {
  color: var(--mrr-primary);
  background: var(--mrr-muted);
  border-color: var(--mrr-primary);
}

.reader-preset-list button[aria-pressed="true"] .reader-preset-icon,
.reader-preset-list button[aria-pressed="true"] .reader-preset-check {
  visibility: visible;
  color: var(--mrr-primary);
}

.reader-custom-list {
  display: grid;
  min-width: 0;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-card);
}

.reader-custom-row {
  position: relative;
  display: grid;
  grid-template-columns: 14px minmax(0, 1fr) 56px;
  gap: 6px;
  align-items: center;
  min-width: 0;
  min-height: var(--reader-editor-row-height);
  padding-inline: var(--reader-editor-inset);
}

.reader-custom-row:first-child {
  border-top-left-radius: var(--mrr-radius-card);
  border-top-right-radius: var(--mrr-radius-card);
}

.reader-custom-row:last-child {
  border-bottom-right-radius: var(--mrr-radius-card);
  border-bottom-left-radius: var(--mrr-radius-card);
}

.reader-custom-row:hover,
.reader-custom-row:focus-within {
  background: var(--mrr-navigation-rail-hover);
}

@supports (background: color-mix(in srgb, white, black)) {
  .reader-custom-row:hover,
  .reader-custom-row:focus-within {
    background: color-mix(in srgb, var(--mrr-muted) 94%, var(--mrr-card-foreground));
  }
}

.reader-custom-row.is-dragging {
  opacity: 0.55;
}

.reader-custom-row.is-drop-before {
  box-shadow: inset 0 2px var(--mrr-primary);
}

.reader-custom-row.is-drop-after {
  box-shadow: inset 0 -2px var(--mrr-primary);
}

.reader-custom-row :deep(.el-checkbox) {
  min-width: 0;
  height: var(--reader-editor-row-height);
  margin: 0;
  color: var(--mrr-card-foreground);
}

.reader-custom-row :deep(.el-checkbox__label),
.reader-custom-row :deep(.el-checkbox__input.is-checked + .el-checkbox__label) {
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: var(--mrr-font-size-sm);
  font-weight: 400;
  color: var(--mrr-card-foreground);
  white-space: nowrap;
}

.reader-custom-order {
  display: flex;
  gap: 2px;
  align-items: center;
}

.reader-custom-row button {
  display: grid;
  flex: none;
  place-items: center;
  width: 27px;
  height: 28px;
  padding: 0;
  color: var(--mrr-muted-foreground);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
}

.reader-custom-row button:hover:not(:disabled) {
  color: var(--mrr-card-foreground);
  background: var(--mrr-card);
}

.reader-custom-row button:disabled {
  cursor: default;
  opacity: 0.3;
}

.reader-custom-row button:focus-visible,
.reader-preset-list button:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.reader-custom-grip,
.reader-custom-grip-spacer {
  width: 14px;
  color: var(--mrr-muted-foreground);
}

.reader-custom-grip {
  cursor: grab;
}

.reader-custom-empty {
  padding: 10px var(--reader-editor-inset);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.reader-custom-footer {
  display: flex;
  flex: none;
  gap: 8px;
  justify-content: flex-end;
  padding: 8px 2px 2px;
  border-top: 1px solid var(--mrr-border);
}

.reader-custom-footer :deep(.el-button) {
  margin: 0;
}
</style>
