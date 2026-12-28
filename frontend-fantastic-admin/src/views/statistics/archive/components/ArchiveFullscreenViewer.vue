<script setup lang="ts">
import type { createWheelTurnGate, ReaderViewportSession } from '../utils/reader-viewport'
import type { ToolCommand } from './ReaderToolbarTool.vue'
import { useEventListener } from '@vueuse/core'
import { ElImageViewer } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { Z_INDEX } from '@/constants/z-index'
import { isLoadedImage } from '../utils/image-geometry'
import { focusReadingSurface } from '../utils/reader-focus'
import { READER_PREFERENCES_CHANGED, readingSettingsOpen, readReaderPreferences, writeReaderPreferences } from '../utils/reader-settings'
import FloatingViewerToolbar from './FloatingViewerToolbar.vue'
import LongImageReader from './LongImageReader.vue'
import PreviewViewerToolbar from './PreviewViewerToolbar.vue'
import ReaderDisplayTools from './ReaderDisplayTools.vue'
import 'element-plus/es/components/image-viewer/style/css'

const props = defineProps<{
  showTypeCode?: boolean
  urls: string[]
  index: number
  isLong: boolean
  session: ReaderViewportSession
  wheelGate: ReturnType<typeof createWheelTurnGate>
}>()
const emit = defineEmits<{ close: [], switch: [index: number], navigate: [delta: number] }>()
const nativeViewer = ref<{ setActiveItem: (index: number) => void } | null>(null)
// Whole-image preview is the safe default: geometry alone cannot determine
// whether a scanned report should be read as a scrollable strip.
const autoLong = ref(readReaderPreferences().autoLong)
const pageMode = ref<boolean | null>(null)
function syncReaderPreferences(event: Event) {
  const value = (event as CustomEvent<{ autoLong?: boolean }>).detail?.autoLong
  if (value !== undefined) { autoLong.value = value; pageMode.value = null }
}
onMounted(() => window.addEventListener(READER_PREFERENCES_CHANGED, syncReaderPreferences))
onBeforeUnmount(() => window.removeEventListener(READER_PREFERENCES_CHANGED, syncReaderPreferences))
function toggleAutoLong() { writeReaderPreferences({ autoLong: !autoLong.value }) }
const adjustmentsOpen = ref(false)
const magnifier = ref(false)
const enhanced = ref(false)
const nativeOriginal = ref(false)
const longReader = ref<InstanceType<typeof LongImageReader> | null>(null)
const longMode = computed(() => props.isLong && (pageMode.value ?? autoLong.value))
const original = computed(() => longMode.value ? !!longReader.value?.original : nativeOriginal.value)
// ElImageViewer 只抛出 error。在本查看器的画布捕获 load，避免额外请求和后台原图串页。
const displayTools = ref<InstanceType<typeof ReaderDisplayTools> | null>(null)
const host = computed(() => (displayTools.value?.$el as HTMLElement | undefined)?.closest<HTMLElement>('.el-image-viewer__wrapper'))
const canvas = computed(() => host.value?.querySelector<HTMLElement>('.el-image-viewer__canvas'))
const nativeImage = shallowRef<HTMLImageElement | null>(null)
useEventListener(canvas, 'load', (event) => {
  const image = event.target
  if (image instanceof HTMLImageElement && isLoadedImage(image, props.urls[props.index])) {
    nativeImage.value = image
    nativeOriginal.value = image.style.maxHeight !== '100%'
  }
}, true)
const ready = computed(() => longMode.value
  ? longReader.value?.isReadyFor(props.urls[props.index]) === true
  : isLoadedImage(nativeImage.value, props.urls[props.index]))

function isReadyFor(src: string, index: number) {
  return index === props.index && src === props.urls[index] && ready.value
}

function retryImage() {
  // 同一索引会让查看器清除错误并重新创建图片，保留焦点陷阱和当前工具栏。
  if (host.value) { focusReadingSurface(host.value) }
  setActiveItem(props.index)
}

function command(id: ToolCommand, actions: (action: 'zoomIn' | 'zoomOut' | 'anticlockwise' | 'clockwise') => void, reset: () => void) {
  if (!ready.value) { return }
  switch (id) {
    case 'zoomIn':
    case 'zoomOut':
      if (longMode.value) { void longReader.value?.changeZoom(id === 'zoomIn' ? 1.2 : 1 / 1.2) }
      else { actions(id) }
      break
    case 'fit':
      if (longMode.value) { longReader.value?.reset(!original.value) }
      else {
        reset()
        void nextTick(() => {
          if (nativeImage.value) { nativeOriginal.value = nativeImage.value.style.maxHeight !== '100%' }
        })
      }
      break
    case 'clockwise':
    case 'anticlockwise':
      if (!longMode.value) { actions(id) }
      break
    case 'mode':
      if (props.isLong) { pageMode.value = !longMode.value }
      break
    case 'magnifier': magnifier.value = !magnifier.value; break
    case 'enhance': adjustmentsOpen.value = !adjustmentsOpen.value; break
  }
}
watch(() => props.urls[props.index], () => {
  nativeImage.value = null
  pageMode.value = null
  adjustmentsOpen.value = false
  magnifier.value = false
  enhanced.value = false
})
function setActiveItem(index: number) {
  if (index >= 0 && index < props.urls.length) { nativeViewer.value?.setActiveItem(index) }
}
defineExpose({ setActiveItem, isReadyFor })
</script>

<template>
  <ElImageViewer
    ref="nativeViewer"
    :url-list="props.urls"
    :initial-index="props.index"
    :infinite="false"
    :close-on-press-escape="!readingSettingsOpen"
    hide-on-click-modal
    :z-index="Z_INDEX.viewer"
    teleported
    @error="nativeImage = null"
    @close="emit('close')"
    @switch="emit('switch', $event)"
  >
    <template #toolbar="{ actions, reset, activeIndex, setActiveItem: seek }">
      <FloatingViewerToolbar v-slot="{ direction, collapsed, resetPosition, toggleDirection, toggleCollapsed }" @collapse="$event && (adjustmentsOpen = false)">
        <PreviewViewerToolbar
          :show-type-code="props.showTypeCode"
          :direction="direction"
          :collapsed="collapsed"
          :auto-long="autoLong"
          :active-index="activeIndex"
          :ready="ready && activeIndex === props.index"
          :total="props.urls.length"
          :is-long="props.isLong"
          :long-mode="longMode"
          :original="original"
          :magnifier="magnifier"
          :enhanced="enhanced"
          :adjustments-open="adjustmentsOpen"
          @seek="seek"
          @command="id => command(id, actions, reset)"
          @reset-position="resetPosition"
          @toggle-direction="toggleDirection"
          @toggle-collapsed="toggleCollapsed"
          @toggle-auto-long="toggleAutoLong"
          @open-more="adjustmentsOpen = false"
        >
          <template #business="slotProps">
            <slot name="business" v-bind="slotProps" :ready="ready && activeIndex === props.index" />
          </template>
        </PreviewViewerToolbar>
      </FloatingViewerToolbar>
    </template>
    <template #viewer-error>
      <div class="archive-viewer-error">
        <span>影像加载失败</span>
        <el-button @click="retryImage" @keydown.space.stop @keydown.enter.stop>
          重试当前影像
        </el-button>
      </div>
    </template>
    <LongImageReader
      v-if="longMode"
      ref="longReader"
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
      ref="displayTools"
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
  position: relative;
  display: grid;
  gap: 12px;
  padding: 20px;
  pointer-events: auto;
  background: var(--surface);
  border-radius: var(--mrr-radius-md);
}
</style>
