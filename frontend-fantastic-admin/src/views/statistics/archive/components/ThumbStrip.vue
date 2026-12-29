<script setup lang="ts">
import type { SelectionIntent } from '../composables/useSelection'
import type { ArchiveEmptyKind } from '../constants'
import type { GalleryImage, ViewMode } from '../types'
import { useVirtualList } from '@vueuse/core'
import { useImageResourceWindow } from '../composables/useImageResourceWindow'
import { useThumbLayout } from '../composables/useThumbLayout'
import { ARCHIVE_EMPTY_COPY, getTypeLabel, LARGE_ARCHIVE_THRESHOLD } from '../constants'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'
import { handleSelectionControlKey } from '../utils/selection-shortcuts'
import ArchiveEmptyIllustration from './ArchiveEmptyIllustration.vue'
import ThumbnailViewportNavigator from './ThumbnailViewportNavigator.vue'

defineOptions({ name: 'ThumbStrip' })

const props = withDefaults(defineProps<{
  images: GalleryImage[]
  selectedIndex: number
  isSelected: (img: GalleryImage) => boolean
  thumbnailSize?: number
  selectionDisabled?: boolean
  hideSelection?: boolean
  preloadCount?: number
  emptyKind?: ArchiveEmptyKind
  showTypeCode?: boolean
  showViewSwitch?: boolean
}>(), {
  emptyKind: 'idle',
  showTypeCode: false,
  thumbnailSize: 200,
  preloadCount: 20,
})

const emit = defineEmits<{
  select: [index: number]
  toggle: [img: GalleryImage, intent?: SelectionIntent]
  cardClick: [index: number, event: MouseEvent]
  seekViewport: [src: string, x: number, y: number]
}>()

const thumbsContainer = ref<HTMLElement | null>(null)
const thumbRefs = ref<(HTMLElement | null)[]>([])
function setThumbRef(index: number, element: Element | ComponentPublicInstance | null) {
  thumbRefs.value[index] = element instanceof HTMLElement ? element : null
}
const failedImageKeys = ref<Set<string>>(new Set())
const viewOptions = [{ label: '缩略图', value: 'thumb' }, { label: '列表', value: 'list' }]
const viewMode = defineModel<ViewMode>('viewMode', { default: 'thumb' })
const windowImages = computed(() => viewMode.value === 'thumb' && props.images.length >= LARGE_ARCHIVE_THRESHOLD)
const shouldMountImage = useImageResourceWindow(thumbsContainer, () => windowImages.value, '.thumb-item', '400px')
const thumbnailSize = toRef(props, 'thumbnailSize')
const preloadCount = toRef(props, 'preloadCount')

const { rows, isVirtual, thumbItemWidth, thumbColumns, pageSize, visibleCount, resetVisible } = useThumbLayout(
  thumbsContainer,
  viewMode,
  thumbnailSize,
  preloadCount,
  () => props.images,
)

// Reuse VueUse's fixed-row virtualizer only for large list-mode dossiers.
const VIRTUAL_ROW_HEIGHT = 48
const virtualSource = computed(() => isVirtual.value ? props.images : [])
const virtual = useVirtualList(virtualSource, { itemHeight: VIRTUAL_ROW_HEIGHT, overscan: 6 })
const { geometry, step, focused } = rows
// 卡片、复选框和读屏提示共用同一份勾选与分类结果，切换当前页不必重复计算。
function card(data: GalleryImage, index: number) {
  return { data, index, checked: props.isSelected(data), label: getTypeLabel(data.btype, props.showTypeCode) }
}
const displayed = computed(() => {
  if (isVirtual.value) { return virtual.list.value.map(({ data, index }) => card(data, index)) }
  if (geometry.value) { return rows.indices.value.map(index => card(props.images[index], index)) }
  return props.images.slice(0, visibleCount.value).map(card)
})
const virtualStyle = computed(() => isVirtual.value ? virtual.wrapperProps.value.style : rows.style.value)
// 窄屏切换列数或列宽时，两侧都可能使用逐批加载，仍需跟随当前页。
const fallbackGrid = computed(() => viewMode.value === 'thumb' && !geometry.value ? [thumbColumns.value, thumbItemWidth.value] : null)
watch([geometry, thumbnailSize, preloadCount, fallbackGrid], () => {
  void nextTick(() => {
    if (!isVirtual.value) { scrollToIndex(props.selectedIndex) }
  })
}, { flush: 'post' })
// 筛选结果可能不足百张，两种目录都不虚拟化，仍须在重置首批数量后定位当前页。
watch([thumbsContainer, isVirtual, viewMode], ([container, enabled]) => {
  virtual.containerProps.ref.value = enabled ? container : null
  if (container) {
    container.scrollTop = 0
  }
  nextTick(() => {
    if (enabled) {
      virtual.containerProps.onScroll()
    }
    if (props.images.length) {
      scrollToIndex(props.selectedIndex)
    }
  })
}, { flush: 'post' })
watch(() => props.images, (images) => {
  focused.value = null
  if (failedImageKeys.value.size) {
    const keys = new Set(images.map(imageKey))
    failedImageKeys.value = new Set([...failedImageKeys.value].filter(key => keys.has(key)))
  }
  thumbRefs.value.length = Math.min(images.length, isVirtual.value ? images.length : visibleCount.value)
})

function onCardClick(index: number, event: MouseEvent) {
  emit('cardClick', index, event)
  restoreReaderFocusAfterPointer(event)
}

// macOS Ctrl+left click arrives as contextmenu, with no click event.
function onCardContextMenu(index: number, event: MouseEvent) {
  if (!event.ctrlKey || event.button !== 0 || (event.target instanceof Element && event.target.closest('.thumb-check, .archive-wall-check'))) {
    return
  }
  event.preventDefault()
  emit('cardClick', index, event)
  restoreReaderFocusAfterPointer(event, true)
}

let restoringFocus = false
function onCardFocus(index: number) {
  if (!restoringFocus && index !== props.selectedIndex) { emit('select', index) }
}

function restoreAfterViewer() {
  // 卸载时焦点陷阱会先还焦给旧缩略图。复用目录定位逻辑，让焦点跟随最终页。
  restoringFocus = true
  void nextTick(() => {
    restoringFocus = false
    if (thumbsContainer.value?.contains(document.activeElement)) { scrollToIndex(props.selectedIndex) }
  })
}

function toggleItem(img: GalleryImage, event: Event) {
  event.stopPropagation()
  if (props.selectionDisabled) { return }
  emit('toggle', img)
  if (event instanceof MouseEvent) { restoreReaderFocusAfterPointer(event) }
}

function onMetaClick(img: GalleryImage, index: number, event: MouseEvent) {
  if (event.ctrlKey || event.metaKey || event.shiftKey) {
    event.stopPropagation()
    onCardClick(index, event)
    return
  }
  // 缩略图模式下悬浮条整块可点：点页码/类型文字等同点勾选框；
  // 列表模式 meta 是行内文字，不拦截，保持「点整行 = 选中预览」的原行为。
  if (!props.hideSelection && viewMode.value === 'thumb') {
    toggleItem(img, event)
  }
}

function imageKey(img: GalleryImage, index: number) {
  return String(img.imageUrl || img.id || img.filename || index)
}

function isImageFailed(img: GalleryImage, index: number) {
  return !img.imageUrl || failedImageKeys.value.has(imageKey(img, index))
}

function onImageError(img: GalleryImage, index: number) {
  const next = new Set(failedImageKeys.value)
  next.add(imageKey(img, index))
  failedImageKeys.value = next
}

/* 加载完成打标：写目标元素 class，不走响应式状态，缩略图条整批加载零重渲染。 */
function onImgLoad(event: Event) {
  const target = event.target as HTMLImageElement
  if (target.naturalWidth > 0) {
    target.classList.add('is-loaded')
  }
}

/* 卡片上的 Enter/Space 由页面级快捷键统一接管（回车=选中，Shift+回车=取消当前预览图、空格=开关全屏），
 * 焦点跟随预览（@focus=selectItem），无需卡片本地处理；
 * 勾选框是独立控件，Enter/Shift+Enter 明确选择，Space 切换。 */
function onToggleKeydown(img: GalleryImage, event: KeyboardEvent) {
  if (!props.selectionDisabled) { handleSelectionControlKey(event, intent => emit('toggle', img, intent)) }
}

function scrollToIndex(index: number) {
  if (index < 0 || index >= props.images.length) {
    return
  }
  const focusedCard = document.activeElement instanceof HTMLElement
    && thumbsContainer.value?.contains(document.activeElement)
    && document.activeElement.matches('.thumb-item')
    ? document.activeElement
    : null
  const alignKeyboardFocus = () => {
    const target = thumbRefs.value[index]
    if (focusedCard && target && props.selectedIndex === index
      && (document.activeElement === focusedCard || (!focusedCard.isConnected && document.activeElement === document.body))
      && document.activeElement !== target) {
      target.focus({ preventScroll: true })
    }
  }
  if (isVirtual.value) {
    const container = thumbsContainer.value
    if (!container) {
      return
    }
    const top = index * VIRTUAL_ROW_HEIGHT
    if (top < container.scrollTop || top + VIRTUAL_ROW_HEIGHT > container.scrollTop + container.clientHeight) {
      const firstVisible = top < container.scrollTop
        ? index
        : Math.max(0, index - Math.max(0, Math.floor(container.clientHeight / VIRTUAL_ROW_HEIGHT) - 1))
      virtual.scrollTo(firstVisible)
    }
    nextTick(alignKeyboardFocus)
    return
  }
  if (rows.reveal(index)) {
    nextTick(alignKeyboardFocus)
    return
  }
  if (index >= visibleCount.value) {
    visibleCount.value = Math.min(props.images.length, index + pageSize.value)
  }
  nextTick(() => {
    const container = thumbsContainer.value
    const target = thumbRefs.value[index]
    if (!container || !target || props.selectedIndex !== index) {
      return
    }
    alignKeyboardFocus()
    const targetRect = target.getBoundingClientRect()
    const viewportTop = container.getBoundingClientRect().top + container.clientTop
    if (targetRect.top >= viewportTop && targetRect.bottom <= viewportTop + container.clientHeight) {
      return
    }
    // Only move enough to reveal the target. No animated travel or re-centering.
    const viewportBottom = viewportTop + container.clientHeight
    const delta = targetRect.top < viewportTop
      ? targetRect.top - viewportTop
      : targetRect.bottom - viewportBottom
    container.scrollTop = Math.max(0, container.scrollTop + delta)
  })
}

defineExpose({ resetVisible, scrollToIndex, restoreAfterViewer })
</script>

<template>
  <section class="thumb-panel" :class="viewMode">
    <el-segmented
      v-if="props.showViewSwitch"
      v-model="viewMode"
      class="thumb-view-switch"
      aria-label="影像目录视图"
      size="small" block :options="viewOptions"
      @click="restoreReaderFocusAfterPointer"
    />
    <div ref="thumbsContainer" class="thumb-strip archive-scroll-region" :class="[viewMode, { 'is-virtual': isVirtual, 'is-empty': !props.images.length }]" @scroll.passive="isVirtual && virtual.containerProps.onScroll()">
      <div class="thumb-items" :class="{ 'thumb-items--virtual': isVirtual, 'thumb-items--window': geometry }" :style="virtualStyle">
        <div
          v-for="{ data: img, index, checked, label } in displayed"
          :key="img.id || img.filename || index"
          :ref="(el: Element | ComponentPublicInstance | null) => setThumbRef(index, el)"
          class="thumb-item"
          :class="{ active: index === props.selectedIndex, checked }"
          :style="viewMode === 'thumb' ? { width: `${thumbItemWidth}px`, top: geometry ? `${index * step}px` : undefined } : {}"
          role="button"
          :aria-current="index === props.selectedIndex ? 'true' : undefined"
          :aria-label="`第 ${index + 1} 张影像，${label}`"
          tabindex="0"
          @focusin="focused = index"
          @focusout="focused = null"
          @focus="onCardFocus(index)"
          @click="onCardClick(index, $event)"
          @contextmenu="onCardContextMenu(index, $event)"
          @dblclick="!$event.ctrlKey && !$event.metaKey && !$event.shiftKey && toggleItem(img, $event)"
        >
          <div v-if="viewMode === 'thumb'" class="thumb-media">
            <div
              v-if="isImageFailed(img, index)"
              class="thumb-image-placeholder"
              role="img"
              :aria-label="`第 ${index + 1} 张影像加载失败`"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M4 5.5A1.5 1.5 0 0 1 5.5 4h13A1.5 1.5 0 0 1 20 5.5v9.88l-3.03-3.03a1 1 0 0 0-1.41 0l-1.2 1.2-3.34-3.34a1 1 0 0 0-1.41 0L4 15.82V5.5Zm0 13.14 6.32-6.32 3.34 3.34a1 1 0 0 0 1.41 0l1.2-1.2L20 18.2v.3a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18.5v.14ZM15.5 9A1.5 1.5 0 1 0 15.5 6a1.5 1.5 0 0 0 0 3Z" fill="currentColor" />
              </svg>
              <span>加载失败</span>
            </div>
            <img
              v-else-if="!windowImages || shouldMountImage(thumbRefs[index])"
              :key="img.imageUrl"
              :src="img.imageUrl"
              :alt="`第 ${index + 1} 张影像缩略图`"
              draggable="false"
              loading="lazy"
              decoding="async"
              @load="onImgLoad"
              @error="onImageError(img, index)"
            >
            <ThumbnailViewportNavigator
              v-if="index === props.selectedIndex && img.imageUrl && !isImageFailed(img, index)"
              :src="img.imageUrl"
              @seek="(x, y) => emit('seekViewport', img.imageUrl || '', x, y)"
            />
          </div>
          <div class="thumb-meta" @click="onMetaClick(img, index, $event)">
            <!-- 勾选框放在页码前面：影像左上角不再压一块角标，meta 行就是「勾选 + 页码 + 类型」 -->
            <span
              v-if="!props.hideSelection"
              class="thumb-check"
              :class="{ checked }"
              role="checkbox"
              aria-keyshortcuts="Enter Shift+Enter Space"
              :aria-checked="checked"
              :aria-label="`勾选第 ${index + 1} 张影像`"
              :aria-disabled="props.selectionDisabled"
              :tabindex="props.selectionDisabled ? -1 : 0"
              @click="toggleItem(img, $event)"
              @keydown="onToggleKeydown(img, $event)"
            >
              <svg v-if="checked" viewBox="0 0 16 16" width="10" height="10"><path d="M13.485 4.485a1 1 0 0 1 0 1.415l-6.5 6.5a1 1 0 0 1-1.414 0l-3-3a1 1 0 1 1 1.414-1.414L6.278 10.586l5.793-5.793a1 1 0 0 1 1.414 0z" fill="currentColor" /></svg>
            </span>
            <span class="thumb-page">P{{ img.pages ?? '-' }}</span>
            <small>{{ label }}</small>
          </div>
        </div>
      </div>
      <div v-if="!props.images.length" class="empty-list">
        <ArchiveEmptyIllustration v-if="props.emptyKind === 'empty' || props.emptyKind === 'filtered'" variant="thumb" />
        <span>{{ ARCHIVE_EMPTY_COPY[props.emptyKind].thumbnails }}</span>
      </div>
      <div v-else-if="!isVirtual && !geometry && visibleCount < props.images.length" class="load-hint">
        滚动加载更多（{{ visibleCount }}/{{ props.images.length }}）
      </div>
    </div>
  </section>
</template>

<style scoped>
.thumb-panel {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.thumb-view-switch {
  flex: none;
  margin: var(--mrr-space-1) var(--mrr-space-2);
}

.thumb-items {
  display: contents;
}

.thumb-items--window {
  position: relative;
  display: block;
  flex: none;
  width: 100%;
  overflow-anchor: none;
}

.thumb-items--window .thumb-item {
  position: absolute;
  left: 0;
}

.thumb-items--virtual {
  display: block;
  flex: none;
}

.thumb-strip.is-virtual {
  padding-block: 0;
}

.thumb-strip.is-virtual .thumb-item {
  height: 44px;
  min-height: 44px;
  margin-bottom: 4px;
}

.thumb-strip {
  box-sizing: border-box;
  display: flex;
  flex: 1;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-content: flex-start;
  width: 100%;
  min-width: 0;
  padding: 8px;
  overflow-y: auto;
  scroll-behavior: auto;
  background: var(--surface-muted);
}

.thumb-strip.list {
  flex-flow: column nowrap;
}

.thumb-strip.list .thumb-item {
  grid-template-columns: minmax(0, 1fr);
  gap: 8px;
  align-items: center;
  width: 100% !important;
  min-height: 42px;
  padding: var(--mrr-space-2) var(--mrr-space-3);
}

.thumb-item {
  position: relative;
  box-sizing: border-box;
  display: grid;
  gap: 5px;
  min-width: 0;
  padding: var(--mrr-space-2);
  cursor: pointer;

  /* 双击卡片是「切换选中」手势，禁掉浏览器默认的文本选区（会把页码/类型名拖蓝） */
  user-select: none;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

/* A single fixed-size indicator, shared by preview and keyboard focus. */
.thumb-item::before {
  position: absolute;
  inset: -1px;
  z-index: 1;
  pointer-events: none;
  content: "";
  border: 2px solid var(--color-primary);
  border-radius: inherit;
  opacity: 0;
  transition: none;
}

.thumb-item.active::before,
.thumb-item:focus-visible::before {
  opacity: 1;
}

/* The shared indicator communicates focus on the card. */
.thumb-item:focus-visible {
  outline: none;
}

@media (forced-colors: active) {
  .thumb-item::before {
    border-color: Highlight;
  }
}

.thumb-check:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

.thumb-item:hover {
  border-color: var(--mrr-navigation-active-border);
}

/*
 * 两种「选中」用形态区分：
 * - checked（勾选待复制）→ 面：淡蓝底填充 + 右上角圆点
 * - active（正在预览）→ 线：底色不变，主题色单层描边，立即切换
 * 两者各设不同属性互不覆盖，叠加态自动 = 填充 + 实线圈。
 */
.thumb-item.checked {
  background: var(--mrr-navigation-active);
}

/* A persistent selection dot, independent of the hover metadata and
 * the current-page outline. It never intercepts image interaction. */
.thumb-strip.thumb .thumb-item.checked::after {
  position: absolute;
  top: 6px;
  right: 6px;
  z-index: 3;
  box-sizing: border-box;
  width: 12px;
  height: 12px;
  pointer-events: none;
  content: "";
  background: var(--color-primary);
  border: 2px solid var(--surface);
  border-radius: 50%;
}

@media (forced-colors: active) {
  .thumb-strip.thumb .thumb-item.checked::after {
    forced-color-adjust: none;
    background: Highlight;
    border-color: Canvas;
  }
}

/*
 * 勾选框默认不再带白色实底：选中卡片是浅蓝底，白色角标叠上去会像「两层底色」。
 * 常驻形态只有一层描边（白描边 + 轻投影，暗色影像和浅色卡片上都看得清），
 * 悬停时才填充白色给出可点的暗示；勾选后为主题色实底 + 白勾。
 */
.thumb-check {
  position: relative; /* 行内占位，::after 命中区相对自身扩展 */
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  color: var(--mrr-primary-foreground);
  cursor: pointer;
  background: transparent;
  border: 1.5px solid rgb(255 255 255 / 85%);
  border-radius: var(--mrr-radius-sm);
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

/* 命中区比视觉块大一圈，但只在上下与左侧外扩，不盖住右侧页码的点击范围。 */
.thumb-check::after {
  position: absolute;
  inset: -4px -2px -4px -4px;
  content: "";
  border-radius: inherit;
}

.thumb-check:hover {
  background: rgb(255 255 255 / 86%);
  border-color: rgb(255 255 255 / 95%);
}

.thumb-check[aria-disabled="true"] {
  cursor: not-allowed;
  opacity: 0.5;
}

.thumb-check.checked {
  color: var(--mrr-primary-foreground);
  background: var(--color-primary);
  border-color: var(--color-primary);
  box-shadow: none;
}

/* Reserve the same document frame before and after image decoding.
 * Percentage padding works in the Chrome 86 baseline without aspect-ratio. */
.thumb-media {
  position: relative;
  box-sizing: border-box;
  width: 100%;
  height: 0;
  padding-top: 141.4%;
}

.thumb-media img,
.thumb-image-placeholder {
  position: absolute;
  top: 0;
  left: 0;
  box-sizing: border-box;
  width: 100%;
  height: 100%;
  border-radius: var(--mrr-radius-sm);
}

.thumb-media img {
  display: block;
  object-fit: contain;
  background: var(--surface-alt);
}

/* Static loading surface: decoding or lazy loading must not introduce
 * moving highlights while the reader navigates between pages. */
.thumb-image-placeholder {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: center;
  padding: var(--mrr-space-3);
  font-size: 11px;
  color: var(--mrr-muted-foreground);
  text-align: center;
  background: var(--surface-alt);
  border: 1px dashed var(--divider);
}

.thumb-image-placeholder svg {
  width: 26px;
  height: 26px;
  opacity: 0.62;
}

/*
 * 绝对定位元素 width:auto 时按内容收缩（shrink-to-fit），
 * 只锚定左下角即可让深色背景宽度跟随文字，不再横向撑满整张卡片；
 * max-width 兜底防止类型名过长时溢出卡片，此时 small 走省略号。
 * 遮罩 72% 不透明度：55% 在白底文档影像上会被垫亮成中灰，
 * 白字对比度跌到 3.6/2.9（AA 要求 4.5），72% 后页码 6.3、类型名 5.4。
 */
.thumb-meta {
  position: absolute;
  bottom: 11px;
  left: 11px;
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: calc(100% - 22px);
  padding: 4px 8px;
  background: rgb(15 23 42 / 72%);
  border-radius: var(--mrr-radius-sm);
}

/* No moving overlay in the reading surface. Keyboard focus and touch
 * remain usable even when the mouse is outside the thumbnail. */
@media (hover: hover) {
  .thumb-strip.thumb .thumb-meta {
    pointer-events: none;
    opacity: 0;
  }

  .thumb-strip.thumb .thumb-item:hover .thumb-meta,
  .thumb-strip.thumb .thumb-item:focus-visible .thumb-meta,
  .thumb-strip.thumb .thumb-meta:focus-within {
    pointer-events: auto;
    opacity: 1;
  }
}

/* 缩略图模式下整块悬浮条可点（见 onMetaClick），悬停微亮给出可点暗示 */
.thumb-strip.thumb .thumb-meta {
  cursor: pointer;
}

.thumb-strip.thumb .thumb-meta:hover {
  background: rgb(15 23 42 / 82%);
}

/* 悬浮条压在影像上，文字固定用浅色，不随主题反转（遮罩本身恒为深色）。 */
.thumb-page {
  flex: none;
  font-size: var(--mrr-font-size-xs);
  font-weight: var(--mrr-font-weight-heading);
  font-variant-numeric: tabular-nums;
  color: rgb(255 255 255 / 92%);
}

.thumb-item small {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: 11px;

  /* 白底文档上遮罩会被垫亮，82% 白字才能在遮罩最浅处也保持 5.4:1 对比度 */
  color: rgb(255 255 255 / 82%);
  white-space: nowrap;
}

/*
 * 列表模式没有影像可悬浮，meta 行回到行内样式，
 * 文字色也恢复主题色（列表行的底色是卡片底色而非深遮罩）。
 */
.thumb-strip.list .thumb-meta {
  position: static;
  max-width: 100%;
  padding: 0;
  background: none;
  border-radius: 0;
}

.thumb-strip.list .thumb-check:not(.checked) {
  background: var(--mrr-control-bg);
  border-color: var(--mrr-control-border);
}

.thumb-strip.list .thumb-check:not(.checked):hover {
  background: var(--mrr-control-bg-hover);
  border-color: var(--mrr-control-border-hover);
}

.thumb-strip.list .thumb-page {
  color: var(--text-primary);
}

.thumb-strip.list .thumb-item small {
  color: var(--text-secondary);
}

.thumb-strip.is-empty {
  display: grid;
  place-items: center;
  align-content: center;
}

.thumb-strip.is-empty .thumb-items {
  display: none;
}

.empty-list {
  display: grid;
  gap: var(--mrr-space-2);
  justify-items: center;
  width: 100%;
}

.empty-list,
.load-hint {
  grid-column: 1 / -1;
  padding: 16px 0;
  font-size: 12px;
  color: var(--mrr-muted-foreground);
  text-align: center;
}

@media (max-width: 1100px) {
  .thumb-panel {
    max-height: 240px;
  }

  .thumb-panel.list {
    max-height: 220px;
  }
}
</style>
