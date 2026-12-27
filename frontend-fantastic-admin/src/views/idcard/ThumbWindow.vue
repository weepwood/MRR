<script setup lang="ts" generic="T">
import { useVirtualList } from '@vueuse/core'
import { computed, nextTick, onMounted, watch } from 'vue'
import { isMotionEnabled } from '@/utils/motion-preference'

const props = defineProps<{ items: T[], selected: number, mode: 'icons' | 'details' }>()
// 父级按模式重建窗口，确保虚拟步长与实际行高同步。
const step = props.mode === 'icons' ? 208 : 56
const virtualized = computed(() => props.items.length >= 100)
const source = computed(() => virtualized.value ? props.items : [])
const { list, wrapperProps, containerProps } = useVirtualList(source, { itemHeight: step, overscan: 4 })
const { ref: container, onScroll } = containerProps
const rows = computed(() => virtualized.value ? list.value : props.items.map((data, index) => ({ data, index })))

function reveal(index: number, focus = false) {
  const root = container.value
  if (!root || index < 0 || index >= props.items.length) { return }
  const find = () => root.querySelector<HTMLElement>(`[data-index="${index}"]`)
  if (virtualized.value) {
    root.scrollTop = Math.max(0, index * step - (root.clientHeight - step) / 2)
    onScroll()
  }
  else {
    const item = find()
    if (item && root.scrollHeight > root.clientHeight) {
      const top = item.offsetTop - (root.clientHeight - item.clientHeight) / 2
      root.scrollTo({ top: Math.max(0, top), behavior: isMotionEnabled() ? 'smooth' : 'auto' })
    }
  }
  if (focus) {
    nextTick(() => find()?.focus({ preventScroll: true }))
  }
}

onMounted(() => reveal(props.selected))
watch(() => props.items, () => {
  if (container.value) { container.value.scrollTop = 0 }
  onScroll()
}, { flush: 'post' })

defineExpose({ reveal, containsFocus: () => container.value?.contains(document.activeElement) })
</script>

<template>
  <div ref="container" class="thumbs" @scroll.passive="onScroll">
    <div class="thumb-window" :class="{ 'is-virtual': virtualized }" :style="virtualized ? { ...wrapperProps.style, '--thumb-step': `${step}px` } : undefined">
      <slot :rows="rows" />
    </div>
  </div>
</template>

<style scoped>
.thumbs {
  position: relative;
  overflow-anchor: none;
}

.thumb-window {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-2);
  align-content: start;
}

.is-virtual {
  grid-auto-rows: calc(var(--thumb-step) - var(--mrr-space-2));
}
</style>
