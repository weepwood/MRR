<script setup lang="ts">
import type { ArchiveWallArrangement, ArchiveWallDensity } from '../composables/useArchiveLocalPreferences'
import type { SelectionIntent } from '../composables/useSelection'
import type { GalleryImage } from '../types'
import type { ImageShape } from '../utils/image-geometry'
import type { ReaderViewportSession } from '../utils/reader-viewport'
import { useEventListener } from '@vueuse/core'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { useArchiveWallPages } from '../composables/useArchiveWallPages'
import { useImageResourceWindow } from '../composables/useImageResourceWindow'
import { useViewerImageShape } from '../composables/useViewerImageShape'
import { hasLimitedImageCapacity, useWallImageLoader } from '../composables/useWallImageLoader'
import { getTypeLabel, LARGE_ARCHIVE_THRESHOLD } from '../constants'
import { classifyImage, isLoadedImage, isLongImage } from '../utils/image-geometry'
import { focusReadingSurface } from '../utils/reader-focus'
import { createWheelTurnGate } from '../utils/reader-viewport'
import { handleSelectionControlKey } from '../utils/selection-shortcuts'
import { adjacentWallCard, layoutWall, rowAt, WALL_WINDOW_THRESHOLD, wallWindow } from '../utils/wall-grid'
import ArchiveFullscreenViewer from './ArchiveFullscreenViewer.vue'
import PreviewActionBar from './PreviewActionBar.vue'

const props = withDefaults(defineProps<{
  images: GalleryImage[]
  selectedIndex: number
  isSelected: (image: GalleryImage) => boolean
  cardWidth?: number
  density?: ArchiveWallDensity
  arrangement?: ArchiveWallArrangement
  showMeta?: boolean
  selectionEnabled?: boolean
  savingType?: boolean
  loading?: boolean
  switching?: boolean
  showTypeCode?: boolean
}>(), {
  showTypeCode: false,
  cardWidth: 240,
  density: 'comfortable',
  arrangement: 'adaptive',
  showMeta: true,
  selectionEnabled: true,
  savingType: false,
  loading: false,
})

const emit = defineEmits<{
  select: [index: number]
  toggle: [image: GalleryImage, intent?: SelectionIntent]
  cardClick: [index: number, event: MouseEvent]
  saveType: [image: GalleryImage, type: number]
}>()

const cardActionHint = computed(() => props.selectionEnabled
  ? 'Ctrl 或 Command 点选，Shift 范围选中，空格查看大图'
  : '空格查看大图')
const wallScroller = ref<HTMLElement | null>(null)
const loadSentinel = ref<HTMLElement | null>(null)
const { displayedImages, ensureVisible } = useArchiveWallPages(wallScroller, loadSentinel, props)
const cardRefs = ref<(HTMLElement | null)[]>([])
function setCardRef(index: number, element: Element | ComponentPublicInstance | null) {
  cardRefs.value[index] = element instanceof HTMLElement ? element : null
}
const limited = hasLimitedImageCapacity()
const largeArchive = () => props.images.length >= LARGE_ARCHIVE_THRESHOLD
const failedImageKeys = ref<Set<string>>(new Set())
const columnCount = ref(1)
const gridWidth = ref(0)
const viewportHeight = ref(0)
const viewportTop = ref(0)
let paddingTop = 0
let restoreCardFocus = false
const imageShapes = ref<Record<string, ImageShape>>({})
const imageRatios = ref<Record<string, number>>({})
const knownShapes = new Set<string>()
const isImageViewerOpen = ref(false)
const imageViewerIndex = ref(0)
const imageViewerRef = ref<InstanceType<typeof ArchiveFullscreenViewer> | null>(null)
let restoringFocus = false
let resizeObserver: ResizeObserver | null = null
let longNavigationLockUntil = 0

const previewList = computed(() => props.images.map(image => image.imageUrl || ''))
const viewerImage = computed(() => props.images[imageViewerIndex.value] || null)
const viewerLongReader = computed(() => viewerImage.value && isLongImage(imageShapes.value[imageKey(viewerImage.value, imageViewerIndex.value)] || 'normal'))
const viewportSession: ReaderViewportSession = new Map()
const wheelGate = createWheelTurnGate()
const wallGap = computed(() => ({
  compact: 6,
  comfortable: 10,
  spacious: 16,
})[props.density])
const wallStyle = computed(() => ({
  '--archive-wall-card-width': `${props.cardWidth}px`,
  '--archive-wall-gap': `${wallGap.value}px`,
}))

function imageKey(image: GalleryImage, index: number) {
  return String(image.imageUrl || image.id || image.filename || index)
}

function recordShape(key: string, shape: ImageShape) {
  knownShapes.add(key)
  if (shape !== 'normal' && imageShapes.value[key] !== shape) { imageShapes.value[key] = shape }
}

useViewerImageShape(
  () => isImageViewerOpen.value ? viewerImage.value?.imageUrl : undefined,
  url => knownShapes.has(url),
  recordShape,
)

// 只在几何变化时重排。滚动期间通过行坐标查找范围，不再观察数千个卡片节点。
const imageKeys = computed(() => props.images.map(imageKey))
const layout = computed(() => {
  const count = props.images.length
  if (count < WALL_WINDOW_THRESHOLD || !gridWidth.value || !viewportHeight.value || typeof ResizeObserver === 'undefined') { return }
  const widths = imageRatios.value
  const shapes = imageShapes.value
  const sizes = new Map<string, { shape: ImageShape, ratio?: number }>()
  if (props.arrangement === 'adaptive') {
    for (const [key, shape] of Object.entries(shapes)) { sizes.set(key, { shape, ratio: widths[key] }) }
  }
  const keys = sizes.size ? imageKeys.value : undefined
  const grid = layoutWall(count, gridWidth.value, columnCount.value, wallGap.value, keys && (index => sizes.get(keys[index])))
  return { ...grid, viewportHeight: viewportHeight.value }
})
// 虚拟网格只挂载可见原图，直接调度，避免浏览器再次延迟加载。
const scheduleImages = () => (limited && largeArchive()) || !!layout.value
const vWallImage = useWallImageLoader(wallScroller, scheduleImages, limited)
const gridStyle = computed(() => layout.value && ({
  height: `${layout.value.height}px`,
  gridTemplateColumns: `repeat(${layout.value.columns}, minmax(0, 1fr))`,
}))
const windowCards = computed<ReturnType<typeof wallWindow> | undefined>((previous) => {
  if (!layout.value) { return }
  const items = wallWindow(layout.value, viewportTop.value, viewportTop.value + viewportHeight.value, props.selectedIndex)
  if (previous?.length === items.length && items.every((item, i) =>
    item.cell === previous[i].cell && item.mounted === previous[i].mounted)) { return previous }
  return items
})
const shouldMountImage = useImageResourceWindow(wallScroller, () => !layout.value && largeArchive(), '.archive-wall-card', limited ? '0px' : '160px 0px')

function syncViewport() {
  const root = wallScroller.value
  if (root && layout.value) { viewportTop.value = root.scrollTop - paddingTop }
}
useEventListener(wallScroller, 'scroll', syncViewport, { passive: true })

function createCard(image: GalleryImage, page: number, shape: ImageShape, ratio: number | undefined, span: number, position?: ReturnType<typeof wallWindow>[number]) {
  return {
    image,
    src: image.imageUrl,
    page,
    code: image.btype,
    showCode: props.showTypeCode,
    type: getTypeLabel(image.btype, props.showTypeCode),
    shape,
    ratio,
    span,
    position,
    style: {
      'top': position ? `${position.y}px` : undefined,
      'gridColumn': position ? `${position.cell.column + 1} / span ${position.cell.span}` : span ? `span ${span}` : undefined,
      '--wall-image-ratio': ratio ? String(ratio) : undefined,
      '--wall-image-padding': ratio ? `${100 / ratio}%` : undefined,
    },
  }
}

// 追加一批或读到一张宽图时，复用未变卡片，避免全墙 v-memo 失效。
// 外层仍以本次 images 数组为边界，换档和筛选后会重新绑定卡片引用。
const cards = computed<ReturnType<typeof createCard>[]>((previous) => {
  const uniform = props.arrangement === 'uniform'
  const showCode = props.showTypeCode
  const positions = windowCards.value
  const visible = positions ? positions.map(item => props.images[item.index]) : displayedImages.value
  return visible.map((image, offset) => {
    const position = positions?.[offset]
    const index = position?.index ?? offset
    const key = imageKey(image, index)
    const shape = uniform ? 'normal' : imageShapes.value[key] || 'normal'
    const ratio = shape === 'wide' || shape === 'ultrawide' ? imageRatios.value[key] : undefined
    const span = shape === 'wide' ? Math.min(2, columnCount.value) : 0
    const page = image.pages ?? index + 1
    const old = previous?.[offset]
    if (old && old.position?.cell === position?.cell && old.position?.mounted === position?.mounted
      && old.image === image && old.src === image.imageUrl && old.page === page && old.code === image.btype && old.showCode === showCode && old.shape === shape
      && old.ratio === ratio && old.span === span) { return old }
    return createCard(image, page, shape, ratio, span, position)
  })
})
// 保留单层网格和原档下标。滚动时仅更新受影响的分组，避免为每张离屏卡片反复读取响应式属性。
const checkedPages = computed(() => cards.value.map(card => props.selectionEnabled && props.isSelected(card.image)))
const rowGroups = computed(() => {
  const items = cards.value
  const source = props.images
  const size = 40
  return Array.from({ length: Math.ceil(items.length / size) }, (_, group) => {
    const start = group * size
    const batch = items.slice(start, start + size)
    return computed(() => {
      const { selectedIndex, selectionEnabled, showMeta } = props
      const selection = checkedPages.value
      return batch.map((card, offset) => {
        const index = card.position?.index ?? start + offset
        const key = card.image.id || card.image.filename || index
        const active = index === selectedIndex
        const checked = selection[start + offset]
        const failed = !card.src || failedImageKeys.value.has(card.src)
        const mounted = card.position?.mounted ?? shouldMountImage(cardRefs.value[index])
        const state = failed ? 'failed' : mounted ? 'mounted' : 'pending'
        // 换档时即使卡片编号相同，也要重新绑定引用与事件。
        const memo = [source, card, active, checked, state, selectionEnabled, showMeta]
        return { card, index, key, active, checked, state, memo }
      })
    })
  })
})
const wallRows = computed(() => rowGroups.value.flatMap(group => group.value))

function retryImage(image: GalleryImage, index: number) {
  if (index === props.selectedIndex) { cardRefs.value[index]?.focus({ preventScroll: true }) }
  const next = new Set(failedImageKeys.value)
  next.delete(imageKey(image, index))
  failedImageKeys.value = next
}

function currentImage(event: Event, image: GalleryImage, index: number) {
  const target = event.target
  return target instanceof HTMLImageElement && props.images[index] === image
    && cardRefs.value[index]?.contains(target) && target.getAttribute('src') === image.imageUrl
}

function markImageFailed(event: Event, image: GalleryImage, index: number) {
  if (!currentImage(event, image, index)) { return }
  const next = new Set(failedImageKeys.value)
  next.add(imageKey(image, index))
  failedImageKeys.value = next
}

/* 常规影像直接打标；仅特殊比例更新响应式布局。 */
function onImgLoad(event: Event, image: GalleryImage, index: number) {
  const target = event.target as HTMLImageElement
  if (target.naturalWidth > 0 && currentImage(event, image, index)) {
    target.classList.add('is-loaded')
    const shape = classifyImage(target.naturalWidth, target.naturalHeight)
    const key = imageKey(image, index)
    recordShape(key, shape)
    if ((shape === 'wide' || shape === 'ultrawide') && imageRatios.value[key] !== target.naturalWidth / target.naturalHeight) {
      imageRatios.value[key] = target.naturalWidth / target.naturalHeight
    }
  }
}

function selectImage(index: number) {
  ensureVisible(index)
  emit('select', index)
}

function onCardFocus(index: number) {
  if (restoringFocus || isImageViewerOpen.value || index === props.selectedIndex) { return }
  selectImage(index)
}

function isPageReady(image: GalleryImage | null, index: number) {
  if (props.selectedIndex !== index || props.images[index] !== image || !image?.imageUrl) { return false }
  if (isImageViewerOpen.value) { return imageViewerRef.value?.isReadyFor(image.imageUrl, index) === true }
  return isLoadedImage(cardRefs.value[index]?.querySelector('img'), image.imageUrl)
}

function openImageViewer(index: number) {
  const image = props.images[index]
  if (!isPageReady(image, index)) {
    return
  }
  selectImage(index)
  imageViewerIndex.value = index
  isImageViewerOpen.value = true
}

function closeImageViewer() {
  if (!isImageViewerOpen.value) { return }
  // 只忽略查看器卸载时焦点陷阱还给旧卡片的那次 focus，不吞掉之后的 Tab。
  restoringFocus = true
  isImageViewerOpen.value = false
  const image = viewerImage.value
  void nextTick(() => {
    restoringFocus = false
    if (image && props.images[props.selectedIndex] === image) { revealCurrent(true) }
  })
}

defineExpose({
  isImageViewerOpen,
  isPageReady,
  revealCurrent,
  keepTargetVisible,
  isCurrentVisible,
  focusReader() {
    if (wallScroller.value) { focusReadingSurface(wallScroller.value) }
  },
  openImageViewer: (index?: number) => openImageViewer(index ?? props.selectedIndex),
  closeImageViewer,
})

function handleImageViewerSwitch(index: number) {
  imageViewerIndex.value = index
  selectImage(index)
}

/** 全屏里的翻页工具条：同步卡片选中态，并驱动 ElImageViewer 切到同一张。 */
function navigateViewer(delta: number) {
  if (!props.images.length) {
    return
  }
  const next = Math.min(props.images.length - 1, Math.max(0, imageViewerIndex.value + delta))
  if (next === imageViewerIndex.value) {
    return
  }
  imageViewerIndex.value = next
  selectImage(next)
  nextTick(() => imageViewerRef.value?.setActiveItem(next))
}

function navigateLongViewer(delta: number) {
  if (Date.now() < longNavigationLockUntil) { return }
  longNavigationLockUntil = Date.now() + 300
  navigateViewer(delta)
}

function toggleViewerImage(intent?: SelectionIntent) {
  const image = viewerImage.value
  if (!image || !props.selectionEnabled) {
    return
  }
  emit('toggle', image, intent)
}

function toggleImage(image: GalleryImage | undefined, index: number, intent?: SelectionIntent) {
  if (!image || !props.selectionEnabled) {
    return
  }
  selectImage(index)
  emit('toggle', image, intent)
}

function onCardClick(index: number, event: MouseEvent) {
  ensureVisible(index)
  emit('cardClick', index, event)
}

// macOS Ctrl+left click arrives as contextmenu, with no click event.
function onCardContextMenu(index: number, event: MouseEvent) {
  if (!event.ctrlKey || event.button !== 0 || (event.target instanceof Element && event.target.closest('.thumb-check, .archive-wall-check'))) {
    return
  }
  event.preventDefault()
  emit('cardClick', index, event)
}

// Metadata is part of the card. Only the explicit checkbox toggles
// without modifiers; a plain click on the card merely moves the anchor.
function onMetaClick(image: GalleryImage | undefined, index: number, event: MouseEvent) {
  if (!image) {
    return
  }
  event.stopPropagation()
  onCardClick(index, event)
}

function updateColumnCount() {
  const container = wallScroller.value
  // 非活动标签隐藏时沿用上次几何，避免零尺寸让已展开的整档重新挂载。
  if (!container?.clientWidth || !container.clientHeight) { return }
  const style = getComputedStyle(container)
  const width = container.clientWidth - Number.parseFloat(style.paddingLeft) - Number.parseFloat(style.paddingRight)
  paddingTop = Number.parseFloat(style.paddingTop) || 0
  gridWidth.value = width > 0 ? width : 0
  viewportHeight.value = container.clientHeight
  columnCount.value = Math.max(1, Math.floor((width + wallGap.value) / (props.cardWidth + wallGap.value)))
  syncViewport()
}

// 与全景容器的 scroll-padding 共用浮层留白，只移动本容器，不滚动外层页面。
function currentBounds() {
  const root = wallScroller.value
  const card = cardRefs.value[props.selectedIndex]
  if (!root || !card?.isConnected || isImageViewerOpen.value) { return }
  const top = root.getBoundingClientRect().top + root.clientTop
  const clearance = Number.parseFloat(getComputedStyle(root).scrollPaddingBottom) || 0
  return { root, card, rect: card.getBoundingClientRect(), top, bottom: top + root.clientHeight - clearance }
}

function isCurrentVisible(image: GalleryImage | null, index: number) {
  if (props.selectedIndex !== index || props.images[index] !== image) { return false }
  if (isImageViewerOpen.value) { return imageViewerIndex.value === index }
  const bounds = currentBounds()
  return !!bounds && bounds.rect.bottom > bounds.top && bounds.rect.top < bounds.bottom
}

function revealCurrent(focus = false) {
  const bounds = currentBounds()
  if (!bounds) { return }
  const { root, card, rect, top, bottom } = bounds
  // 卡片比可读区高时优先露出底部勾选框。
  if (rect.bottom > bottom || rect.height > bottom - top) {
    root.scrollTop += Math.ceil(rect.bottom - bottom)
  }
  else if (rect.top < top) {
    root.scrollTop += Math.floor(rect.top - top)
  }
  syncViewport()
  if (focus) { card.focus({ preventScroll: true }) }
}

// 工具栏可能晚于卡片测得新高度。虚拟网格的直达目标即使尚无焦点，也要避开新增遮挡。
function keepTargetVisible(growth: number) {
  const root = wallScroller.value
  if (!root || isImageViewerOpen.value) { return }
  // End 对齐的是末行底边，滚动区末端还包括容器本身的内边距。
  const padding = Number.parseFloat(getComputedStyle(root).paddingBottom) || 0
  if (root.scrollHeight - root.clientHeight - root.scrollTop <= growth + padding + 1) {
    root.scrollTop = root.scrollHeight
    return
  }
  const card = cardRefs.value[props.selectedIndex]
  if (!layout.value && !card?.contains(document.activeElement)) { return }
  const bounds = currentBounds()
  if (bounds && bounds.rect.bottom > bounds.bottom && bounds.rect.bottom <= bounds.bottom + growth + 1) {
    revealCurrent()
  }
}

function focusCard(index: number) {
  if (!props.images.length) {
    return
  }
  const nextIndex = Math.min(props.images.length - 1, Math.max(0, index))
  selectImage(nextIndex)
  if (nextIndex === props.selectedIndex) { revealCurrent(true) }
}

// 网格按源顺序逐行排列，宽图可跨列。只读取本行到相邻行的实际位置，
// 越过相邻行即停止，避免缓存过期或对整档测量和排序。
function adjacentRow(index: number, direction: -1 | 1) {
  if (layout.value) { return adjacentWallCard(layout.value, index, direction) }
  const current = cardRefs.value[index]?.getBoundingClientRect()
  if (!current) { return index }
  const center = current.left + current.width / 2
  const cards = cardRefs.value
  let row: number | undefined
  let nearest: number | undefined
  let distance = Infinity
  for (let i = index + direction; i >= 0 && i < cards.length; i += direction) {
    const rect = cards[i]?.getBoundingClientRect()
    if (!rect) { continue }
    const delta = (rect.top - current.top) * direction
    if (delta <= 2) { continue }
    row ??= delta
    if (delta > row + 2) { break }
    const offset = Math.abs(rect.left + rect.width / 2 - center)
    // 等距时仍取原档顺序靠前的卡片，包括向上逆序扫描。
    if (offset < distance || (offset === distance && direction < 0)) {
      distance = offset
      nearest = i
    }
  }
  return nearest ?? Math.min(props.images.length - 1, Math.max(0, index + direction * columnCount.value))
}

function onItemKeydown(index: number, event: KeyboardEvent) {
  // Enter/Space 已由页面级快捷键统一接管（回车=选中，Shift+回车=取消当前预览图、空格=开关全屏），
  // 不能在这里拦冒泡；卡片只负责方向键/Home/End 的网格移动（拦截冒泡防止页面重复导航）。
  let nextIndex: number | null = null
  if (event.key === 'ArrowLeft') {
    nextIndex = index - 1
  }
  else if (event.key === 'ArrowRight') {
    nextIndex = index + 1
  }
  else if (event.key === 'ArrowUp') {
    nextIndex = adjacentRow(index, -1)
  }
  else if (event.key === 'ArrowDown') {
    nextIndex = adjacentRow(index, 1)
  }
  else if (event.key === 'Home') {
    nextIndex = 0
  }
  else if (event.key === 'End') {
    nextIndex = props.images.length - 1
  }

  if (nextIndex !== null) {
    event.preventDefault()
    // 只拦方向键/Home/End 的冒泡（防页面级监听重复导航）；Enter/Space 必须放行给全局快捷键
    event.stopPropagation()
    focusCard(nextIndex)
  }
}

watch(() => props.images, () => {
  failedImageKeys.value = new Set()
  const keys = new Set(props.images.map(imageKey))
  imageShapes.value = Object.fromEntries(Object.entries(imageShapes.value).filter(([key]) => keys.has(key)))
  imageRatios.value = Object.fromEntries(Object.entries(imageRatios.value).filter(([key]) => keys.has(key)))
  for (const key of viewportSession.keys()) { if (!keys.has(key)) { viewportSession.delete(key) } }
  for (const key of knownShapes) { if (!keys.has(key)) { knownShapes.delete(key) } }
  cardRefs.value = []
})

watch(() => props.selectedIndex, (index) => {
  restoreCardFocus = !!layout.value && !!wallScroller.value?.contains(document.activeElement)
  ensureVisible(index)
  // 键盘左右键等外部翻页也要带动已打开的全屏查看器，避免工具条显示的页码与画面对不上
  if (isImageViewerOpen.value && index !== imageViewerIndex.value) {
    imageViewerIndex.value = index
    nextTick(() => imageViewerRef.value?.setActiveItem(index))
  }
})
watch([() => props.cardWidth, () => props.density], () => nextTick(updateColumnCount))

// 先扩展渲染批次，再按本次渲染的索引定位。滚轮浏览和选页变化不触发定位。
watch([wallScroller, () => props.images, () => props.selectedIndex], ([root, , index]) => {
  const restore = restoreCardFocus
  restoreCardFocus = false
  if (!root || isImageViewerOpen.value) { return }
  const active = document.activeElement
  if (cardRefs.value[index]?.contains(active)) { return }
  if (index > 0 || root.scrollTop > 0 || root.contains(active) || restore) { revealCurrent(restore || root.contains(active)) }
}, { flush: 'post' })

// 重排先保护原本可读的当前卡片。手动滚远时跟随首行，避免被离屏焦点拉回。
watch([layout, () => props.images], ([next, source], [old, previous]) => {
  const root = wallScroller.value
  if (!root || !next) { return }
  if (old && previous === source && !isImageViewerOpen.value) {
    const top = viewportTop.value
    const active = old.cells[props.selectedIndex]
    if (active) {
      const y = old.rows[active.row].top
      if (y >= top - 1 && y + active.height <= top + old.viewportHeight + 1) {
        revealCurrent()
        return
      }
    }
    const row = old.rows[rowAt(old.rows, top)]
    const anchor = next.cells[row.start]
    if (top > 0 && top + old.viewportHeight >= old.height) {
      root.scrollTop = root.scrollHeight
    }
    else if (top > 0 && anchor) {
      const target = next.rows[anchor.row]
      root.scrollTop = paddingTop + target.top + Math.min(top - row.top, target.height - 1)
    }
  }
  syncViewport()
}, { flush: 'post' })

onMounted(() => {
  updateColumnCount()
  if (typeof ResizeObserver !== 'undefined' && wallScroller.value) {
    resizeObserver = new ResizeObserver(updateColumnCount)
    resizeObserver.observe(wallScroller.value)
  }
})

onUnmounted(() => {
  resizeObserver?.disconnect()
})
</script>

<template>
  <section
    ref="wallScroller"
    v-loading="props.loading"
    class="archive-wall archive-scroll-region mrr-focus-surface"
    tabindex="-1"
    :style="wallStyle"
    aria-label="影像全景平铺"
  >
    <div v-if="props.images.length" class="archive-wall-grid" :class="{ windowed: layout }" :style="gridStyle">
      <article
        v-for="{ card, index, key, active, checked, state, memo } in wallRows"
        :key="key"
        :ref="(element: Element | ComponentPublicInstance | null) => setCardRef(index, element)"
        v-memo="memo"
        class="archive-wall-card"
        :data-wall-index="index"
        :class="{
          active,
          [`shape-${card.shape}`]: true,
          checked,
        }"
        :style="card.style"
        role="button"
        :aria-current="active ? 'true' : undefined"
        :aria-pressed="props.selectionEnabled ? checked : undefined"
        :aria-label="`第 ${index + 1} 张影像，${card.type}。${cardActionHint}`"
        :tabindex="active ? 0 : -1"
        @focus="onCardFocus(index)"
        @click="onCardClick(index, $event)"
        @contextmenu="onCardContextMenu(index, $event)"
        @keydown="onItemKeydown(index, $event)"
      >
        <div class="archive-wall-image-stage">
          <div
            v-if="state === 'failed'"
            class="archive-wall-placeholder"
            role="group"
            :aria-label="`第 ${index + 1} 张影像加载失败`"
          >
            <svg viewBox="0 0 48 48" aria-hidden="true">
              <path d="M8 11a3 3 0 0 1 3-3h26a3 3 0 0 1 3 3v19.76l-6.06-6.06a2 2 0 0 0-2.82 0l-2.4 2.4-6.68-6.68a2 2 0 0 0-2.82 0L8 31.64V11Zm0 26.28 12.64-12.64 6.68 6.68a2 2 0 0 0 2.82 0l2.4-2.4L40 36.4v.6a3 3 0 0 1-3 3H11a3 3 0 0 1-3-3v.28ZM31 18a3 3 0 1 0 0-6 3 3 0 0 0 0 6Z" fill="currentColor" />
            </svg>
            <strong>加载失败</strong>
            <el-button v-if="card.src" size="small" :tabindex="active ? 0 : -1" @click.stop="retryImage(card.image, index)" @keydown.stop>
              重试
            </el-button>
          </div>
          <img
            v-else-if="state === 'mounted'"
            :key="card.src"
            v-wall-image="card.src"
            :alt="`第 ${index + 1} 张影像`"
            draggable="false"
            :loading="scheduleImages() ? 'eager' : 'lazy'"
            decoding="async"
            @load="onImgLoad($event, card.image, index)"
            @error="markImageFailed($event, card.image, index)"
          >
        </div>

        <!-- meta 悬浮在影像左下角，结构与缩略图条一致：勾选框 + 页码 + 类型 -->
        <footer
          v-if="props.showMeta || props.selectionEnabled"
          class="archive-wall-meta"
          :class="{ 'wall-meta--interactive': props.selectionEnabled }"
          @click="onMetaClick(card.image, index, $event)"
        >
          <button
            v-if="props.selectionEnabled"
            type="button"
            class="archive-wall-check"
            :tabindex="active ? 0 : -1"
            aria-keyshortcuts="Enter Shift+Enter Space"
            :class="{ checked }"
            :aria-label="checked ? `取消选择第 ${index + 1} 张影像` : `选择第 ${index + 1} 张影像`"
            :aria-pressed="checked"
            @keydown="handleSelectionControlKey($event, intent => toggleImage(card.image, index, intent))"
            @click.stop="toggleImage(card.image, index)"
          >
            <svg v-if="checked && (active || state !== 'pending')" viewBox="0 0 16 16" width="10" height="10" aria-hidden="true">
              <path d="M13.485 4.485a1 1 0 0 1 0 1.415l-6.5 6.5a1 1 0 0 1-1.414 0l-3-3a1 1 0 1 1 1.414-1.414L6.278 10.586l5.793-5.793a1 1 0 0 1 1.414 0z" fill="currentColor" />
            </svg>
          </button>
          <template v-if="props.showMeta && (active || state !== 'pending')">
            <strong>P{{ card.page }}</strong>
            <span>{{ card.type }}</span>
          </template>
        </footer>
      </article>
    </div>

    <div v-else-if="switching" class="history-loading" role="status">
      <span>正在读取影像…</span>
    </div>
    <AppEmpty v-else icon="i-lucide:image-off" description="当前类型暂无影像" />

    <div
      v-if="!layout && displayedImages.length < props.images.length"
      ref="loadSentinel"
      class="archive-wall-load-sentinel"
    >
      正在加载更多（{{ displayedImages.length }}/{{ props.images.length }}）
    </div>

    <ArchiveFullscreenViewer
      v-if="isImageViewerOpen"
      ref="imageViewerRef"
      :show-type-code="props.showTypeCode"
      :urls="previewList"
      :index="imageViewerIndex"
      :is-long="Boolean(viewerLongReader)"
      :session="viewportSession"
      :wheel-gate="wheelGate"
      @close="closeImageViewer"
      @switch="handleImageViewerSwitch"
      @navigate="navigateLongViewer"
    >
      <template #business="{ item, compact, menu, ready }">
        <PreviewActionBar
          v-if="viewerImage"
          inline
          :ready="ready"
          :item="item"
          :compact="compact"
          :menu="menu"
          :image="viewerImage"
          :index="imageViewerIndex"
          :total="props.images.length"
          :is-selected="props.isSelected(viewerImage)"
          :show-selection-status="props.selectionEnabled"
          :saving-type="props.savingType"
          :show-type-code="props.showTypeCode"
          @save-type="(image, type) => emit('saveType', image, type)"
          @navigate="navigateViewer"
          @toggle="toggleViewerImage"
        />
      </template>
    </ArchiveFullscreenViewer>
  </section>
</template>

<style scoped>
.archive-wall {
  box-sizing: border-box;
  width: 100%;
  height: 100%;
  min-height: 0;
  padding: var(--mrr-space-3);
  overflow: auto;
  background: var(--surface-muted);
  border: 1px solid var(--divider);
  border-radius: var(--mrr-radius-card);
}

.archive-wall-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(var(--archive-wall-card-width), 100%), 1fr));
  gap: var(--archive-wall-gap);
  align-items: start;
}

.archive-wall-grid.windowed {
  position: relative;
  overflow-anchor: none;
}

.archive-wall-grid.windowed > .archive-wall-card {
  position: absolute;
  right: 0;
  left: 0;
}

.archive-wall-card {
  position: relative;
  box-sizing: border-box;
  min-width: 0;
  overflow: hidden;
  cursor: pointer;
  user-select: none;
  outline: none;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out), box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.archive-wall-card:hover {
  border-color: var(--mrr-navigation-active-border);
  box-shadow: var(--mrr-shadow-sm);
}

/* The selected surface and corner dot are separate from keyboard focus. */
.archive-wall-card.checked {
  background: var(--mrr-navigation-active);
}

.archive-wall-card.checked::after {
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
  .archive-wall-card.checked::after {
    forced-color-adjust: none;
    background: Highlight;
    border-color: Canvas;
  }
}

.archive-wall-card.active,
.archive-wall-card:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

/* 勾选框与缩略图条同一形态：行内 16px，常驻只有白描边，悬停才填充白色，勾选后主题色实底。 */
.archive-wall-check {
  position: relative; /* 行内占位，::after 命中区相对自身扩展 */
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  padding: 0;
  color: var(--mrr-primary-foreground);
  cursor: pointer;
  background: transparent;
  border: 1.5px solid rgb(255 255 255 / 85%);
  border-radius: var(--mrr-radius-sm);
}

/* 全选时只为正在交互的卡片做颜色过渡，避免屏外数千个勾选框同时启动动画。 */
.archive-wall-card:hover .archive-wall-check,
.archive-wall-card:focus-within .archive-wall-check {
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

/* 命中区比视觉块大一圈，但只在上下与左侧外扩，不盖住右侧页码的点击范围。 */
.archive-wall-check::after {
  position: absolute;
  inset: -4px -2px -4px -4px;
  content: "";
  border-radius: inherit;
}

.archive-wall-check:hover {
  background: rgb(255 255 255 / 86%);
  border-color: rgb(255 255 255 / 95%);
}

.archive-wall-check.checked {
  color: var(--mrr-primary-foreground);
  background: var(--color-primary);
  border-color: var(--color-primary);
  box-shadow: none;
}

.archive-wall-check:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 2px;
}

.archive-wall-image-stage {
  position: relative;
  min-width: 0;
  min-height: 0;
  aspect-ratio: 3 / 4;
  overflow: hidden;
  cursor: pointer;
  background: var(--surface-alt);
}

/* Preserve source order; never use dense packing. Wide strips use more
 * horizontal room, vertical strips grow to a bounded preview height. */
.archive-wall-card.shape-ultrawide {
  grid-column: 1 / -1;
}

.shape-wide .archive-wall-image-stage {
  aspect-ratio: var(--wall-image-ratio, 2 / 1);
}

.shape-ultrawide .archive-wall-image-stage {
  aspect-ratio: var(--wall-image-ratio, 5 / 1);
}

.shape-tall .archive-wall-image-stage {
  max-height: 720px;
  aspect-ratio: 1 / 2;
}

/* Keep intrinsic scan dimensions out of grid sizing. The image and fallback
 * occupy the exact same reserved stage, even for very tall/wide scans. */
.archive-wall-image-stage > img,
.archive-wall-image-stage > .archive-wall-placeholder {
  position: absolute;
  inset: 0;
  box-sizing: border-box;
  width: 100%;
  height: 100%;
}

.archive-wall-image-stage img {
  display: block;
  object-fit: contain;
}

/* Chrome 86 不支持 aspect-ratio，按卡片宽度预留相同的 3:4 影像区域。 */
@supports not (aspect-ratio: 3 / 4) {
  .archive-wall-image-stage {
    display: block;
    height: 0;
    padding-top: 133.3333%;
  }

  .shape-wide .archive-wall-image-stage { padding-top: var(--wall-image-padding, 50%); }
  .shape-ultrawide .archive-wall-image-stage { padding-top: var(--wall-image-padding, 20%); }
  .shape-tall .archive-wall-image-stage { padding-top: min(200%, 720px); }

  .archive-wall-image-stage > img,
  .archive-wall-image-stage > .archive-wall-placeholder {
    position: absolute;
    top: 0;
    left: 0;
    width: 100%;
    height: 100%;
  }
}

/* 未加载完成时显示低频微光占位，加载后由图像内容覆盖（关动效时为静态占位底色） */
.archive-wall-image-stage img:not([src]) {
  visibility: hidden;
}

.archive-wall-image-stage img[loading="lazy"][src]:not(.is-loaded) {
  background-color: var(--surface-alt);
  background-image: linear-gradient(100deg, transparent 30%, rgb(255 255 255 / 45%) 50%, transparent 70%);
  background-size: 220% 100%;
  animation: var(--mrr-motion-decor, wall-shimmer var(--mrr-motion-loop-soft, 1.5s) linear infinite);
}

@keyframes wall-shimmer {
  from { background-position: 180% 0; }
  to { background-position: -80% 0; }
}

/*
 * 悬停不再放大影像：1% 缩放会让扫描件文字发生亚像素重采样、短暂发虚，
 * 对「看清病案内容」是负收益。悬停反馈由卡片描边与投影承担。
 */

.archive-wall-placeholder {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: center;
  justify-content: center;
  color: var(--text-tertiary);
}

.archive-wall-placeholder svg {
  width: 42px;
  height: 42px;
  opacity: 0.6;
}

.archive-wall-placeholder strong {
  font-size: 12px;
}

/*
 * meta 悬浮条与 ThumbStrip 同款：只锚定左下角、宽度贴内容（shrink-to-fit），
 * 72% 深遮罩上白字（白底文档不垫灰，对比度页码 6.3 / 类型名 5.4）。
 */
.archive-wall-meta {
  position: absolute;
  bottom: 11px;
  left: 11px;
  z-index: 2;
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: calc(100% - 22px);
  padding: 4px 8px;
  background: rgb(15 23 42 / 72%);
  border-radius: var(--mrr-radius-sm);
}

@media (hover: hover) {
  .archive-wall-meta {
    pointer-events: none;
    opacity: 0;
  }

  .archive-wall-card:hover .archive-wall-meta,
  .archive-wall-card:focus-visible .archive-wall-meta,
  .archive-wall-meta:focus-within {
    pointer-events: auto;
    opacity: 1;
  }
}

/* 开启选择时整条可点（见 onMetaClick），悬停微亮给出可点暗示 */
.archive-wall-meta.wall-meta--interactive {
  cursor: pointer;
}

.archive-wall-meta.wall-meta--interactive:hover {
  background: rgb(15 23 42 / 82%);
}

.archive-wall-meta strong {
  flex: none;
  font-size: 12px;
  font-weight: 800;
  color: rgb(255 255 255 / 92%);
}

.archive-wall-meta span {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: 11px;
  color: rgb(255 255 255 / 82%);
  white-space: nowrap;
}

.archive-wall-load-sentinel {
  padding: 20px 0 4px;
  font-size: 12px;
  color: var(--text-tertiary);
  text-align: center;
}

/* stylelint-disable-next-line media-feature-range-notation -- Chrome 86 不支持范围媒体查询 */
@media (max-width: 720px) {
  .archive-wall {
    padding: 8px;
  }
}
</style>
