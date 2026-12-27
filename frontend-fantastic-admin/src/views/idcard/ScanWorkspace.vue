<script setup lang="ts">
import type { PatientSearchRecord } from '@/api/modules/search'
import type { BAHImageData } from '@/api/types'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, onUnmounted, ref, watch } from 'vue'
import { getImgApiByBah, updateImageType } from '@/api/modules/image'
import { getBAHByIdCard } from '@/api/modules/search'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrTooltip from '@/components/MrrTooltip/index.vue'
import { getMedicalRecordTypeLabel, MEDICAL_RECORD_TYPE_CODES } from '@/constants/medical-record-types'
import { Z_INDEX } from '@/constants/z-index'
import { clearArchiveCaseLocalState } from '@/utils/archive-local-state'
import { observeImageEncounter, readEncounterIdentity } from '@/utils/encounter-read-identity'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import ThumbWindow from './ThumbWindow.vue'

defineOptions({ name: 'ScanImgPage' })

const props = defineProps<{ idCard: string }>()
// 身份证只由当前查询页面内存传入，不读取路由。
const emit = defineEmits<{ denied: [] }>()
const lookupController = new AbortController()
const lookupFailed = ref(false)
// ==================== 图片扩展类型 ====================
interface GalleryImage extends BAHImageData {
  cx?: string
  blobUrl?: string
  ossUrl?: string
  // 加载失败必须显式标记：失败图若伪装成空白页，核对时会把损坏/缺失页误判为无内容（VIEWER-08）。
  loadFailed?: boolean
  // 重试计数拼进 el-image 的 key，递增即强制重挂组件重新加载，而不是只改回同一个 src。
  loadRetryCount?: number
}

// ==================== 基础状态 ====================
const images = ref<GalleryImage[]>([])
const loading = ref(false)
const errorMsg = ref('')
const selectedType = ref<number | 'all'>('all')
const searchBah = ref('')
const initDone = ref(false)
let disposed = false
let imageRequestId = 0
let idLookupVersion = 0

// ==================== 身份证相关 ====================
const accessDenied = ref(false)
const canRead = computed(() => !accessDenied.value && hasPermission('record:read') && hasPermission('search:read'))
const canEdit = computed(() => canRead.value && hasPermission('record:edit'))
const idCardParam = computed(() => canRead.value ? props.idCard : '')
// 脱敏显示（保留前3位和后4位）
const displayIdCard = computed(() => {
  const v = idCardParam.value
  if (v.length <= 7) { return v }
  return `${v.slice(0, 3)}${'*'.repeat(v.length - 7)}${v.slice(-4)}`
})

// ==================== 病案号范围 ====================
const startBah = ref('00787327')
const endBah = ref('00855320')
const contentNotice = ref(`查询 2018 - 2020 期间的住院记录，目前可访问的病案区间为 [${startBah.value}, ${endBah.value}]`)

// ==================== 身份证查询 ====================
const idSearchResults = ref<PatientSearchRecord[]>([])
const idSearchLoading = ref(false)
const selectedRecord = ref<PatientSearchRecord | null>(null)

// ==================== 图片查看器 ====================
const selectedImageIndex = ref(0)
const thumbWindow = ref<{ reveal: (index: number, focus?: boolean) => void, containsFocus: () => boolean | undefined }>()
const THUMBS_VIEW_MODE_KEY = 'pmr.thumbsViewMode'
const thumbsViewMode = ref<'icons' | 'details'>('icons')

// ==================== 类型选择器 ====================
const showTypePicker = ref(false)
const typeOptions = MEDICAL_RECORD_TYPE_CODES
const typePickerToggleRef = ref<HTMLButtonElement | null>(null)
const typePickerRef = ref<HTMLElement | null>(null)

function hideTypePicker() { showTypePicker.value = false }
function handleDocumentClick() { hideTypePicker() }

// 浮层此前没有任何入口置 true，是不可达死代码；现在由信息条上的真实按钮切换。
// 打开后把焦点移入第一个选项、Esc 关闭并归还焦点，否则键盘用户的 Tab 顺序仍留在主文档流（A11Y-01）。
async function toggleTypePicker() {
  showTypePicker.value = !showTypePicker.value
  if (!showTypePicker.value) { return }
  await nextTick()
  typePickerRef.value?.querySelector<HTMLElement>('.type-option')?.focus()
}

function closeTypePickerWithFocusRestore() {
  hideTypePicker()
  typePickerToggleRef.value?.focus()
}

onMounted(() => { document.addEventListener('click', handleDocumentClick) })
onUnmounted(() => { document.removeEventListener('click', handleDocumentClick) })

// ==================== 透明占位图 ====================
const transparentPixel = 'data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=='

// ==================== 计算属性 ====================
const filteredImages = computed(() =>
  selectedType.value === 'all'
    ? images.value
    : images.value.filter(img => img.btype === selectedType.value),
)

const isLoading = computed(() => loading.value)

const typeDisplayList = computed(() => {
  const counts = new Map<number, number>()
  for (const img of images.value) {
    const t = img.btype as number
    counts.set(t, (counts.get(t) || 0) + 1)
  }
  return MEDICAL_RECORD_TYPE_CODES.map(type => ({ type, count: counts.get(type) || 0 }))
})

const currentImage = computed<GalleryImage | null>(() => filteredImages.value[selectedImageIndex.value] || null)
const previewList = computed(() => filteredImages.value.map(img => img.blobUrl || transparentPixel))

// ==================== 全屏预览 ====================
const isPreviewOpen = ref(false)
const previewCurrentIndex = ref(0)
const currentPreviewImage = computed<GalleryImage | null>(() => filteredImages.value[previewCurrentIndex.value] || null)

function onViewerShow() {
  isPreviewOpen.value = true
  previewCurrentIndex.value = selectedImageIndex.value
}

function onViewerSwitch(newIndex: number) {
  if (typeof newIndex === 'number' && Number.isFinite(newIndex)) {
    previewCurrentIndex.value = newIndex
  }
}

function onViewerClose() {
  const idx = previewCurrentIndex.value
  if (typeof idx === 'number' && idx >= 0 && idx < filteredImages.value.length) {
    selectImage(idx, 'keyboard')
  }
  isPreviewOpen.value = false
}

// ==================== 数据加载 ====================
async function loadImages() {
  if (disposed || !canRead.value || !searchBah.value) { return }
  const requestId = ++imageRequestId
  const isCurrent = () => !disposed && requestId === imageRequestId
  loading.value = true
  errorMsg.value = ''
  try {
    const response = await getImgApiByBah(searchBah.value)
    if (!isCurrent()) { return }
    const rawList = response.data
    if (!Array.isArray(rawList)) { throw new Error('影像响应格式异常') }
    if (rawList.length && !observeImageEncounter(rawList, { bah: searchBah.value })) {
      images.value = []
      errorMsg.value = '影像编号与当前病案不一致，请重新核实'
      return
    }
    images.value = rawList.map((item: BAHImageData) => {
      // 优先使用 ossUrl，如果没有则使用 img_url
      const imageUrl = item?.ossUrl || item?.img_url || ''
      return { ...item, cx: imageUrl, blobUrl: imageUrl, ossUrl: item?.ossUrl } as GalleryImage
    })
    selectedType.value = 'all'
    selectedImageIndex.value = 0
  }
  catch (error) {
    if (isSessionAccessDenied(error)) { clearScan(); return }
    if (isCurrent()) { errorMsg.value = '图片加载失败，请重试' }
  }
  finally {
    if (isCurrent()) { loading.value = false }
  }
}

async function searchByIdCard(idCard: string) {
  if (disposed || !idCard) { return }
  const version = ++idLookupVersion
  const current = () => !disposed && version === idLookupVersion
  imageRequestId++
  loading.value = false
  idSearchLoading.value = true
  idSearchResults.value = []
  selectedRecord.value = null
  searchBah.value = ''
  images.value = []
  errorMsg.value = ''
  try {
    const res = await getBAHByIdCard(idCard, lookupController.signal)
    if (!current()) { return }
    const data = res.data
    if (!Array.isArray(data) || data.some(row => !row || typeof row !== 'object' || Array.isArray(row))) { throw new Error('Invalid query response') }
    // 兼容未回传证件号的旧协议。出现矛盾时拒绝整批，避免部分结果被当成唯一住院。
    if (data.some(row => 'idCard' in row && row.idCard !== idCard)) { throw new Error('Inconsistent query response') }
    idSearchResults.value = data.map(({ id, bah, sjh, name, department, admissiontime, admissionTime }) =>
      ({ id, bah, sjh, name, department, admissiontime, admissionTime }))
    // 优先自动选中在可访问区间内的第一条
    const firstInRange = idSearchResults.value.find(isRecordClickable)
    if (firstInRange) {
      selectRecord(firstInRange)
    }
  }
  catch (error) {
    if (isSessionAccessDenied(error)) { clearScan(); return }
    if (current()) {
      lookupFailed.value = true
      idSearchResults.value = []
    }
  }
  finally {
    if (current()) {
      idSearchLoading.value = false
      initDone.value = true
    }
  }
}

// ==================== 选择和导航 ====================
function selectRecord(rec: PatientSearchRecord) {
  if (disposed || !isRecordClickable(rec)) { return }
  selectedRecord.value = rec
  searchBah.value = rec.bah || ''
  images.value = []
  selectedImageIndex.value = 0
  loadImages()
}

function selectImage(idx: number, source: 'keyboard' | 'click' = 'keyboard') {
  selectedImageIndex.value = idx
  hideTypePicker()
  if (source === 'keyboard') {
    thumbWindow.value?.reveal(idx, thumbWindow.value.containsFocus())
  }
}

function goPrevImage() {
  if (filteredImages.value.length === 0 || selectedImageIndex.value <= 0) { return }
  selectImage(selectedImageIndex.value - 1, 'keyboard')
}

function goNextImage() {
  const total = filteredImages.value.length
  if (total === 0 || selectedImageIndex.value >= total - 1) { return }
  selectImage(selectedImageIndex.value + 1, 'keyboard')
}

// ==================== 键盘和滚轮 ====================
function isTextInputLike(el: Element | null) {
  if (!el) { return false }
  const tag = el.tagName.toLowerCase()
  if ((el as HTMLElement).isContentEditable) { return true }
  return tag === 'input' || tag === 'textarea' || tag === 'select'
}

function onKeyDown(e: KeyboardEvent) {
  if (e.altKey || e.ctrlKey || e.metaKey) { return }
  if (isTextInputLike(e.target as Element)) { return }
  if (isPreviewOpen.value && ['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(e.key)) { return }
  switch (e.key) {
    case 'ArrowLeft':
    case 'ArrowUp':
      e.preventDefault(); e.stopPropagation(); goPrevImage(); break
    case 'ArrowRight':
    case 'ArrowDown':
      e.preventDefault(); e.stopPropagation(); goNextImage(); break
  }
}

// 滚轮切页只认 Ctrl/⌘+滚轮：普通滚轮在同页全屏预览里是缩放语义，无修饰直接切页会误翻页丢位置（VIEWER-04）。
function shouldSwitchPageOnWheel(e: Pick<WheelEvent, 'ctrlKey' | 'metaKey'>) {
  return e.ctrlKey || e.metaKey
}

let wheelSwitchLocked = false
function onViewerWheel(e: WheelEvent) {
  if (!shouldSwitchPageOnWheel(e)) { return }
  // 只有切页分支才拦截默认行为：阻止 Ctrl+滚轮触发浏览器页面缩放，普通滚轮的滚动/缩放不受影响。
  e.preventDefault()
  if (wheelSwitchLocked) { return }
  const delta = e.deltaY || 0
  if (delta === 0) { return }
  wheelSwitchLocked = true
  if (delta > 0) {
    goNextImage()
  }
  else { goPrevImage() }
  setTimeout(() => { wheelSwitchLocked = false }, 200)
}

// ==================== 病案号范围 ====================
const eligibleRecordKeys = computed(() => {
  const counts = new Map<string, number>()
  for (const row of idSearchResults.value) {
    // Count every usable BAH, including rows whose SJH contradicts it.
    const identity = readEncounterIdentity({ bah: row.bah })
    if (identity && !identity.high) { counts.set(identity.bahKey, (counts.get(identity.bahKey) || 0) + 1) }
  }
  return counts
})

function isRecordClickable(row: PatientSearchRecord) {
  const identity = readEncounterIdentity(row)
  if (!identity || identity.high || eligibleRecordKeys.value.get(identity.bahKey) !== 1) { return false }
  const num = Number(identity.bahKey)
  return num >= Number(startBah.value) && num <= Number(endBah.value)
}

// ==================== 类型选择 ====================
function onSelectType(type: number | 'all') {
  selectedType.value = type
  selectedImageIndex.value = 0
  nextTick(() => thumbWindow.value?.reveal(0))
}

// ==================== 工具函数 ====================
function getTypeName(type?: number | null) {
  return type != null ? getMedicalRecordTypeLabel(type) : '-'
}

function formatDate(dateString?: string) {
  if (!dateString) { return '-' }
  const date = new Date(dateString)
  return Number.isNaN(date.getTime()) ? '-' : date.toLocaleString('zh-CN')
}

function retryLoad() { loadImages() }

// ==================== 图片事件 ====================
function onImageLoad(event: Event) { (event.target as HTMLImageElement).style.opacity = '1' }

// 缩略图失败只标记状态、由模板渲染显式失败占位，不再把 src 换成空白图伪装空白页（VIEWER-08）。
function onThumbImageError(img: GalleryImage) { img.loadFailed = true }
function onThumbImageLoad(img: GalleryImage, event: Event) {
  img.loadFailed = false
  onImageLoad(event)
}
function retryThumbImage(img: GalleryImage) {
  img.loadFailed = false
  img.loadRetryCount = (img.loadRetryCount || 0) + 1
}

// 主图失败态与重试：与缩略图同一套语义，失败展示 AppError、重试靠 key 递增强制重挂。
const mainImageFailed = ref(false)
const mainImageRetryCount = ref(0)
function onMainImageError() { mainImageFailed.value = true }
function onMainImageLoad(event: Event) {
  mainImageFailed.value = false
  onImageLoad(event)
}
function retryMainImage() {
  mainImageFailed.value = false
  mainImageRetryCount.value++
}

// 全屏组件负责当前页。只保留相邻两页，切换病案、关闭或卸载时释放引用。
watch([isPreviewOpen, previewCurrentIndex, filteredImages], ([open, index, rows], _, onCleanup) => {
  if (!open) { return }
  const pending: HTMLImageElement[] = []
  onCleanup(() => pending.forEach(image => image.removeAttribute('src')))
  for (const neighbor of [index - 1, index + 1]) {
    const url = rows[neighbor]?.blobUrl
    if (!url) { continue }
    const image = new Image()
    image.decoding = 'async'
    image.src = url
    pending.push(image)
  }
})

// ==================== 视图模式 ====================
function setThumbsViewMode(mode: 'icons' | 'details') {
  thumbsViewMode.value = mode
  try { localStorage.setItem(THUMBS_VIEW_MODE_KEY, mode) }
  catch {}
}

// ==================== 类型修改 ====================
const savingType = ref(false)
let editVersion = 0
function cancelEdit() {
  editVersion++
  savingType.value = false
  hideTypePicker()
}
function clearScan() {
  // 切换住院只淘汰旧数据。拒绝访问仍作用于当前会话，卸载后不能影响新页面。
  if (disposed || accessDenied.value) { return }
  accessDenied.value = true
  imageRequestId++
  idLookupVersion++
  cancelEdit()
  isPreviewOpen.value = false
  selectedRecord.value = null
  idSearchResults.value = []
  images.value = []
  searchBah.value = ''
  loading.value = false
  idSearchLoading.value = false
  errorMsg.value = '访问权限已失效'
  lookupController.abort()
  clearArchiveCaseLocalState()
  emit('denied')
}
watch(canRead, (allowed) => { if (!allowed && !accessDenied.value) { clearScan() } }, { flush: 'sync' })
watch(canEdit, cancelEdit, { flush: 'sync' })

async function onPickType(newType: number) {
  const img = currentImage.value
  if (!img?.id || !canEdit.value || savingType.value || disposed) { return }
  hideTypePicker()
  if (img.btype === newType) { return }
  const version = ++editVersion
  const request = imageRequestId
  const current = () => !disposed && version === editVersion && request === imageRequestId
  savingType.value = true
  try {
    const res = await updateImageType(img.id, { btype: newType })
    if (!current()) { return }
    if (res?.code !== 200) { throw res }
    img.btype = newType
    ElMessage.success('影像类型已更新')
  }
  catch (error) {
    if (isSessionAccessDenied(error)) { clearScan(); return }
    if (!current()) { return }
    ElMessage.error('修改类型失败，请重新查询后确认')
  }
  finally {
    if (!disposed && version === editVersion) { savingType.value = false }
  }
}

// ==================== 生命周期 ====================
onMounted(async () => {
  try {
    const savedMode = localStorage.getItem(THUMBS_VIEW_MODE_KEY)
    if (savedMode === 'icons' || savedMode === 'details') { thumbsViewMode.value = savedMode }
  }
  catch {}
  window.addEventListener('keydown', onKeyDown, { passive: false })
  // 核心入口：以身份证号触发查询
  if (idCardParam.value) {
    await searchByIdCard(idCardParam.value)
  }
  else {
    initDone.value = true
  }
})

onBeforeUnmount(() => {
  disposed = true
  lookupController.abort()
  idLookupVersion++
  imageRequestId++
})

onUnmounted(() => {
  window.removeEventListener('keydown', onKeyDown)
})

// ==================== 监听器 ====================
watch(filteredImages, (items) => {
  if (selectedImageIndex.value >= items.length) { selectedImageIndex.value = 0 }
})

watch(currentImage, () => {
  // 切到另一张图时主图失败态必须复位，否则新图会被上一张的失败占位误伤。
  mainImageFailed.value = false
})
</script>

<template>
  <!-- 图片画廊主容器 -->
  <div class="image-gallery">
    <!-- 分割布局：左侧面板 + 右侧面板 -->
    <div class="split-layout">
      <!-- 左侧面板：病案列表和类型筛选 -->
      <div class="left-pane">
        <!-- 上半部分：病案查询结果列表 -->
        <div class="left-top">
          <h3>
            <MrrTooltip :content="contentNotice" placement="right-start">
              <span tabindex="0">查询出 {{ idSearchResults.length }} 条患者记录</span>
            </MrrTooltip>
          </h3>
          <!-- 加载中提示 -->
          <div v-if="idSearchLoading" class="id-results-empty">
            <el-icon class="is-loading">
              <i class="i-lucide:loader-circle animate-spin" />
            </el-icon>
            查询中...
          </div>
          <div v-else-if="lookupFailed" role="alert" class="id-results-empty">
            查询失败，请返回后重新查询
          </div>
          <!-- 病案结果列表 -->
          <div v-else-if="idSearchResults.length" class="id-results">
            <div
              v-for="rec in idSearchResults"
              :key="rec.id"
              class="id-result-item"
              :class="{ active: selectedRecord === rec, disabled: !isRecordClickable(rec) }"
              role="button"
              :tabindex="isRecordClickable(rec) ? 0 : -1"
              :aria-disabled="!isRecordClickable(rec)"
              :title="!isRecordClickable(rec) ? '超出查询区间或编号、住院关系待核实' : undefined"
              :aria-current="selectedRecord === rec ? 'true' : undefined"
              @click="isRecordClickable(rec) && selectRecord(rec)"
              @keydown.enter.prevent="isRecordClickable(rec) && selectRecord(rec)"
              @keydown.space.prevent="isRecordClickable(rec) && selectRecord(rec)"
            >
              <div class="rec-row">
                <span class="rec-bah">{{ rec.bah }}</span>
                <span class="rec-dept">{{ rec.department }}</span>
              </div>
              <div class="rec-row">
                <span class="rec-name">{{ rec.name }}</span>
                <span class="rec-time">{{ formatDate(rec.admissiontime || rec.admissionTime) }}</span>
              </div>
            </div>
          </div>
          <div v-else-if="!idSearchLoading && initDone" class="id-results-empty">
            <p>未查询到相关住院记录</p>
            <p class="id-card-hint">
              身份证：{{ displayIdCard }}
            </p>
          </div>
        </div>

        <!-- 下半部分：病案类型筛选 -->
        <div class="left-bottom">
          <div class="type-header">
            <h3>
              <MrrTooltip content="OCR分类，可能存在部分图片分类错误" placement="right-start">
                <span tabindex="0">病案类型</span>
              </MrrTooltip>
            </h3>
            <!-- 缩略图视图模式切换按钮 -->
            <div class="thumbs-toolbar">
              <button type="button" class="thumbs-mode-btn" :class="{ active: thumbsViewMode === 'icons' }" :aria-pressed="thumbsViewMode === 'icons'" @click="setThumbsViewMode('icons')">
                缩略图
              </button>
              <button type="button" class="thumbs-mode-btn" :class="{ active: thumbsViewMode === 'details' }" :aria-pressed="thumbsViewMode === 'details'" @click="setThumbsViewMode('details')">
                列表
              </button>
            </div>
          </div>
          <!-- 类型列表 -->
          <div class="type-list">
            <button
              type="button"
              class="type-item"
              :class="{ active: selectedType === 'all' }"
              :aria-pressed="selectedType === 'all'"
              @click="onSelectType('all')"
            >
              <span class="type-name">全部</span>
              <span class="type-count">{{ images.length }}</span>
            </button>
            <button
              v-for="item in typeDisplayList"
              :key="item.type"
              type="button"
              class="type-item"
              :class="{ active: selectedType === item.type, disabled: item.count === 0 }"
              :aria-pressed="selectedType === item.type"
              :disabled="item.count === 0"
              @click="onSelectType(item.type)"
            >
              <span class="type-name">{{ getTypeName(item.type) }}</span>
              <span class="type-count">{{ item.count }}</span>
            </button>
            <div v-if="!typeDisplayList.length" class="type-empty">
              暂无类型
            </div>
          </div>
        </div>
      </div>

      <!-- 右侧面板：图片查看器 -->
      <div class="right-pane">
        <!-- 图片查看器分割区域 -->
        <div class="viewer-split">
          <!-- 缩略图区域 -->
          <ThumbWindow ref="thumbWindow" :key="thumbsViewMode" v-slot="{ rows }" :items="filteredImages" :selected="selectedImageIndex" :mode="thumbsViewMode">
            <!-- 图标视图模式 -->
            <template v-if="thumbsViewMode === 'icons'">
              <div
                v-for="{ data: img, index: idx } in rows"
                :key="img.id ?? idx"
                class="thumb-item"
                :class="{ active: idx === selectedImageIndex }"
                :data-index="idx"
                role="button"
                tabindex="0"
                :aria-label="`第 ${img.pages} 页 ${getTypeName(img.btype)}`"
                :aria-current="idx === selectedImageIndex ? 'true' : undefined"
                @click="selectImage(idx, 'click')"
                @keydown.enter.prevent="selectImage(idx, 'click')"
                @keydown.space.prevent="selectImage(idx, 'click')"
              >
                <!-- 失败时渲染显式占位而不是空白图：点击/回车重试，靠 key 递增强制 el-image 重新加载 -->
                <div
                  v-if="img.loadFailed"
                  class="thumb-load-failed"
                  role="button"
                  tabindex="0"
                  aria-label="图片加载失败，点击重试"
                  @click.stop="retryThumbImage(img)"
                  @keydown.enter.prevent.stop="retryThumbImage(img)"
                  @keydown.space.prevent.stop="retryThumbImage(img)"
                >
                  <i class="i-lucide:image-off thumb-load-failed-icon" aria-hidden="true" />
                  <span>加载失败，点击重试</span>
                </div>
                <el-image
                  v-else
                  :key="`thumb-${img.id || img.cx || idx}-${img.loadRetryCount || 0}`"
                  :src="img.blobUrl || transparentPixel"
                  class="thumb-image"
                  fit="fill"
                  loading="lazy"
                  :preview-src-list="[]"
                  @load="onThumbImageLoad(img, $event)"
                  @error="onThumbImageError(img)"
                />
                <div class="thumb-meta">
                  P{{ img.pages }} - {{ getTypeName(img.btype) }}
                </div>
              </div>
            </template>
            <!-- 列表视图模式 -->
            <template v-else>
              <div
                v-for="{ data: img, index: idx } in rows"
                :key="img.id ?? idx"
                class="thumb-row"
                :class="{ active: idx === selectedImageIndex }"
                :data-index="idx"
                role="button"
                tabindex="0"
                :aria-label="`第 ${img.pages} 页 ${getTypeName(img.btype)}`"
                :aria-current="idx === selectedImageIndex ? 'true' : undefined"
                @click="selectImage(idx, 'click')"
                @keydown.enter.prevent="selectImage(idx, 'click')"
                @keydown.space.prevent="selectImage(idx, 'click')"
              >
                <div class="thumb-row-info">
                  <div class="thumb-row-title">
                    P{{ img.pages }} - {{ getTypeName(img.btype) }}
                  </div>
                </div>
              </div>
            </template>
            <div v-if="!filteredImages.length && !isLoading" class="thumbs-empty">
              {{ idSearchResults.length ? '暂无图片' : '请先选择左侧病案' }}
            </div>
          </ThumbWindow>

          <!-- 主视图区域 -->
          <div class="main-view">
            <!-- 图片查看器容器 -->
            <div class="viewer-source" @wheel="onViewerWheel">
              <el-image
                v-if="currentImage && !mainImageFailed"
                :key="`main-${currentImage.id || currentImage.cx || selectedImageIndex}-${mainImageRetryCount}`"
                class="viewer-image-el"
                :src="currentImage.blobUrl || transparentPixel"
                fit="contain"
                :preview-src-list="previewList"
                :initial-index="selectedImageIndex"
                :z-index="Z_INDEX.viewer"
                :hide-on-click-modal="false"
                :preview-teleported="true"
                @load="onMainImageLoad"
                @error="onMainImageError"
                @show="onViewerShow"
                @switch="onViewerSwitch"
                @close="onViewerClose"
              />
              <!-- 主图加载失败：显式错误态 + 重试，不让损坏页静默空白 -->
              <AppError
                v-else-if="currentImage"
                size="compact"
                message="图片加载失败"
                @retry="retryMainImage"
              />
              <!-- 未选择病案时的占位 -->
              <AppEmpty
                v-else
                size="compact"
                icon="i-lucide:file-image"
                :description="idSearchLoading ? '正在查询病案...' : (idSearchResults.length ? '请从左侧选择病案' : '未找到病案记录')"
              />
            </div>
            <!-- 图片信息显示和类型选择器 -->
            <div v-if="currentImage && !isPreviewOpen" class="main-meta">
              P{{ currentImage.pages }} - {{ getTypeName(currentImage.btype) }}
              <!-- 信息条整体 pointer-events:none 保持不挡图，仅按钮与浮层单独开启交互 -->
              <button
                v-if="canEdit" ref="typePickerToggleRef" :disabled="savingType"
                type="button"
                class="type-picker-toggle"
                :aria-expanded="showTypePicker"
                @click.stop="toggleTypePicker"
              >
                切换类型
              </button>
              <div v-if="showTypePicker && canEdit" ref="typePickerRef" class="type-picker" @click.stop @keydown.esc.stop="closeTypePickerWithFocusRestore">
                <div class="type-picker-title">
                  切换类型
                </div>
                <div class="type-options">
                  <button
                    v-for="t in typeOptions"
                    :key="t"
                    type="button"
                    class="type-option"
                    :class="{ active: currentImage && currentImage.btype === t }"
                    @click.stop="onPickType(t)"
                  >
                    {{ getTypeName(t) }}
                  </button>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 加载状态（图片加载中）：接入全仓三件套，骨架在右栏内居中覆盖，不再自研转圈 -->
        <div v-if="isLoading" class="loading-overlay">
          <AppLoading type="card" :cols="2" />
        </div>

        <!-- 错误状态 -->
        <AppError v-if="errorMsg" :message="errorMsg" @retry="retryLoad" />
      </div>
    </div>

    <!-- 全屏预览时的图片信息显示 -->
    <div v-if="isPreviewOpen && (currentPreviewImage || currentImage)" class="fullscreen-caption">
      P{{ (currentPreviewImage || currentImage)!.pages }} - {{ getTypeName((currentPreviewImage || currentImage)!.btype) }}
    </div>
  </div>
</template>

<style scoped>
/* ==================== 基础布局 ==================== */
.image-gallery {
  display: flex;
  flex-direction: column;
  width: 100%;

  /* 高度跟随宿主 .query-results 提供的视口高度链，不再用 100vh 脱壳，避免壳内嵌时双滚动条（A11Y-04） */
  height: 100%;
  padding: var(--mrr-space-4);
  overflow: hidden;
}

.split-layout {
  display: flex;
  flex: 1 1 auto;
  gap: var(--mrr-space-5);
  min-height: 0;
}

/* ==================== 左侧面板 ==================== */
.left-pane {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-3);
  width: 30%;
  min-width: 280px;
  min-height: 0;
  overflow: hidden;
}

.left-top,
.left-bottom {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  padding: var(--mrr-space-3);
  overflow: hidden;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
}

.left-top h3,
.left-bottom h3 {
  margin: 0;
  font-size: var(--mrr-font-size-md);
}

.left-top h3 {
  margin-bottom: var(--mrr-space-3);
}

/* ==================== 身份证提示 ==================== */
.id-card-hint {
  margin-top: var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

/* ==================== 病案列表 ==================== */
.id-results {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--mrr-space-2);
  overflow-y: auto;
}

.id-results-empty {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-md);
  color: var(--mrr-muted-foreground);
}

.id-result-item {
  padding: var(--mrr-space-2);
  cursor: pointer;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.id-result-item:not(.disabled):not(.active):hover {
  background: var(--mrr-muted);
}

.id-result-item.active {
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-primary);
}

.id-result-item.disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.rec-row {
  display: flex;
  gap: var(--mrr-space-2);
  justify-content: space-between;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-foreground);
  overflow-wrap: anywhere;
}

.rec-bah {
  font-weight: 600;
}

.rec-dept,
.rec-time {
  color: var(--mrr-muted-foreground);
}

/* ==================== 类型筛选 ==================== */
.type-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--mrr-space-3);
}

.thumbs-toolbar {
  display: flex;
  gap: var(--mrr-space-2);
}

.thumbs-mode-btn {
  height: var(--mrr-control-height);
  padding: 0 var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  cursor: pointer;
  background: var(--mrr-muted);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-sm);
}

.thumbs-mode-btn:hover {
  color: var(--mrr-foreground);
  border-color: var(--mrr-primary);
}

.thumbs-mode-btn.active {
  color: var(--mrr-foreground);
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-primary);
}

.type-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-space-2);
  overflow: auto;
}

.type-item {
  display: flex;
  justify-content: space-between;
  width: 100%;
  padding: var(--mrr-space-2) var(--mrr-space-3);
  font: inherit;
  color: inherit;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.type-item:enabled:not(.active):hover {
  background: var(--mrr-muted);
}

.type-item.active {
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-primary);
}

.thumbs-mode-btn:focus-visible,
.type-item:focus-visible,
.id-result-item:focus-visible,
.thumb-item:focus-visible,
.thumb-row:focus-visible {
  outline: 2px solid var(--mrr-primary);
  outline-offset: -2px;
}

.type-item.disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.type-name {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-foreground);
}

.type-count {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.type-empty {
  color: var(--mrr-muted-foreground);
}

/* ==================== 右侧面板 ==================== */
.right-pane {
  position: relative;
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--mrr-space-3);
  min-height: 0;
}

.viewer-split {
  display: flex;
  flex: 1 1 auto;
  gap: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
}

/* ==================== 缩略图区域 ==================== */
.thumbs {
  width: 200px;
  min-width: 200px;
  max-width: 360px;
  height: 100%;
  padding: var(--mrr-space-2);
  overflow-y: auto;
  overscroll-behavior: contain;
  background: var(--mrr-muted);
  border-right: 1px solid var(--mrr-border);
  -webkit-overflow-scrolling: touch;
}

.thumb-item {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-2);
  align-items: center;
  padding: var(--mrr-space-2);
  cursor: pointer;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.thumb-item:hover {
  background: var(--mrr-border);
}

.thumb-item.active {
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-primary);
}

.thumb-image {
  width: 100%;
  height: 100%;
  min-height: 0;
  object-fit: contain;
  background: var(--mrr-muted);
  border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px));
  opacity: 1;
  transition: opacity var(--mrr-motion-move) var(--mrr-ease-out);
}

.thumb-meta,
.thumb-row-info {
  min-width: 0;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.thumb-meta {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  text-align: center;
}

.thumbs-empty {
  grid-column: 1 / -1;
  margin-top: var(--mrr-space-5);
  color: var(--mrr-muted-foreground);
  text-align: center;
}

.thumb-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  padding: var(--mrr-space-2);
  cursor: pointer;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.thumb-row:hover {
  background: var(--mrr-border);
}

.thumb-row.active {
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-primary);
}

.thumb-row-title {
  font-size: var(--mrr-font-size-md);
  font-weight: 600;
  color: var(--mrr-foreground);
}

/* ==================== 主视图 ==================== */
.main-view {
  position: relative;
  flex: 1;
  min-height: 0;
  background: var(--mrr-card);
}

.viewer-source {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--mrr-muted);
}

.viewer-image-el {
  width: auto;
  max-width: 100%;
  height: 100%;
  max-height: 100%;
  object-fit: contain;
}

/* 缩略图加载失败占位：与缩略图同尺寸的显式失败态，键盘可达、可点击重试 */
.thumb-load-failed {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: center;
  width: 100%;
  min-height: 80px;
  padding: var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-tone-danger-ink);
  text-align: center;
  cursor: pointer;
  background: var(--el-color-danger-light-9);
  border: 1px dashed var(--el-color-danger-light-5);
  border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px));
}

.thumb-load-failed:focus-visible {
  outline: 2px solid var(--mrr-primary);
  outline-offset: -2px;
}

.thumb-load-failed-icon {
  font-size: 24px;
}

/* ==================== 图片信息 ==================== */
.main-meta {
  position: absolute;
  right: 10px;
  bottom: 10px;
  z-index: 3;
  padding: var(--mrr-space-2) var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-primary-foreground);
  pointer-events: none;
  background: var(--mrr-primary);
  border-radius: var(--mrr-radius-2xl);
  box-shadow: 0 2px 8px rgb(0 0 0 / 15%);
  opacity: 0.9;
}

/* ==================== 类型选择器 ====================
   信息条 pointer-events:none 不挡图，按钮与浮层单独开启交互，否则入口按钮点不动 */
.type-picker-toggle {
  padding: 2px var(--mrr-space-2);
  margin-left: var(--mrr-space-2);
  font: inherit;
  color: inherit;
  pointer-events: auto;
  cursor: pointer;
  background: rgb(255 255 255 / 18%);
  border: 1px solid rgb(255 255 255 / 35%);
  border-radius: var(--mrr-radius-sm);
}

.type-picker-toggle:focus-visible {
  outline: 2px solid var(--mrr-primary-foreground);
  outline-offset: -2px;
}

.type-picker {
  position: absolute;
  right: 0;
  bottom: 36px;
  min-width: 180px;
  padding: var(--mrr-space-2);
  color: var(--mrr-primary-foreground);
  pointer-events: auto;
  background: var(--color-bg-dark);
  border-radius: var(--mrr-radius-lg);

  /* 浮在深色全屏看图区之上，保留更重的黑色投影：令牌投影在深底上几乎不可见。 */
  box-shadow: 0 8px 24px rgb(0 0 0 / 20%);
}

.type-picker-title {
  margin-bottom: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  opacity: 0.8;
}

.type-options {
  display: grid;
  grid-template-columns: 1fr;
  gap: var(--mrr-space-1);
  max-height: 50vh;
  overflow: auto;
}

.type-option {
  padding: var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  cursor: pointer;
  background: rgb(255 255 255 / 6%);
  border-radius: var(--mrr-radius-sm);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.type-option:hover {
  background: rgb(255 255 255 / 12%);
}

.type-option.active {
  background: var(--mrr-primary);
}

/* ==================== 全屏预览 ==================== */
.fullscreen-caption {
  position: fixed;
  right: 20px;
  bottom: 30px;
  z-index: var(--mrr-z-overlay-top);
  padding: var(--mrr-space-2) var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-primary-foreground);
  pointer-events: none;
  background: var(--mrr-primary);
  border-radius: var(--mrr-radius-2xl);
  box-shadow: 0 2px 8px rgb(0 0 0 / 15%);
  opacity: 0.9;
}

/* ==================== 状态 ====================
   加载骨架的定位由这层覆盖容器承担，AppLoading 本身只负责骨架形态 */
.loading-overlay {
  position: absolute;
  inset: 0;
  z-index: 5;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--mrr-space-4);
  background: var(--mrr-muted);
}

/* ==================== 响应式 ==================== */
@media (max-width: 1200px) {
  .split-layout { gap: var(--mrr-space-3); }
  .left-pane { min-width: 250px; }
}

@media (max-width: 992px) {
  .image-gallery { padding: var(--mrr-space-3); }
  .left-pane { min-width: 220px; }
  .type-list { grid-template-columns: 1fr; }
}

@media (max-width: 768px) {
  .split-layout {
    flex-direction: column;
    overflow-y: auto;
  }

  .left-pane {
    flex: 0 0 clamp(304px, 44vh, 420px);
    width: 100%;
    min-width: 0;
  }

  .right-pane {
    flex: 1 0 240px;
    min-height: 240px;
  }

  .thumbs { width: 100px; min-width: 100px; }
  .type-list { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

@media (max-width: 480px) {
  .image-gallery,
  .left-top,
  .left-bottom { padding: var(--mrr-space-2); }

  .split-layout,
  .left-pane { gap: var(--mrr-space-2); }

  .type-header { flex-wrap: wrap; }
}

/* ==================== 类型修改消息 ==================== */
:global(.type-success-prev) { color: var(--el-color-danger); }
:global(.type-success-new) { color: var(--el-color-success); }
</style>
