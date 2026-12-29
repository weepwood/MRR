<script setup lang="ts">
import type { ArchiveTypeDisplayMode } from '../composables/useArchiveLocalPreferences'
import type { TypeStatItem } from '../types'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'

defineOptions({ name: 'TypeFilterBar' })

const props = defineProps<{
  typeStats: TypeStatItem[]
  totalCount: number
  selectionDisabled?: boolean
  hideSelection?: boolean
  switching?: boolean
  allSelected: boolean
  allIndeterminate: boolean
  isTypeSelected: (type: number) => boolean
  isTypeIndeterminate: (type: number) => boolean
}>()

const emit = defineEmits<{
  selectType: [value: number | 'all']
  toggleAllSelection: []
  toggleTypeSelection: [type: number]
}>()

const panel = ref<HTMLElement>()
const reservedHeight = ref<string>()
// 外调只呈现有影像的分类，重验时保留原面板高度，不缓存上一份病案的类型或张数。
watch(() => props.switching, (pending) => {
  reservedHeight.value = pending && props.hideSelection && panel.value ? `${panel.value.offsetHeight}px` : undefined
})

const selectedType = defineModel<number | 'all'>('selectedType', { default: 'all' })
const displayMode = defineModel<ArchiveTypeDisplayMode>('displayMode', { default: 'double-column' })

function onSelect(value: number | 'all', event: MouseEvent) {
  selectedType.value = value
  emit('selectType', value)
  restoreReaderFocusAfterPointer(event)
}

function onSelection(value: number | 'all') {
  if (value === 'all') {
    emit('toggleAllSelection')
  }
  else {
    emit('toggleTypeSelection', value)
  }
}
</script>

<template>
  <div ref="panel" class="type-bar" :aria-busy="props.switching" :style="{ minHeight: reservedHeight }">
    <div class="type-tabs" :class="{ 'type-tabs--single-column': displayMode === 'single-column' }">
      <div class="type-tab-entry" :class="{ active: selectedType === 'all' }">
        <el-checkbox
          v-if="!props.hideSelection"
          :model-value="props.allSelected"
          :indeterminate="props.allIndeterminate"
          :disabled="props.selectionDisabled || props.totalCount === 0"
          aria-label="选择全部病案"
          @change="onSelection('all')"
        />
        <button type="button" class="type-tab" :disabled="props.switching" :aria-pressed="selectedType === 'all'" @click="onSelect('all', $event)">
          <span class="type-tab-label">全部</span>
          <span class="type-count">{{ props.switching ? '—' : props.totalCount }}</span>
        </button>
      </div>
      <div
        v-for="item in props.typeStats"
        :key="item.value"
        class="type-tab-entry"
        :class="{ active: selectedType === item.value, disabled: item.count === 0 }"
      >
        <el-checkbox
          v-if="!props.hideSelection"
          :model-value="props.isTypeSelected(item.value)"
          :indeterminate="props.isTypeIndeterminate(item.value)"
          :disabled="props.selectionDisabled || item.count === 0"
          :aria-label="`选择${item.label}病案`"
          @change="onSelection(item.value)"
        />
        <button
          type="button"
          class="type-tab"
          :aria-pressed="selectedType === item.value"
          :disabled="item.count === 0"
          :title="item.label"
          @click="onSelect(item.value, $event)"
        >
          <span class="type-tab-label">{{ item.label }}</span>
          <span v-if="item.count" class="type-count">{{ item.count }}</span>
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.type-bar {
  padding: var(--mrr-space-3);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.type-tabs {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 3px;
}

.type-tabs--single-column {
  grid-template-columns: 1fr;
}

.type-tab-entry {
  display: flex;
  gap: var(--mrr-space-1);
  align-items: center;
  min-width: 0;
  padding: 0 var(--mrr-space-2);
  color: var(--mrr-muted-foreground);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--mrr-radius-md);
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.type-tab {
  display: inline-flex;
  flex: 1;
  gap: var(--mrr-space-1);
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  min-height: calc(var(--mrr-control-height) - 2px);
  padding: 0;
  font-size: var(--mrr-font-size-sm);
  color: inherit;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-sm);
}

.type-tab-label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.type-tab-entry :deep(.el-checkbox__inner) {
  border-radius: var(--mrr-control-radius);
}

.type-tab-entry :deep(.el-checkbox) {
  flex: none;
  height: auto;
  margin: 0;
}

.type-tab-entry.active {
  font-weight: var(--mrr-font-weight-label);
  color: var(--mrr-navigation-active-foreground);
  background: var(--mrr-navigation-active);
  border-color: var(--mrr-navigation-active-border);
}

.type-tab:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}

.type-tab-entry:hover:not(.disabled):not(.active) {
  background: var(--mrr-navigation-hover);
}

.type-tab-entry.disabled {
  opacity: 0.4;
}

.type-tab:disabled {
  cursor: not-allowed;
}

.type-count {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  font-size: var(--mrr-font-size-xs);
  font-weight: var(--mrr-font-weight-label);
  font-variant-numeric: tabular-nums;
  color: var(--text-tertiary);
  background: var(--surface-alt);
  border-radius: var(--mrr-radius-pill);
}
</style>
