<script setup lang="ts">
import type { ArchiveFitMode } from '../composables/useArchiveLocalPreferences'
import type { SelectionIntent } from '../composables/useSelection'
import type { GalleryImage } from '../types'
import type { ImageShape } from '../utils/image-geometry'
import type { ReaderViewportSession, ViewportNavigation } from '../utils/reader-viewport'
import type { ToolCommand } from './ReaderToolbarTool.vue'
import type { ArchivePreviewMode } from '@/utils/system-settings'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { useAdjacentImagePreload } from '../composables/useAdjacentImagePreload'
import { useImageResourceWindow } from '../composables/useImageResourceWindow'
import { useViewerImageShape } from '../composables/useViewerImageShape'
import { classifyImage, isLongImage } from '../utils/image-geometry'
import { focusReadingSurface } from '../utils/reader-focus'
import { readReaderPreferences } from '../utils/reader-settings'
import { createWheelTurnGate } from '../utils/reader-viewport'
import { suppressFocusSelect } from '../utils/viewer-close-focus-guard'
import ArchiveEmptyIllustration from './ArchiveEmptyIllustration.vue'
import ArchiveFullscreenViewer from './ArchiveFullscreenViewer.vue'
import FloatingViewerToolbar from './FloatingViewerToolbar.vue'
import LongImageReader from './LongImageReader.vue'
import PreviewActionBar from './PreviewActionBar.vue'
import PreviewViewerToolbar from './PreviewViewerToolbar.vue'
import ReaderDisplayTools from './ReaderDisplayTools.vue'

defineOptions({ name: 'PreviewPanel' })

const props = withDefaults(defineProps<{
  image: GalleryImage | null
  previewList: string[]
  index: number
  total: number
  isSelected: boolean
  showSelectionStatus?: boolean
  savingType?: boolean
  loading?: boolean
  fitMode?: ArchiveFitMode
  previewScale?: number
  emptyDescription?: string
  emptyKind?: 'loading' | 'filtered' | 'empty' | 'error' | 'idle'
  showTypeCode?: boolean
}>(), {
  showTypeCode: false,
  savingType: false,
  showSelectionStatus: true,
  loading: false,
  fitMode: 'height',
  previewScale: 100,
  emptyDescription: '请选择影像',
})

const emit = defineEmits<{
  toggle: [intent?: SelectionIntent]
  saveType: [image: GalleryImage, type: number]
  navigate: [delta: number]
  select: [index: number]
  viewport: [value: ViewportNavigation | null]
}>()

const displayMode = defineModel<ArchivePreviewMode>('displayMode', { default: 'single' })
const panelRoot = ref<HTMLElement | null>(null)
const previewScroller = ref<HTMLElement | null>(null)
const pageRefs = ref<(HTMLElement | null)[]>([])
function setPageRef(index: number, element: Element | ComponentPublicInstance | null) {
  pageRefs.value[index] = element instanceof HTMLElement ? element : null
}
const pageRatios = ref<Record<string, number>>({})
const readyUrl = ref('')
const shouldMountPage = useImageResourceWindow(previewScroller, () => props.previewList.length >= 100, '.continuous-page', '600px 0px')
function pageSizeStyle(url: string) {
  if (props.previewList.length < 100) { return undefined }
  return { '--reader-page-ratio': String(pageRatios.value[url] || 0.75), '--reader-page-padding': `${100 / (pageRatios.value[url] || 0.75)}%` }
}
const failedImageUrls = ref<Set<string>>(new Set())
const isImageViewerOpen = ref(false)
const imageViewerIndex = ref(0)
const shapes = ref<Record<string, ImageShape>>({})
const knownShapes = new Set<string>()
const viewerLongReader = computed(() => isLongImage(shapes.value[props.previewList[imageViewerIndex.value]] || 'normal'))
const viewportSession: ReaderViewportSession = new Map()
const wheelGate = createWheelTurnGate()
const inlineReader = ref<InstanceType<typeof LongImageReader> | null>(null)
const inlineMagnifier = ref(false)
const inlineEnhanced = ref(false)
const inlineAdjustments = ref(false)
function inlineCommand(id: ToolCommand) {
  const reader = inlineReader.value
  switch (id) {
    case 'zoomIn': void reader?.changeZoom(1.2); break
    case 'zoomOut': void reader?.changeZoom(1 / 1.2); break
    case 'fit': reader?.reset(); break
    case 'original': reader?.reset(true); break
    case 'magnifier': inlineMagnifier.value = !inlineMagnifier.value; break
    case 'enhance': inlineAdjustments.value = !inlineAdjustments.value; break
  }
}
watch(() => props.image?.imageUrl, () => {
  // A keyed image reader is replaced on page turns. Transfer only its own
  // surface focus before unmount; never steal focus from a control or dialog.
  const active = document.activeElement
  if (!isImageViewerOpen.value && active instanceof HTMLElement && active.classList.contains('inline-image-viewport') && panelRoot.value?.contains(active)) {
    if (active.hasAttribute('data-mrr-reader-handoff')) { focusReadingSurface(panelRoot.value) }
    else { panelRoot.value.focus({ preventScroll: true }) }
  }
  inlineMagnifier.value = false
  inlineAdjustments.value = false
  inlineEnhanced.value = false
})
const imageViewerRef = ref<{ setActiveItem: (index: number) => void } | null>(null)
const schedulePreload = useAdjacentImagePreload(
  () => props.previewList,
  () => props.index,
  () => displayMode.value === 'single' && !isImageViewerOpen.value && !!readyUrl.value && readyUrl.value === props.image?.imageUrl,
)

let touchStartX = 0
let scrollFrame: number | null = null
let scrollGeneration = 0
let programmaticTop: number | null = null
/* 滚轮连续触发会一次跳多页：一次手势只允许切换一张（300ms 锁） */
let wheelNavLockUntil = 0
/* Scroll-origin updates never seek back into the reading surface. */
let scrollDrivenIndex: number | null = null

const scrollPreviewStyle = computed(() => ({
  '--scroll-preview-scale': String(props.previewScale / 100),
}))

function recordShape(url: string, shape: ImageShape) {
  knownShapes.add(url)
  if (isLongImage(shape) && shapes.value[url] !== shape) { shapes.value[url] = shape }
}

useViewerImageShape(
  () => isImageViewerOpen.value ? props.previewList[imageViewerIndex.value] : undefined,
  url => knownShapes.has(url),
  recordShape,
)

function navigateLongImage(delta: number) {
  if (Date.now() < wheelNavLockUntil) { return }
  wheelNavLockUntil = Date.now() + 300
  emit('navigate', delta)
}

function handleTouchStart(event: TouchEvent) {
  touchStartX = event.touches[0]?.clientX ?? 0
}

function handleTouchEnd(event: TouchEvent) {
  const endX = event.changedTouches[0]?.clientX ?? touchStartX
  if (Math.abs(endX - touchStartX) < 48) {
    return
  }
  emit('navigate', endX < touchStartX ? 1 : -1)
}

function handlePreviewSwitch(index: number) {
  if (index !== props.index) {
    emit('select', index)
  }
}

function openImageViewer() {
  imageViewerIndex.value = props.index
  inlineAdjustments.value = false
  inlineMagnifier.value = false
  isImageViewerOpen.value = true
}

function closeImageViewer() {
  isImageViewerOpen.value = false
  // focus-trap 释放时会把焦点还原到打开前的卡片并触发 @focus 回选旧图（P1→P5 关闭回跳 P1），
  // 短暂抑制卡片 @focus 的预览切换，让预览停留在关闭时的那张。
  suppressFocusSelect()
}

/* 页面级快捷键（空格开/关全屏）通过 ref 调用 */
function seekViewport(src: string, x: number, y: number) {
  if (displayMode.value === 'single' && !isImageViewerOpen.value && props.image?.imageUrl === src) { inlineReader.value?.seekPoint(x, y) }
}
watch([() => props.image?.imageUrl, displayMode, isImageViewerOpen], () => emit('viewport', null), { flush: 'sync' })
defineExpose({ openImageViewer, closeImageViewer, seekViewport })

function handleImageViewerSwitch(index: number) {
  imageViewerIndex.value = index
  handlePreviewSwitch(index)
}

function cancelScrollFrame() {
  if (scrollFrame !== null) {
    cancelAnimationFrame(scrollFrame)
    scrollFrame = null
  }
}

function syncCurrentPage(index: number) {
  const container = previewScroller.value
  const target = pageRefs.value[index]
  if (!container || !target || !container.contains(target)) {
    return
  }
  cancelScrollFrame()
  const top = container.scrollTop + target.getBoundingClientRect().top
    - container.getBoundingClientRect().top - container.clientTop
    - (container.clientHeight - target.clientHeight) / 2
  // Explicit navigation is a seek, not a sequence of intermediate selections.
  // Only this scroll container moves; never scroll an ancestor page.
  container.scrollTop = Math.max(0, top)
  programmaticTop = container.scrollTop
}

function readVisibleIndex(container: HTMLElement) {
  const center = container.getBoundingClientRect().top + container.clientTop + container.clientHeight / 2
  // Articles are vertically ordered. Find the first bottom edge after the
  // reading line in O(log n), including images taller than the viewport.
  let low = 0
  let high = props.previewList.length - 1
  while (low < high) {
    const middle = Math.floor((low + high) / 2)
    const page = pageRefs.value[middle]
    if (!page) { return null }
    if (page.getBoundingClientRect().bottom < center) { low = middle + 1 }
    else { high = middle }
  }
  const page = pageRefs.value[low]
  if (!page || !container.contains(page)) { return null }
  const previous = pageRefs.value[low - 1]
  // In the inter-page gap, use the nearest edge.
  if (previous && center < page.getBoundingClientRect().top
    && center - previous.getBoundingClientRect().bottom < page.getBoundingClientRect().top - center) {
    return low - 1
  }
  return low
}

function scheduleVisiblePage() {
  const container = previewScroller.value
  // Images can render before patient metadata settles. Do not drop a scroll
  // event on an already rendered list: the parent fences URL updates by lookup
  // generation and image-array identity. List replacement cancels queued frames.
  if (displayMode.value !== 'scroll' || !container || !props.previewList.length || isImageViewerOpen.value || scrollFrame !== null) {
    return
  }
  const generation = scrollGeneration
  scrollFrame = requestAnimationFrame(() => {
    scrollFrame = null
    if (generation !== scrollGeneration || container !== previewScroller.value || displayMode.value !== 'scroll') { return }
    if (programmaticTop !== null && Math.abs(container.scrollTop - programmaticTop) < 1) { return }
    programmaticTop = null
    const index = readVisibleIndex(container)
    if (index !== null && index !== props.index) {
      scrollDrivenIndex = index
      emit('select', index)
    }
  })
}

function imageUnavailable(imageUrl: string | undefined) {
  return !imageUrl || failedImageUrls.value.has(imageUrl)
}

function retryImage(imageUrl: string | undefined) {
  if (!imageUrl) { return }
  const next = new Set(failedImageUrls.value)
  next.delete(imageUrl)
  failedImageUrls.value = next
}

function markImageFailed(imageUrl: string | undefined) {
  if (!imageUrl) {
    return
  }
  const next = new Set(failedImageUrls.value)
  next.add(imageUrl)
  failedImageUrls.value = next
}

/**
 * 图片加载完成打标：直接写目标元素 class，不进响应式状态，
 * 几百张连续页加载不会触发任何组件重渲染。慢速网络下加载占位靠该 class 退场。
 */
function onImgLoad(event: Event) {
  const target = event.target as HTMLImageElement
  if (target.naturalWidth > 0) {
    target.classList.add('is-loaded')
    const shape = classifyImage(target.naturalWidth, target.naturalHeight)
    const url = target.getAttribute('src')
    if (url) {
      recordShape(url, shape)
      if (props.previewList.length >= 100 && pageRatios.value[url] !== target.naturalWidth / target.naturalHeight) {
        pageRatios.value[url] = target.naturalWidth / target.naturalHeight
      }
      if (url === props.image?.imageUrl && displayMode.value === 'single') {
        readyUrl.value = url
        schedulePreload()
      }
    }
  }
}

function resetScrollTracking() {
  const generation = ++scrollGeneration
  cancelScrollFrame()
  scrollDrivenIndex = null
  programmaticTop = null
  nextTick(() => {
    if (generation === scrollGeneration && displayMode.value === 'scroll') {
      syncCurrentPage(props.index)
    }
  })
}

watch(() => props.index, (index) => {
  if (isImageViewerOpen.value && index !== imageViewerIndex.value) {
    imageViewerIndex.value = index
    nextTick(() => imageViewerRef.value?.setActiveItem(index))
  }
  const fromScroll = scrollDrivenIndex === index
  scrollDrivenIndex = null
  if (displayMode.value === 'scroll' && !fromScroll) {
    nextTick(() => syncCurrentPage(index))
  }
})

watch([displayMode, () => props.previewList, previewScroller], resetScrollTracking, { flush: 'post' })
watch(() => props.previewList, (urls) => {
  // Failed URLs from previous searches must not accumulate indefinitely.
  const current = new Set(urls)
  failedImageUrls.value = new Set([...failedImageUrls.value].filter(url => current.has(url)))
  pageRefs.value.length = urls.length
  pageRatios.value = Object.fromEntries(Object.entries(pageRatios.value).filter(([url]) => current.has(url)))
  shapes.value = Object.fromEntries(Object.entries(shapes.value).filter(([url]) => current.has(url)))
  for (const url of viewportSession.keys()) { if (!current.has(url)) { viewportSession.delete(url) } }
  for (const url of knownShapes) { if (!current.has(url)) { knownShapes.delete(url) } }
})

onMounted(resetScrollTracking)

onUnmounted(() => {
  scrollGeneration++
  cancelScrollFrame()
})
</script>

<template>
  <div ref="panelRoot" v-loading="props.loading" class="preview-panel mrr-focus-surface" tabindex="-1" role="region" aria-label="影像阅读区域" @touchstart.passive="handleTouchStart" @touchend="handleTouchEnd">
    <template v-if="props.image">
      <PreviewActionBar
        v-if="displayMode === 'scroll' && !isImageViewerOpen"
        :image="props.image"
        :index="props.index"
        :total="props.total"
        :is-selected="props.isSelected"
        :show-selection-status="props.showSelectionStatus"
        :saving-type="props.savingType"
        :show-type-code="props.showTypeCode"
        @save-type="(image, type) => emit('saveType', image, type)"
        @navigate="emit('navigate', $event)"
        @toggle="emit('toggle', $event)"
      />

      <LongImageReader
        v-if="displayMode === 'single' && props.image.imageUrl"
        ref="inlineReader"
        :key="props.image.imageUrl"

        :fit-mode="props.fitMode"
        :src="props.image.imageUrl"
        :alt="`第 ${props.index + 1} 张影像`"
        fullscreen-button inline
        :session="viewportSession"
        :wheel-gate="wheelGate"
        :active="!isImageViewerOpen"
        :can-previous="props.index > 0"
        :can-next="props.index < props.total - 1"
        @navigate="navigateLongImage"
        @fullscreen="openImageViewer"
        @viewport="emit('viewport', $event)"
        @ready="onImgLoad"
      />

      <div v-else-if="displayMode === 'single'" class="preview-stage">
        <div class="preview-image-placeholder" role="status">
          <strong>影像加载失败</strong>
          <span>当前图片暂不可用，请检查影像服务或文件地址</span>
        </div>
      </div>

      <template v-if="displayMode === 'single' && !isImageViewerOpen">
        <div class="el-image-viewer__actions mrr-inline-toolbar">
          <div class="el-image-viewer__actions__inner">
            <FloatingViewerToolbar v-slot="{ direction, collapsed, resetPosition, toggleDirection, toggleCollapsed }" inline @collapse="$event && (inlineAdjustments = false)">
              <PreviewViewerToolbar
                :show-type-code="props.showTypeCode"
                inline
                :direction="direction"
                :collapsed="collapsed"
                :auto-long="readReaderPreferences().autoLong"
                :active-index="props.index"
                :total="props.total"
                :is-long="!!inlineReader?.special"
                :long-mode="false"
                :original="!!inlineReader?.original"
                :scale="inlineReader?.scale"
                :ready="!!inlineReader?.ready"
                :can-zoom-in="inlineReader?.canZoomIn"
                :can-zoom-out="inlineReader?.canZoomOut"
                :magnifier="inlineMagnifier"
                :enhanced="inlineEnhanced"
                :adjustments-open="inlineAdjustments"
                @seek="emit('select', $event)"
                @command="inlineCommand"
                @fullscreen="openImageViewer"
                @reset-position="resetPosition"
                @toggle-direction="toggleDirection"
                @toggle-collapsed="toggleCollapsed"
                @open-more="inlineAdjustments = false"
              >
                <template #business="{ item, compact, menu }">
                  <PreviewActionBar
                    inline
                    :item="item"
                    :compact="compact"
                    :menu="menu"
                    :image="props.image"
                    :index="props.index"
                    :total="props.total"
                    :is-selected="props.isSelected"
                    :show-selection-status="props.showSelectionStatus"
                    :saving-type="props.savingType"
                    :show-type-code="props.showTypeCode"
                    @save-type="(image, type) => emit('saveType', image, type)"
                    @toggle="emit('toggle', $event)"
                  />
                </template>
              </PreviewViewerToolbar>
            </FloatingViewerToolbar>
          </div>
        </div>
        <ReaderDisplayTools inline :src="props.image.imageUrl || ''" :open="inlineAdjustments" :magnifier="inlineMagnifier" @close="inlineAdjustments = false" @changed="inlineEnhanced = $event" />
      </template>

      <ArchiveFullscreenViewer
        v-if="isImageViewerOpen"
        ref="imageViewerRef"
        :show-type-code="props.showTypeCode"
        :urls="props.previewList"
        :index="imageViewerIndex"
        :is-long="Boolean(viewerLongReader)"
        :session="viewportSession"
        :wheel-gate="wheelGate"
        @close="closeImageViewer"
        @switch="handleImageViewerSwitch"
        @navigate="navigateLongImage"
      >
        <template #business="{ item, compact, menu }">
          <PreviewActionBar
            inline
            :item="item"
            :compact="compact"
            :menu="menu"
            :image="props.image"
            :index="props.index"
            :total="props.total"
            :is-selected="props.isSelected"
            :show-selection-status="props.showSelectionStatus"
            :saving-type="props.savingType"
            :show-type-code="props.showTypeCode"
            @save-type="(image, type) => emit('saveType', image, type)"
            @navigate="emit('navigate', $event)"
            @toggle="emit('toggle', $event)"
          />
        </template>
      </ArchiveFullscreenViewer>

      <div v-if="displayMode === 'scroll'" ref="previewScroller" class="preview-stage archive-scroll-region" :style="scrollPreviewStyle" @scroll.passive="scheduleVisiblePage">
        <article
          v-for="(imageUrl, pageIndex) in props.previewList"
          :key="imageUrl || pageIndex"
          :ref="(element: Element | ComponentPublicInstance | null) => setPageRef(pageIndex, element)"
          class="continuous-page"
          :class="[`is-fit-${props.fitMode}`, { 'is-resource-windowed': props.previewList.length >= 100 }]"
          :style="pageSizeStyle(imageUrl)"
          :data-index="pageIndex"
        >
          <div v-if="imageUnavailable(imageUrl)" class="preview-image-placeholder continuous-placeholder" role="group" :aria-label="`第 ${pageIndex + 1} 张影像加载失败`">
            <svg viewBox="0 0 48 48" aria-hidden="true">
              <path d="M8 11a3 3 0 0 1 3-3h26a3 3 0 0 1 3 3v19.76l-6.06-6.06a2 2 0 0 0-2.82 0l-2.4 2.4-6.68-6.68a2 2 0 0 0-2.82 0L8 31.64V11Zm0 26.28 12.64-12.64 6.68 6.68a2 2 0 0 0 2.82 0l2.4-2.4L40 36.4v.6a3 3 0 0 1-3 3H11a3 3 0 0 1-3-3v.28ZM31 18a3 3 0 1 0 0-6 3 3 0 0 0 0 6Z" fill="currentColor" />
            </svg>
            <strong>P{{ pageIndex + 1 }} 加载失败</strong>
            <span>当前图片暂不可用</span>
            <el-button v-if="imageUrl" size="small" @click="retryImage(imageUrl)">
              重试当前影像
            </el-button>
          </div>
          <img
            v-else-if="shouldMountPage(pageRefs[pageIndex])"
            class="preview-image fit-scroll-image"
            :class="`fit-${props.fitMode}`"
            :src="imageUrl"
            :alt="`第 ${pageIndex + 1} 张影像`"
            loading="lazy"
            @load="onImgLoad"
            @error="markImageFailed(imageUrl)"
          >
          <div v-else class="continuous-resource-slot" aria-hidden="true" />
          <span class="img-loading-tip" aria-hidden="true">P{{ pageIndex + 1 }} 加载中…</span>
        </article>
      </div>
    </template>
    <div v-else class="archive-preview-empty" :aria-busy="props.loading">
      <AppEmpty v-if="!props.loading" :icon="props.emptyKind === 'error' ? 'i-lucide:circle-alert' : 'i-lucide:image-off'" :description="props.emptyDescription">
        <template v-if="props.emptyKind === 'empty' || props.emptyKind === 'filtered'" #illustration>
          <ArchiveEmptyIllustration />
        </template>
        <template v-if="props.emptyKind === 'empty' || props.emptyKind === 'filtered'" #detail>
          <p class="archive-preview-empty__hint">
            {{ props.emptyKind === 'filtered' ? '切换影像类型以查看其他影像。' : '请核对查询条件，确认病案是否已扫描上架。' }}
          </p>
        </template>
      </AppEmpty>
    </div>
  </div>
</template>

<style scoped>
.preview-panel {
  position: relative;
  height: 100%;
  min-height: 0;
  overflow: hidden;
}

.mrr-inline-toolbar {
  position: absolute;
  inset: auto auto 16px 50%;
  z-index: 2;
  transform: translateX(-50%);
}

.mrr-inline-toolbar :deep(.el-image-viewer__actions__inner) {
  display: flex;
  align-items: center;
}

.archive-preview-empty {
  box-sizing: border-box;
  display: grid;
  place-items: center;
  align-content: center;
  width: 100%;
  height: 100%;
  min-height: 0;
  padding: var(--mrr-space-4);
  overflow: auto;
  background: var(--surface-alt);
}

.archive-preview-empty :deep(.app-empty) {
  width: 100%;
  max-width: 400px;
  padding: var(--mrr-space-3);
  margin: 0;
  animation: none;
}

.archive-preview-empty :deep(.app-empty-text) {
  margin: var(--mrr-space-3) 0 var(--mrr-space-1);
  font-size: var(--mrr-font-size-lg);
  font-weight: 600;
  color: var(--mrr-foreground);
}

.archive-preview-empty__hint {
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
  text-align: center;
}

@media (max-width: 760px) {
  .archive-preview-empty :deep(.archive-empty-art) {
    width: 176px;
  }
}

.preview-stage {
  box-sizing: border-box;
  width: 100%;
  height: 100%;
  min-height: 0;
  padding: var(--mrr-space-3);
  overflow: auto;
  background: var(--surface-alt);
}

/* Keep the loading surface still during rapid page navigation. */
.preview-image:not(.is-loaded) {
  background-color: var(--surface-alt);
}

/* 加载提示与 img 相邻，img 完成加载（is-loaded）后相邻选择器自动失效隐藏 */
.img-loading-tip {
  position: absolute;
  top: 50%;
  left: 50%;
  display: none;
  font-size: 12px;
  color: var(--text-secondary);
  letter-spacing: 0.04em;
  white-space: nowrap;
  pointer-events: none;
  transform: translate(-50%, -50%);
}

.preview-image:not(.is-loaded) + .img-loading-tip {
  display: block;
}

.preview-image {
  display: block;
  height: auto;
  margin: 0 auto;
  background: var(--el-bg-color);
  box-shadow: var(--mrr-shadow-xs);
}

/* 滚动模式：每页图片按容器最大宽度显示（乘以缩放设置），高度随比例自适应——不裁切不变形 */
.fit-scroll-image.fit-width,
.fit-scroll-image.fit-height {
  width: calc(100% * var(--scroll-preview-scale));
  height: auto;
}

.preview-image-placeholder {
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: center;
  width: min(100%, 720px);
  min-height: min(56vh, 560px);
  padding: 32px;
  margin: 0 auto;
  color: var(--text-secondary);
  text-align: center;
  background: var(--surface);
  border: 1px dashed var(--divider);
  border-radius: var(--mrr-radius-card);
}

.preview-image-placeholder svg {
  width: 52px;
  height: 52px;
  color: var(--text-tertiary);
  opacity: 0.72;
}

.preview-image-placeholder strong {
  font-size: 16px;
  color: var(--text-primary);
}

.preview-image-placeholder span {
  max-width: 420px;
  font-size: 13px;
  line-height: 1.6;
}

.continuous-placeholder {
  width: min(100%, 980px);
  min-height: 420px;
}

/* 图片按容器宽定宽后，页容器统一占满滚动宽度（不再按内容收缩，避免百分比宽度在 max-content 盒里循环解析） */
.continuous-page {
  position: relative;
  box-sizing: border-box;
  width: 100%;
  min-width: 0;

  /* 慢速网络下图片未就绪时给页容器保底高度，避免内容随加载逐页塌陷跳动 */
  min-height: 200px;
  padding: 8px;
  margin-bottom: 16px;
}

/* Keep unloaded and loaded pages the same width and intrinsic ratio. */
.continuous-resource-slot,
.is-resource-windowed .fit-scroll-image {
  width: calc(100% * var(--scroll-preview-scale));
  aspect-ratio: var(--reader-page-ratio, 3 / 4);
  margin-inline: auto;
}

.continuous-resource-slot {
  background: var(--surface);
}

.is-resource-windowed .fit-scroll-image {
  object-fit: contain;
}

@supports not (aspect-ratio: 1 / 1) {
  .continuous-resource-slot {
    height: 0;
    padding-top: calc(var(--reader-page-padding, 133.3333%) * var(--scroll-preview-scale));
  }
}

/* 全屏影像之上留一层悬浮工具条，样式与层级由 PreviewActionBar 自身维护。 */

@media (max-width: 720px) {
  .preview-stage {
    padding: var(--mrr-space-2);
  }

  .preview-image-placeholder {
    min-height: 320px;
    padding: 20px;
  }
}
</style>
