<script setup lang="ts">
import type { createWheelTurnGate, ReaderViewportSession } from '../utils/reader-viewport'
import { ElImageViewer } from 'element-plus'
import { ref, watch } from 'vue'
import { Z_INDEX } from '@/constants/z-index'
import FloatingViewerToolbar from './FloatingViewerToolbar.vue'
import LongImageReader from './LongImageReader.vue'
import PreviewViewerToolbar from './PreviewViewerToolbar.vue'
import ReaderDisplayTools from './ReaderDisplayTools.vue'
import 'element-plus/es/components/image-viewer/style/css'

const props = defineProps<{
  urls: string[]
  index: number
  isLong: boolean
  session: ReaderViewportSession
  wheelGate: ReturnType<typeof createWheelTurnGate>
}>()
const emit = defineEmits<{ close: [], switch: [index: number], navigate: [delta: number] }>()
const nativeViewer = ref<{ setActiveItem: (index: number) => void } | null>(null)
const useLongViewer = ref(true)
const retryVersion = ref(0)
const adjustmentsOpen = ref(false)
const magnifier = ref(false)
const enhanced = ref(false)
watch(() => props.urls[props.index], () => {
  adjustmentsOpen.value = false
  magnifier.value = false
  enhanced.value = false
})
function setActiveItem(index: number) {
  if (index >= 0 && index < props.urls.length) { nativeViewer.value?.setActiveItem(index) }
}
defineExpose({ setActiveItem })
</script>

<template>
  <ElImageViewer
    :key="retryVersion"
    ref="nativeViewer"
    :url-list="props.urls"
    :initial-index="props.index"
    :infinite="false"
    hide-on-click-modal
    :z-index="Z_INDEX.viewer"
    teleported
    @close="emit('close')"
    @switch="emit('switch', $event)"
  >
    <template #toolbar="{ actions, reset, activeIndex, setActiveItem: seek }">
      <FloatingViewerToolbar @collapse="$event && (adjustmentsOpen = false)">
        <div class="viewer-business-group">
          <slot name="business" />
        </div>
        <i class="el-image-viewer__actions__divider" aria-hidden="true" />
        <el-button v-if="props.isLong" size="small" @click="useLongViewer = !useLongViewer">
          {{ useLongViewer ? '普通预览' : '长图阅读' }}
        </el-button>
        <PreviewViewerToolbar
          v-if="!props.isLong || !useLongViewer"
          :actions="actions"
          :reset="reset"
          :active-index="activeIndex"
          :total="props.urls.length"
          @seek="seek"
        />
        <template v-else>
          <PreviewViewerToolbar
            navigation-only
            :actions="actions"
            :reset="reset"
            :active-index="activeIndex"
            :total="props.urls.length"
            @seek="seek"
          />
        </template>
        <el-button size="small" :aria-pressed="magnifier" @keydown.space.stop @keydown.enter.stop @click="magnifier = !magnifier">
          放大镜
        </el-button>
        <el-button size="small" :aria-expanded="adjustmentsOpen" @keydown.space.stop @keydown.enter.stop @click="adjustmentsOpen = !adjustmentsOpen">
          图像增强<span v-if="enhanced"> · 已启用</span>
        </el-button>
      </FloatingViewerToolbar>
    </template>
    <template #viewer-error>
      <div class="archive-viewer-error">
        <span>影像加载失败</span>
        <el-button @click="retryVersion++">
          重试当前影像
        </el-button>
      </div>
    </template>
    <LongImageReader
      v-if="props.isLong && useLongViewer"
      :key="props.urls[props.index]"
      class="fullscreen-long-reader"
      :src="props.urls[props.index]"
      :alt="`第 ${props.index + 1} 张长图影像`"
      :session="props.session"
      :wheel-gate="props.wheelGate"
      :can-previous="props.index > 0"
      :can-next="props.index < props.urls.length - 1"
      @navigate="emit('navigate', $event)"
    />
    <ReaderDisplayTools
      :src="props.urls[props.index] || ''"
      :open="adjustmentsOpen"
      :magnifier="magnifier"
      @close="adjustmentsOpen = false"
      @changed="enhanced = $event"
    />
  </ElImageViewer>
</template>

<style scoped>
.archive-viewer-error {
  display: grid;
  gap: 12px;
  padding: 20px;
  pointer-events: auto;
  background: var(--surface);
  border-radius: var(--mrr-radius-md);
}
</style>
