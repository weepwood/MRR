<script setup lang="ts">
import type { TabsInstance } from 'element-plus'
import { onMounted, ref, watch } from 'vue'
import { useSlidingIndicator } from '@/composables/useSlidingIndicator'
import { handleContentTabKey } from '@/utils/segmented-tabs'

const props = defineProps<{ label?: string, sticky?: boolean }>()
const model = defineModel<string | number>({ required: true })
const tabs = ref<TabsInstance>()
const getTabList = () => tabs.value?.tabNavRef?.tabListRef as HTMLElement | undefined
const { refresh } = useSlidingIndicator(
  getTabList,
  track => track.querySelector<HTMLElement>('.el-tabs__item.is-active[aria-selected="true"]')
    ?? track.querySelector<HTMLElement>('.el-tabs__item.is-active'),
)
watch(model, () => { void refresh(true) }, { flush: 'post' })
onMounted(() => {
  if (props.label) { getTabList()?.setAttribute('aria-label', props.label) }
  void refresh(false)
})
</script>

<template>
  <el-tabs ref="tabs" v-model="model" class="mrr-segmented-tabs" :class="{ 'mrr-segmented-tabs--sticky': sticky }" @keydown="handleContentTabKey">
    <slot />
  </el-tabs>
</template>
