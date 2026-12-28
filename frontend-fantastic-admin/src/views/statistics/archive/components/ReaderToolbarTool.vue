<script setup lang="ts">
import type { Component } from 'vue'
import type { ToolbarItemId } from '../utils/toolbar-registry'
import { Check, Fullscreen as FitWindow, Image, Printer, RotateCcw, RotateCw, Scaling, ScanSearch, SlidersHorizontal, ZoomIn, ZoomOut } from 'lucide-vue-next'
import { computed } from 'vue'
import { toolbarItemSize } from '../utils/toolbar-registry'

export type ToolCommand = 'zoomIn' | 'zoomOut' | 'fit' | 'anticlockwise' | 'clockwise' | 'magnifier' | 'enhance' | 'mode' | 'original' | 'printPage'
const props = defineProps<{
  showTypeCode?: boolean
  inline?: boolean
  ready?: boolean
  pagePrint?: 'enabled' | 'disabled'
  canZoomIn?: boolean
  canZoomOut?: boolean
  id: ToolbarItemId
  menu?: boolean
  vertical?: boolean
  longMode: boolean
  isLong: boolean
  original: boolean
  magnifier: boolean
  enhanced: boolean
  adjustmentsOpen: boolean
}>()
const emit = defineEmits<{ command: [command: ToolCommand, event: MouseEvent] }>()
const slotSize = computed(() => toolbarItemSize(props.id, props.vertical ? 'vertical' : 'horizontal', props.showTypeCode))
const commands = computed<{ id: ToolCommand, label: string, icon: Component, disabled?: boolean, pressed?: boolean, expanded?: boolean }[]>(() => {
  switch (props.id) {
    case 'zoom': return [
      { id: 'zoomOut' as const, label: props.inline ? '缩小影像' : '缩小', icon: ZoomOut, disabled: props.inline && (!props.ready || !props.canZoomOut) },
      { id: 'zoomIn' as const, label: props.inline ? '放大影像' : '放大', icon: ZoomIn, disabled: props.inline && (!props.ready || !props.canZoomIn) },
    ]
    case 'fit': {
      const fit = props.inline || props.original
      return [{ id: 'fit' as const, label: fit ? '适应窗口' : '按原始尺寸查看', icon: fit ? FitWindow : Scaling, disabled: props.inline && !props.ready }]
    }
    case 'printPage': return [{ id: 'printPage' as const, label: '打印本页', icon: Printer, disabled: !props.ready || props.pagePrint !== 'enabled' }]
    case 'rotate': return [
      { id: 'anticlockwise' as const, label: props.inline ? '向左旋转（全屏可用）' : '向左旋转', icon: RotateCcw, disabled: props.longMode || props.inline },
      { id: 'clockwise' as const, label: props.inline ? '向右旋转（全屏可用）' : '向右旋转', icon: RotateCw, disabled: props.longMode || props.inline },
    ]
    case 'magnifier': return [{ id: 'magnifier' as const, label: '放大镜', icon: ScanSearch, disabled: props.inline && !props.ready, pressed: props.magnifier }]
    case 'enhance': return [{ id: 'enhance' as const, label: '图像增强', icon: SlidersHorizontal, disabled: props.inline && !props.ready, pressed: props.enhanced, expanded: props.adjustmentsOpen }]
    case 'mode': return [{ id: 'mode' as const, label: props.inline ? '长图模式（全屏可用）' : props.longMode ? '普通预览' : '长图阅读', icon: Image, disabled: props.inline || !props.isLong }]
    default: return []
  }
})
</script>

<template>
  <div class="reader-tool-item" :class="{ 'reader-tool-item--menu': props.menu, 'reader-tool-item--vertical': props.vertical && !props.menu }" :data-tool-id="props.id" :style="{ '--tool-slot': `${slotSize}px` }">
    <slot v-if="props.id === 'category' || props.id === 'selection'" name="business" :item="props.id" :compact="!!props.vertical && !props.menu" :menu="!!props.menu" />
    <template v-else>
      <button v-for="command in commands" :key="command.id" type="button" class="viewer-action reader-tool-command" :disabled="command.disabled" :title="command.label" :aria-label="command.label" :aria-pressed="command.pressed" :aria-expanded="command.expanded" @keydown.space.stop @keydown.enter.stop @click="emit('command', command.id, $event)">
        <component :is="command.icon" :size="props.menu ? 16 : 18" />
        <span v-if="props.menu">{{ command.label }}</span>
        <Check v-if="props.menu && command.pressed" class="reader-tool-menu-check" :size="15" aria-hidden="true" />
        <i v-else-if="command.pressed" class="reader-tool-active-dot" aria-hidden="true" />
      </button>
    </template>
  </div>
</template>

<style scoped>
.reader-tool-item {
  display: flex;
  flex: none;
  gap: 4px;
  align-items: center;
  justify-content: center;
  width: var(--tool-slot);
  min-width: 0;
  height: 32px;
}

.reader-tool-item--vertical {
  flex-direction: column;
  width: 32px;
  height: var(--tool-slot);
}

.reader-tool-item--menu {
  flex-direction: column;
  align-items: stretch;
  width: 100%;
  height: auto;
}

.reader-tool-item--menu .reader-tool-command {
  justify-content: flex-start;
  width: 100%;
  padding-inline: 8px;
  font-size: var(--mrr-font-size-sm);
}

.reader-tool-command {
  position: relative;
  gap: 8px;
}

.reader-tool-menu-check {
  flex: none;
  margin-left: auto;
  color: var(--mrr-primary);
}

.reader-tool-active-dot {
  position: absolute;
  top: 3px;
  right: 3px;
  width: 5px;
  height: 5px;
  background: var(--mrr-primary);
  border-radius: 50%;
}
</style>
