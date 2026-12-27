<script setup lang="ts">
import type { TabsInstance } from 'element-plus'
import { useResizeObserver, useScroll } from '@vueuse/core'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useSlidingIndicator } from '@/composables/useSlidingIndicator'
import { handleContentTabKey } from '@/utils/segmented-tabs'

const props = defineProps<{ label?: string, sticky?: boolean }>()
const model = defineModel<string | number>({ required: true })
const tabs = ref<TabsInstance>()
const tabList = computed(() => tabs.value?.tabNavRef?.tabListRef as HTMLElement | undefined)
const viewport = computed(() => tabList.value?.closest<HTMLElement>('.el-tabs__nav-wrap'))
const { arrivedState, measure } = useScroll(viewport)

function selectedTab(track: HTMLElement) {
  return track.querySelector<HTMLElement>('.el-tabs__item.is-active[aria-selected="true"]')
    ?? track.querySelector<HTMLElement>('.el-tabs__item.is-active')
}

const { refresh } = useSlidingIndicator(() => tabList.value, selectedTab)
let alignedLeft = 0

// 分段样式使用原生横向滚动，不使用 Element Plus 的轨道位移。
// 仅修正页签栏自身，不让粘性标题带着整页或抽屉上下跳动。
function revealSelection() {
  const wrap = viewport.value
  const active = tabList.value && selectedTab(tabList.value)
  if (!wrap?.clientWidth || !active?.offsetWidth) { return }
  const bounds = wrap.getBoundingClientRect()
  const item = active.getBoundingClientRect()
  const fade = Number.parseFloat(getComputedStyle(wrap).getPropertyValue('--mrr-space-3')) || 0
  const inset = Math.min(fade, Math.max(0, (bounds.width - item.width) / 2))
  const start = item.left - bounds.left - inset
  const end = item.right - bounds.right + inset
  if (start < 0) { wrap.scrollLeft += start }
  else if (end > 0) { wrap.scrollLeft += end }
  alignedLeft = wrap.scrollLeft
  measure()
}

useResizeObserver([viewport, tabList], () => {
  const wrap = viewport.value
  if (!wrap?.clientWidth) { return }
  // 窗口变宽会由浏览器收窄可滚范围。除此以外的位置变化来自手动浏览，
  // 后续尺寸通知只更新边缘提示，等用户选中另一项再接管滚动。
  const limit = Math.max(0, wrap.scrollWidth - wrap.clientWidth)
  if (Math.abs(wrap.scrollLeft - Math.min(alignedLeft, limit)) > 1) {
    measure()
    return
  }
  revealSelection()
})
watch(model, () => {
  refresh(true)
  void nextTick(revealSelection)
}, { flush: 'post' })
onMounted(() => {
  if (props.label) { tabList.value?.setAttribute('aria-label', props.label) }
  refresh(false)
  revealSelection()
})
</script>

<template>
  <el-tabs
    ref="tabs" v-model="model"
    class="mrr-segmented-tabs" :class="{ 'mrr-segmented-tabs--sticky': sticky }"
    :data-mask-start="!arrivedState.left" :data-mask-end="!arrivedState.right"
    @keydown="handleContentTabKey"
  >
    <slot />
  </el-tabs>
</template>
