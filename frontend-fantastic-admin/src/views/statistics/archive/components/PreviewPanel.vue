<script setup lang="ts">
import type { ArchiveFitMode } from '../composables/useArchiveLocalPreferences'
import type { SelectionIntent } from '../composables/useSelection'
import type { ArchiveEmptyKind } from '../constants'
import type { GalleryImage } from '../types'
import type { ImageShape } from '../utils/image-geometry'
import type { ReaderViewportSession, ViewportNavigation } from '../utils/reader-viewport'
import type { ToolCommand } from './ReaderToolbarTool.vue'
import type { ArchivePreviewMode } from '@/utils/system-settings'
import { computed, nextTick, ref, watch } from 'vue'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { useContinuousPageTracking } from '../composables/useContinuousPageTracking'
import { useImageResourceWindow } from '../composables/useImageResourceWindow'
import { usePreviewPreload } from '../composables/usePreviewPreload'
import { useViewerImageShape } from '../composables/useViewerImageShape'
import { ARCHIVE_EMPTY_COPY } from '../constants'
import { classifyImage, isLoadedImage, isLongImage } from '../utils/image-geometry'
import { focusReadingSurface } from '../utils/reader-focus'
import { useReaderBehavior } from '../utils/reader-settings'
import { createWheelTurnGate } from '../utils/reader-viewport'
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
  pagePrint?: 'enabled' | 'disabled'
  savingType?: boolean
  loading?: boolean
  fitMode?: ArchiveFitMode
  previewScale?: number
  emptyKind?: ArchiveEmptyKind
  showTypeCode?: boolean
}>(), {
  emptyKind: 'idle',
  showTypeCode: false,
  savingType: false,
  showSelectionStatus: true,
  loading: false,
  fitMode: 'height',
  previewScale: 100,
})
const emit = defineEmits<{
  viewerClose: []
  printPage: [image: GalleryImage]
  toggle: [intent?: SelectionIntent]
  saveType: [image: GalleryImage, type: number]
  navigate: [delta: number]
  select: [index: number]
  viewport: [value: ViewportNavigation | null]
}>()
const { autoLong } = useReaderBehavior()
const displayMode = defineModel<ArchivePreviewMode>('displayMode', { default: 'single' })
const panelRoot = ref<HTMLElement | null>(null)
const isImageViewerOpen = ref(false)
const { previewScroller, pageRefs, setPageRef, scheduleVisiblePage } = useContinuousPageTracking(
  props,
  () => displayMode.value === 'scroll',
  isImageViewerOpen,
  index => emit('select', index),
)
const pageRatios = ref<Record<string, number>>({})
const shouldMountPage = useImageResourceWindow(previewScroller, () => props.previewList.length >= 100, '.continuous-page', '600px 0px')
function pageSizeStyle(url: string) {
  if (props.previewList.length < 100) { return undefined }
  return { '--reader-page-ratio': String(pageRatios.value[url] || 0.75), '--reader-page-padding': `${100 / (pageRatios.value[url] || 0.75)}%` }
}
const failedImageUrls = ref<Set<string>>(new Set())
const scrollReady = ref(false)
function syncScrollReady() {
  scrollReady.value = displayMode.value === 'scroll'
    && isLoadedImage(pageRefs.value[props.index]?.querySelector('img'), props.image?.imageUrl)
}
// 连续浏览时，当前页可能在成为阅读目标之前就已加载。
watch([displayMode, () => props.image, () => props.index, () => shouldMountPage(pageRefs.value[props.index])], syncScrollReady, { flush: 'post' })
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
    case 'printPage':
      if (props.pagePrint === 'enabled' && props.image && isInlinePageReady(props.image, props.index)) {
        emit('printPage', props.image)
      }
      break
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
const imageViewerRef = ref<InstanceType<typeof ArchiveFullscreenViewer> | null>(null)
const { markReady, clearReady } = usePreviewPreload(
  () => props.previewList,
  () => props.index,
  () => props.image?.imageUrl,
  () => displayMode.value === 'single',
  isImageViewerOpen,
)

let touchStartX = 0
/* 滚轮连续触发会一次跳多页：一次手势只允许切换一张（300ms 锁） */
let wheelNavLockUntil = 0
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
  if (!isPageReady(props.image, props.index)) { return }
  imageViewerIndex.value = props.index
  inlineAdjustments.value = false
  inlineMagnifier.value = false
  isImageViewerOpen.value = true
}

function closeImageViewer() {
  if (!isImageViewerOpen.value) { return }
  isImageViewerOpen.value = false
  emit('viewerClose')
  void nextTick(() => {
    if (document.activeElement === document.body && !isImageViewerOpen.value) { focusReader() }
  })
}

/* 页面级快捷键（空格开/关全屏）通过 ref 调用 */
function seekViewport(src: string, x: number, y: number) {
  if (displayMode.value === 'single' && !isImageViewerOpen.value && props.image?.imageUrl === src) { inlineReader.value?.seekPoint(x, y) }
}
watch([() => props.image?.imageUrl, displayMode, isImageViewerOpen], () => emit('viewport', null), { flush: 'sync' })
// 键盘连续事件可能早于下一次渲染。核对父页面目标、当前组件及其实际显示的原图。
function isInlinePageReady(image: GalleryImage | null, index: number) {
  return displayMode.value === 'single' && !isImageViewerOpen.value && props.index === index && props.image === image
    && !!image?.imageUrl && inlineReader.value?.isReadyFor(image.imageUrl) === true
}

function isCurrentVisible(image: GalleryImage | null, index: number) {
  if (props.index !== index || props.image !== image) { return false }
  if (isImageViewerOpen.value) { return imageViewerIndex.value === index }
  if (displayMode.value === 'single') { return true }
  const page = pageRefs.value[index]?.getBoundingClientRect()
  const viewport = previewScroller.value?.getBoundingClientRect()
  return !!page && !!viewport && page.bottom > viewport.top && page.top < viewport.bottom
}

function isPageReady(image: GalleryImage | null, index: number) {
  if (props.index !== index || props.image !== image || !image?.imageUrl) { return false }
  if (isImageViewerOpen.value) { return imageViewerRef.value?.isReadyFor(image.imageUrl, index) === true }
  if (displayMode.value === 'scroll') {
    return isLoadedImage(pageRefs.value[index]?.querySelector('img'), image.imageUrl)
  }
  return isInlinePageReady(image, index)
}

function focusReader() {
  if (panelRoot.value) { focusReadingSurface(panelRoot.value) }
}
defineExpose({ isImageViewerOpen, openImageViewer, closeImageViewer, seekViewport, isInlinePageReady, isPageReady, isCurrentVisible, focusReader })

function handleImageViewerSwitch(index: number) {
  imageViewerIndex.value = index
  handlePreviewSwitch(index)
}

function imageUnavailable(imageUrl: string | undefined) {
  return !imageUrl || failedImageUrls.value.has(imageUrl)
}

function retryImage(imageUrl: string | undefined) {
  if (!imageUrl) { return }
  focusReader()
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
  if (imageUrl === props.image?.imageUrl) { scrollReady.value = false }
}

/**
 * 直接在目标元素标记加载完成，仅在首次识别尺寸或比例变化时更新页面布局。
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
        markReady(url)
      }
      if (url === props.image?.imageUrl && displayMode.value === 'scroll') { syncScrollReady() }
    }
  }
}

watch(() => props.index, (index) => {
  if (isImageViewerOpen.value && index !== imageViewerIndex.value) {
    imageViewerIndex.value = index
    nextTick(() => imageViewerRef.value?.setActiveItem(index))
  }
})

watch(() => props.previewList, (urls) => {
  // Failed URLs from previous searches must not accumulate indefinitely.
  const current = new Set(urls)
  failedImageUrls.value = new Set([...failedImageUrls.value].filter(url => current.has(url)))
  pageRatios.value = Object.fromEntries(Object.entries(pageRatios.value).filter(([url]) => current.has(url)))
  shapes.value = Object.fromEntries(Object.entries(shapes.value).filter(([url]) => current.has(url)))
  for (const url of viewportSession.keys()) { if (!current.has(url)) { viewportSession.delete(url) } }
  for (const url of knownShapes) { if (!current.has(url)) { knownShapes.delete(url) } }
})
</script>

<template>
  <div ref="panelRoot" v-loading="props.loading" class="preview-panel mrr-focus-surface" tabindex="-1" role="region" aria-label="影像阅读区域" @touchstart.passive="handleTouchStart" @touchend="handleTouchEnd">
    <template v-if="props.image">
      <PreviewActionBar
        v-if="displayMode === 'scroll' && !isImageViewerOpen"
        :ready="scrollReady"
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
        @failed="clearReady"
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
                :auto-long="autoLong"
                :active-index="props.index"
                :total="props.total"
                :is-long="!!inlineReader?.special"
                :long-mode="false"
                :original="!!inlineReader?.original"
                :scale="inlineReader?.scale"
                :ready="!!inlineReader?.ready"
                :page-print="props.pagePrint"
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
                    :ready="!!inlineReader?.ready"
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
        <template #business="{ item, compact, menu, ready }">
          <PreviewActionBar
            inline
            :ready="ready"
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
            decoding="async"
            @load="onImgLoad"
            @error="markImageFailed(imageUrl)"
          >
          <div v-else class="continuous-resource-slot" aria-hidden="true" />
          <span class="img-loading-tip" aria-hidden="true">P{{ pageIndex + 1 }} 加载中…</span>
        </article>
      </div>
    </template>
    <div v-else class="archive-preview-empty" :aria-busy="props.loading">
      <AppEmpty v-if="!props.loading" :icon="props.emptyKind === 'error' ? 'i-lucide:circle-alert' : 'i-lucide:image-off'" :description="ARCHIVE_EMPTY_COPY[props.emptyKind].preview">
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
}

/* 单页与连续阅读共用纸张外沿，不占用视口或改变原图尺寸。 */
.preview-panel :deep(.preview-image.is-loaded) {
  outline: 1px solid var(--mrr-border-strong);
  box-shadow: var(--mrr-shadow-sm);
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
