<script setup lang="ts">
import type { ToolbarItemId } from '../utils/toolbar-registry'
import { ChevronDown, ChevronUp, GripVertical } from 'lucide-vue-next'
import { ref } from 'vue'
import { normalizeToolbarItems, reorderToolbarItems, TOOLBAR_ITEMS, TOOLBAR_PRESETS } from '../utils/toolbar-registry'

const props = defineProps<{ items: ToolbarItemId[], hideHeading?: boolean, hideFooter?: boolean }>()
const emit = defineEmits<{ apply: [items: ToolbarItemId[]], cancel: [] }>()
const draft = ref<ToolbarItemId[]>([...props.items])
const dragged = ref<ToolbarItemId | null>(null)
function toggleItem(id: ToolbarItemId, checked: boolean) {
  draft.value = checked ? [...draft.value, id] : draft.value.filter(item => item !== id)
}
function moveItem(id: ToolbarItemId, delta: number) {
  const index = draft.value.indexOf(id)
  draft.value = reorderToolbarItems(draft.value, index, index + delta)
}
function dropItem(id: ToolbarItemId) {
  if (dragged.value) { draft.value = reorderToolbarItems(draft.value, draft.value.indexOf(dragged.value), draft.value.indexOf(id)) }
  dragged.value = null
}
function applyCustomize() { emit('apply', normalizeToolbarItems(draft.value)) }
defineExpose({ applyCustomize })
</script>

<template>
  <div class="reader-toolbar-editor">
    <header class="reader-custom-header">
      <strong v-if="!props.hideHeading">自定义工具栏</strong>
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
.reader-toolbar-editor { display: flex; flex-direction: column; min-height: 0; }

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

.reader-custom-row button:hover,
.reader-preset-list button:hover { background: var(--mrr-control-bg-hover); }
</style>
