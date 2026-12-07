<script setup lang="ts">
import type { ArchiveLocalPreferences, ArchiveTypeDisplayMode } from './archive/composables/useArchiveLocalPreferences'
import type { ArchiveSearchHistoryItem } from './archive/composables/useArchiveSearchHistory'
import type { SelectionIntent } from './archive/composables/useSelection'
import type { GalleryImage, ViewMode } from './archive/types'
import type { PrintPlan } from './archive/utils/print-document'
import type { ReadingSettingsTab } from './archive/utils/reader-settings'
import type { ArchiveExportJob } from '@/api/modules/archive-export'
import type { IdCardArchiveCase } from '@/api/modules/search'
import type { ArchivePreviewMode, EffectiveSystemSettings } from '@/utils/system-settings'
import { ElMessage } from 'element-plus'
import { FileText as Document, Download, Printer } from 'lucide-vue-next'
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getSelectedImagesPdfExportPlan } from '@/api/modules/archive-export'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import { ARCHIVE_PRINT_MAX_IMAGES, requireArchiveExportBlob, requireArchiveExportSize } from '@/utils/archive-export-budget'
import { ARCHIVE_SELECTION_STORAGE_PREFIX } from '@/utils/archive-local-state'
import { formatArchiveWatermarkTime, resolveArchiveWatermarkUserId } from '@/utils/archive-watermark'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { describeIdCardInput, ID_CARD_PATTERN, normalizeIdCardInput } from '@/utils/identifier-input'
import { getArchiveLookupValidationMessage, requiresSjhForBah } from '@/utils/medical-record-code'
import { notify } from '@/utils/notification'
import {
  createDefaultSystemSettings,
  loadEffectiveSystemSettings,
  SYSTEM_SETTINGS_UPDATED_EVENT,
} from '@/utils/system-settings'
import { archiveAccessMode } from './archive/access-mode'
import ArchiveCaseList from './archive/components/ArchiveCaseList.vue'
import ArchiveHeader from './archive/components/ArchiveHeader.vue'
import ArchiveMoreSettings from './archive/components/ArchiveMoreSettings.vue'
import ArchiveQueryFailure from './archive/components/ArchiveQueryFailure.vue'
import ArchiveRecentLookups from './archive/components/ArchiveRecentLookups.vue'
import ArchiveSearchBar from './archive/components/ArchiveSearchBar.vue'
import ArchiveWall from './archive/components/ArchiveWall.vue'
import PatientCard from './archive/components/PatientCard.vue'
import PreviewPanel from './archive/components/PreviewPanel.vue'
import PrintStudio from './archive/components/print/PrintStudio.vue'
import ThumbStrip from './archive/components/ThumbStrip.vue'
import TypeFilterBar from './archive/components/TypeFilterBar.vue'
import { useArchiveImages } from './archive/composables/useArchiveImages'
import {
  clearArchiveLocalPreferences,
  readArchiveLocalPreferences,
  resolveArchiveDisplayPreferences,
  writeArchiveLocalPreferences,
} from './archive/composables/useArchiveLocalPreferences'
import { useArchivePrint } from './archive/composables/useArchivePrint'
import { useArchiveSelectedZip } from './archive/composables/useArchiveSelectedZip'
import { useSelection } from './archive/composables/useSelection'
import { buildTypeStats, TYPE_OPTION_MAP } from './archive/constants'
import { archivePrintFilename } from './archive/utils/print-filename'
import { createPrintLayoutPdf, supportsDirectPdf } from './archive/utils/print-output'
import { readingSettingsOpen } from './archive/utils/reader-settings'

defineOptions({ name: 'StatisticsArchivePage' })

const recentLookupLimit = 10

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const { auth } = useAuth()

const {
  images,
  patientList,
  archiveCases,
  loading,
  patientLoading,
  idCardLoading,
  downloading,
  savingType,
  errorMsg,
  requestId,
  lookupReason,
  submittedImageQuery,
  searchBah,
  searchSjh,
  searchIdCard,
  idCardToken,
  maskedIdCard,
  downloadJob,
  downloadJobCancelling,
  downloadJobDownloading,
  loadImages,
  resetImageLookup,
  getImageLookupVersion,
  loadArchiveCasesByIdCard,
  loadArchiveCasesByToken,
  clearIdCardSearch,
  handleDownload,
  cancelDownloadJob,
  downloadPreparedArchive,
  dismissDownloadJob,
  saveImageType,
} = useArchiveImages()

const archiveSettings = reactive<EffectiveSystemSettings>(createDefaultSystemSettings())
const selectedType = ref<number | 'all'>('all')
const selectedImageIndex = ref(0)
const readyPositionKey = ref('')
let positionLoadGeneration = 0
interface PendingLocalPosition { key: string, generation: number, images: GalleryImage[], index: number, type: number | 'all' }
const pendingLocalPosition = shallowRef<PendingLocalPosition | null>(null)

function takePendingLocalPosition(): PendingLocalPosition | null {
  const pending = pendingLocalPosition.value
  pendingLocalPosition.value = null
  return pending
}
const viewMode = ref<ViewMode>('thumb')
let viewModeRevision = 0
function selectViewMode(mode: ViewMode) {
  viewModeRevision++
  viewMode.value = mode
}
const previewMode = ref<ArchivePreviewMode>('single')
const typeDisplayMode = ref<ArchiveTypeDisplayMode>('double-column')
const archiveLocalPreferences = ref<ArchiveLocalPreferences>(readArchiveLocalPreferences())
const archiveHeaderRef = ref<InstanceType<typeof ArchiveHeader> | null>(null)
const thumbStripRef = ref<InstanceType<typeof ThumbStrip> | null>(null)
const previewPanelRef = ref<InstanceType<typeof PreviewPanel> | null>(null)
const archiveWallRef = ref<InstanceType<typeof ArchiveWall> | null>(null)

const filteredImages = computed<GalleryImage[]>(() =>
  selectedType.value === 'all'
    ? images.value
    : images.value.filter(item => Number(item.btype) === selectedType.value),
)

const selection = useSelection<GalleryImage>(computed(() => images.value))
const {
  selectedIds,
  selectedCount,
  selectedItems,
  isSelected,
  toggleSelect,
  selectImage: selectCheckedImage,
  deselectImage,
  undoSelection,
  clearUndo,
  toggleItems,
  selectItems,
  keyOf,
} = selection

const {
  printing,
  exportingPdf,
  pdfJob,
  pdfJobCancelling,
  pdfJobDownloading,
  printSelected,
  cancelPrint,
  exportSelectedPdf,
  cancelPdfJob,
  downloadPreparedPdf,
  dismissPdfJob,
} = useArchivePrint(selectedItems)

const currentImage = computed(() => filteredImages.value[selectedImageIndex.value] || null)
const previewList = computed(() => filteredImages.value.map(item => item.imageUrl || ''))
const patient = computed(() => patientList.value[0])
const allImagesSelected = computed(() => images.value.length > 0 && images.value.every(isSelected))
const allImagesIndeterminate = computed(() => images.value.some(isSelected) && !allImagesSelected.value)
const filteredImagesSelected = computed(() => filteredImages.value.length > 0 && filteredImages.value.every(isSelected))
const showViewer = computed(() => images.value.length > 0 || Boolean(
  sanitizeParam(route.query.id) || sanitizeParam(route.query.bah) || sanitizeParam(route.query.sjh),
))
const archiveDisplaySettings = computed(() => resolveArchiveDisplayPreferences(
  archiveSettings,
  archiveLocalPreferences.value,
))
const typeStats = computed(() => buildTypeStats(images.value, archiveDisplaySettings.value.archiveShowTypeCode))
const isWallLayout = computed(() => archiveDisplaySettings.value.archiveLayoutMode === 'wall' && images.value.length > 0)
const archiveWorkspaceStyle = computed(() => ({
  '--archive-thumb-column-width': `${archiveDisplaySettings.value.archiveThumbnailSize + 18}px`,
}))
const archivePath = computed(() => route.name === 'archiveEmbedded' ? '/archive/embed' : '/archive')
const showBackToStatisticsDetail = computed(() => route.query.from === 'statistics-detail')
const isExternalTicketMode = computed(() => archiveAccessMode.value === 'external-ticket')
const showSelectionStatus = computed(() => archiveAccessMode.value === 'internal')
// Distinguish an empty successful response from transport/validation failures.
const viewerEmptyKind = computed(() => {
  if (loading.value || idCardLoading.value) { return 'loading' as const }
  if (images.value.length) { return 'filtered' as const }
  if (lookupReason.value === 'NO_MATCHING_IMAGES' || (!lookupReason.value && errorMsg.value === '该病案暂未查询到影像')) { return 'empty' as const }
  return errorMsg.value ? 'error' as const : 'idle' as const
})
const viewerEmptyDescription = computed(() => ({
  loading: '正在查询影像',
  filtered: '当前类型暂无影像',
  empty: '未查询到影像',
  error: '查询未完成',
  idle: '暂无可预览影像',
}[viewerEmptyKind.value]))

const downloadButtonLoading = computed(() =>
  downloading.value || downloadJobDownloading.value || downloadJobCancelling.value,
)
const pdfButtonLoading = computed(() =>
  exportingPdf.value || pdfJobDownloading.value || pdfJobCancelling.value,
)
const downloadButtonType = computed(() => resolveExportButtonType(downloadJob.value, ''))
const pdfButtonType = computed(() => resolveExportButtonType(pdfJob.value, ''))
const downloadButtonLabel = computed(() => {
  const job = downloadJob.value
  if (job?.status === 'PENDING' || job?.status === 'PROCESSING') {
    const total = Math.max(0, Number(job.plannedCount || 0))
    const completed = Math.min(total, Math.max(0, Number(job.processedCount || 0)))
    return total > 0
      ? `下载病案（后端生成 ${completed}/${total}）`
      : '下载病案（后端生成）'
  }
  if (job?.status === 'SUCCESS') {
    const imageCount = Math.max(0, Number(job.processedCount || job.plannedCount || 0))
    return `下载病案（${imageCount} 张，${formatBytes(job.outputBytes)}）`
  }
  return '下载病案（整份）'
})
/**
 * PDF 按钮文案跟随任务状态。原先始终显示「导出选中 PDF（N）」，而点击行为会随任务变成
 * 取消生成或下载已生成文件，文案与实际操作不一致。
 */
const pdfButtonLabel = computed(() => {
  const job = pdfJob.value
  if (job && isJobRunning(job)) {
    const total = Math.max(0, Number(job.plannedCount || 0))
    const completed = Math.min(total, Math.max(0, Number(job.processedCount || 0)))
    return total > 0 ? `取消 PDF（后端生成 ${completed}/${total}）` : '取消 PDF（后端生成）'
  }
  if (job?.status === 'SUCCESS') {
    return '下载已生成的 PDF'
  }
  return `导出选中 PDF（${selectedCount.value}）`
})
const pdfShortLabel = computed(() => {
  const job = pdfJob.value
  if (job && isJobRunning(job)) {
    return '取消 PDF'
  }
  return job?.status === 'SUCCESS' ? '下载 PDF' : 'PDF'
})

const {
  job: selectedZipJob,
  creating: selectedZipCreating,
  cancelling: selectedZipCancelling,
  downloading: selectedZipDownloading,
  start: startSelectedZip,
  cancel: cancelSelectedZip,
  download: downloadSelectedZip,
  dismiss: dismissSelectedZip,
} = useArchiveSelectedZip(selectedItems)
const selectedZipLabel = computed(() => {
  const job = selectedZipJob.value
  if (job && isJobRunning(job)) {
    return `取消选中 ZIP（${job.processedCount}/${job.plannedCount}）`
  }
  return job?.status === 'SUCCESS' ? '重新下载选中 ZIP' : `导出选中 ZIP（${selectedCount.value}）`
})
const selectedZipShortLabel = computed(() => {
  const job = selectedZipJob.value
  if (job && isJobRunning(job)) {
    return '取消 ZIP'
  }
  return job?.status === 'SUCCESS' ? '下载 ZIP' : 'ZIP'
})

async function handleSelectedZipAction() {
  try {
    const job = selectedZipJob.value
    if (job?.status === 'SUCCESS') {
      await downloadSelectedZip()
    }
    else if (job && isJobRunning(job)) {
      if (await confirmCancel('选中 ZIP')) {
        await cancelSelectedZip()
      }
    }
    else {
      dismissSelectedZip()
      await startSelectedZip()
    }
  }
  catch (error: unknown) {
    ElMessage.error((error as { message?: string })?.message || '选中 ZIP 操作失败')
  }
}

const selectionStorageKey = computed(() => {
  const bah = sanitizeParam(searchBah.value)
  const sjh = sanitizeParam(searchSjh.value)
  if (!bah && !sjh) {
    return ''
  }
  return `${ARCHIVE_SELECTION_STORAGE_PREFIX}${bah || 'none'}:${sjh || 'none'}`
})

function sanitizeParam(val: unknown): string {
  const value = Array.isArray(val) ? val[0] : val
  const text = String(value ?? '').trim()
  return text.startsWith(':') ? '' : text
}

function caseMatches(item: IdCardArchiveCase, bah: string, sjh: string) {
  return sanitizeParam(item.bah) === bah
    && sanitizeParam(item.sjh) === sjh
}

function formatBytes(value: number | undefined): string {
  const bytes = Number(value || 0)
  if (!Number.isFinite(bytes) || bytes <= 0) {
    return '大小未知'
  }
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let amount = bytes
  let index = 0
  while (amount >= 1024 && index < units.length - 1) {
    amount /= 1024
    index++
  }
  return `${amount >= 10 || index === 0 ? amount.toFixed(0) : amount.toFixed(1)} ${units[index]}`
}

function resolveExportButtonType(job: ArchiveExportJob | null, idleType: '' | 'primary') {
  if (!job) {
    return idleType
  }
  if (job.status === 'SUCCESS') {
    return 'success'
  }
  if (job.status === 'FAILED' || job.status === 'EXPIRED') {
    return 'danger'
  }
  if (job.status === 'PENDING' || job.status === 'PROCESSING' || job.status === 'CANCELLED') {
    return 'warning'
  }
  return idleType
}

function isJobRunning(job: ArchiveExportJob | null): boolean {
  return job?.status === 'PENDING' || job?.status === 'PROCESSING'
}

async function confirmCancel(label: string): Promise<boolean> {
  try {
    await actionDialog.confirm(
      `${label}正在后台生成，确定取消当前任务吗？`,
      '取消导出任务',
      {
        confirmButtonText: '取消任务',
        cancelButtonText: '继续生成',
        type: 'warning',
      },
    )
    return true
  }
  catch {
    return false
  }
}

function applyArchiveSettings(settings: EffectiveSystemSettings, applyDefaultView = true) {
  Object.assign(archiveSettings, settings)
  if (applyDefaultView) {
    viewMode.value = archiveLocalPreferences.value.archiveViewMode ?? settings.archiveDefaultView
  }
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

function updateArchiveLocalPreferences(preferences: ArchiveLocalPreferences) {
  archiveLocalPreferences.value = { ...archiveLocalPreferences.value, ...preferences }
  writeArchiveLocalPreferences(archiveLocalPreferences.value)
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

function resetArchiveLocalPreferences() {
  clearArchiveLocalPreferences()
  archiveLocalPreferences.value = {}
  selectViewMode(archiveSettings.archiveDefaultView)
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

function resetArchiveCategory(tab: ReadingSettingsTab) {
  const keys: Partial<Record<ReadingSettingsTab, (keyof ArchiveLocalPreferences)[]>> = {
    display: ['archiveViewMode', 'archiveLayoutMode', 'archiveTypeDisplayMode', 'archiveThumbnailSize', 'archiveScrollbarMode', 'archiveDepartmentColorsEnabled', 'archiveWallCardWidth', 'archiveWallArrangement', 'archiveWallDensity', 'archiveWallShowMeta', 'archiveShowTypeCode'],
    image: ['archivePreviewMode', 'archiveFitMode', 'archivePreviewScale'],
    feedback: ['archiveNotifySelected', 'archiveNotifyDeselected'],
  }
  const next = { ...archiveLocalPreferences.value }
  for (const key of keys[tab] ?? []) { delete next[key] }
  if (tab === 'display') { selectViewMode(archiveSettings.archiveDefaultView) }
  archiveLocalPreferences.value = next
  writeArchiveLocalPreferences(next)
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

async function loadArchiveSettings() {
  const revision = viewModeRevision
  const { settings } = await loadEffectiveSystemSettings()
  applyArchiveSettings(settings, revision === viewModeRevision)
}

function handleRuntimeSettingsUpdated(event: Event) {
  const settings = (event as CustomEvent<EffectiveSystemSettings>).detail
  if (settings) {
    applyArchiveSettings(settings, viewModeRevision === 0)
  }
}

function restoreSelection() {
  const key = selectionStorageKey.value
  if (!archiveSettings.archiveRememberSelection || !key || !images.value.length) {
    selectedIds.value = new Set()
    return
  }

  try {
    const raw = localStorage.getItem(key)
    const stored = raw ? JSON.parse(raw) as string[] : []
    const validKeys = new Set(images.value.map(keyOf))
    selectedIds.value = new Set(stored.filter(item => validKeys.has(item)))
  }
  catch {
    selectedIds.value = new Set()
  }
}

function persistSelection() {
  const key = selectionStorageKey.value
  if (!archiveSettings.archiveRememberSelection || !key) {
    return
  }
  try {
    localStorage.setItem(key, JSON.stringify([...selectedIds.value]))
  }
  catch {
    // 存储不可用时不影响当前选择操作。
  }
}

function clearArchiveState(message = '', reason = '') {
  resetImageLookup(reason)
  images.value = []
  patientList.value = []
  errorMsg.value = message
  selectedType.value = 'all'
  selectedImageIndex.value = 0
  selectedIds.value = new Set()
}

async function loadSelectedArchiveCase(archiveCase: IdCardArchiveCase, forceRefresh = false) {
  searchBah.value = sanitizeParam(archiveCase.bah)
  searchSjh.value = sanitizeParam(archiveCase.sjh)
  selectedType.value = 'all'
  selectedImageIndex.value = 0
  selectedIds.value = new Set()
  await loadImages(forceRefresh, archiveCase)
}

async function syncIdCardSearchFromRoute(idParam: string, bah: string, sjh: string, forceRefresh = false) {
  const isPlainIdCard = ID_CARD_PATTERN.test(idParam)
  if (forceRefresh || idCardToken.value !== idParam || !archiveCases.value.length) {
    const pending = isPlainIdCard
      ? loadArchiveCasesByIdCard(idParam)
      : loadArchiveCasesByToken(idParam)
    const version = getImageLookupVersion()
    const result = await pending
    if (version !== getImageLookupVersion() || result === undefined) {
      return
    }
    if (!result) {
      clearArchiveState(errorMsg.value || '身份证查询链接无效')
      return
    }
  }

  const resolvedToken = idCardToken.value || (isPlainIdCard ? '' : idParam)
  if (!resolvedToken) {
    clearArchiveState('身份证查询链接生成失败')
    return
  }

  const selectedCase = archiveCases.value.find(item => caseMatches(item, bah, sjh))
    || archiveCases.value[0]
  if (!selectedCase) {
    clearArchiveState(errorMsg.value || '未查询到该患者的影像病案')
    return
  }

  const selectedBah = sanitizeParam(selectedCase.bah)
  const selectedSjh = sanitizeParam(selectedCase.sjh)
  if (resolvedToken !== idParam || selectedBah !== bah || selectedSjh !== sjh) {
    await router.replace({
      path: archivePath.value,
      query: {
        id: resolvedToken,
        bah: selectedBah,
        ...(route.query.page !== undefined ? { page: route.query.page } : {}),
        ...(route.query.type !== undefined ? { type: route.query.type } : {}),
        ...(selectedSjh ? { sjh: selectedSjh } : {}),
      },
    })
    return
  }

  await loadSelectedArchiveCase(selectedCase, forceRefresh)
}

async function loadSearchFromRoute(forceRefresh = false) {
  const bah = sanitizeParam(route.query.bah)
  const sjh = sanitizeParam(route.query.sjh)
  const idToken = sanitizeParam(route.query.id)

  searchBah.value = bah
  searchSjh.value = sjh

  if (idToken) {
    await syncIdCardSearchFromRoute(idToken, bah, sjh, forceRefresh)
    return
  }

  clearIdCardSearch()
  if (bah || sjh) {
    await loadImages(forceRefresh)
  }
  else {
    clearArchiveState()
  }
}

// Position is UI state only; the existing medical lookup and route guards still
// determine which images can be loaded. Never use page/type in a data request.
function positionRouteKey() {
  return JSON.stringify([route.path, route.query.bah, route.query.sjh, route.query.id])
}

function applyPositionFromRoute() {
  if (readyPositionKey.value !== positionRouteKey() || loading.value || idCardLoading.value || !images.value.length) {
    return
  }
  const rawType = route.query.type
  const type = typeof rawType === 'string' && /^\d+$/.test(rawType) ? Number(rawType) : NaN
  const nextType = TYPE_OPTION_MAP.has(type) && images.value.some(item => Number(item.btype) === type) ? type : 'all'
  const typeChanged = selectedType.value !== nextType
  selectedType.value = nextType
  const rawPage = route.query.page
  const number = typeof rawPage === 'string' && /^\d+$/.test(rawPage) ? Number(rawPage) : 1
  const page = Number.isSafeInteger(number) ? Math.max(1, Math.min(filteredImages.value.length, number)) : 1
  // URL echoes must not reposition an already selected thumbnail.
  if (!typeChanged && selectedImageIndex.value === page - 1) { return }
  selectedImageIndex.value = page - 1
  nextTick(() => thumbStripRef.value?.scrollToIndex(selectedImageIndex.value))
}

async function syncSearchFromRoute(forceRefresh = false) {
  const generation = ++positionLoadGeneration
  const key = positionRouteKey()
  readyPositionKey.value = ''
  pendingLocalPosition.value = null
  await loadSearchFromRoute(forceRefresh)
  if (generation === positionLoadGeneration && key === positionRouteKey()) {
    readyPositionKey.value = key
    const pending = takePendingLocalPosition()
    if (pending && pending.key === key && pending.generation === generation && pending.images === images.value
      && pending.index === selectedImageIndex.value && pending.type === selectedType.value) {
      syncPositionToRoute()
    }
    else {
      applyPositionFromRoute()
    }
  }
}

function syncPositionToRoute() {
  // External ticket routes revalidate the session on every navigation. Keep
  // ordinary in-session image browsing independent of that network request.
  if (isExternalTicketMode.value || !filteredImages.value.length) {
    return
  }
  const key = positionRouteKey()
  if (readyPositionKey.value !== key || loading.value || idCardLoading.value) {
    // Images can arrive before patient metadata. Preserve a user's early
    // navigation only if this exact dataset and lookup generation survive.
    pendingLocalPosition.value = { key, generation: positionLoadGeneration, images: images.value, index: selectedImageIndex.value, type: selectedType.value }
    return
  }
  const page = selectedImageIndex.value + 1
  const type = selectedType.value === 'all' ? undefined : String(selectedType.value)
  const nextPage = page === 1 ? undefined : String(page)
  void router.replace({ path: route.path, query: { ...route.query, page: nextPage, type }, hash: route.hash })
}

async function handleIdCardSearch() {
  const idCard = normalizeIdCardInput(searchIdCard.value)
  if (!ID_CARD_PATTERN.test(idCard)) {
    const message = describeIdCardInput(idCard).message || '请输入正确的 15 位或 18 位身份证号'
    clearArchiveState(message, 'INVALID_INPUT')
    ElMessage.warning(message)
    return
  }

  const pending = loadArchiveCasesByIdCard(idCard)
  const version = getImageLookupVersion()
  const result = await pending
  if (version !== getImageLookupVersion() || result === undefined) {
    return
  }
  const firstCase = result?.cases?.[0]
  if (!result?.token || !firstCase) {
    clearArchiveState(errorMsg.value || '未查询到该患者的影像病案')
    return
  }

  const bah = sanitizeParam(firstCase.bah)
  const sjh = sanitizeParam(firstCase.sjh)
  await router.push({
    path: archivePath.value,
    query: {
      id: result.token,
      bah,
      ...(sjh ? { sjh } : {}),
    },
  })
}

async function handleSearch() {
  if (searchIdCard.value.trim()) {
    await handleIdCardSearch()
    return
  }

  clearIdCardSearch()
  const bah = sanitizeParam(searchBah.value)
  const sjh = sanitizeParam(searchSjh.value)
  const validationMessage = getArchiveLookupValidationMessage(bah, sjh)

  searchBah.value = bah
  searchSjh.value = sjh

  if (validationMessage) {
    clearArchiveState(validationMessage, requiresSjhForBah(bah) && !sjh ? 'NEEDS_SJH' : 'INVALID_INPUT')
    ElMessage.warning(validationMessage)
    return
  }

  const query: Record<string, string> = {}
  if (bah) {
    query.bah = bah
  }
  if (sjh) {
    query.sjh = sjh
  }

  const location = { path: archivePath.value, query }
  if (bah === sanitizeParam(route.query.bah) && sjh === sanitizeParam(route.query.sjh) && !route.query.id) {
    selectedType.value = 'all'
    selectedImageIndex.value = 0
    syncPositionToRoute()
    await syncSearchFromRoute()
    return
  }

  await router.push(location)
}

async function handleRefresh() {
  const selectionKey = selectionStorageKey.value
  if (selectionKey) {
    localStorage.removeItem(selectionKey)
  }
  selectedIds.value = new Set()
  await syncSearchFromRoute(true)
}

async function selectArchiveCase(archiveCase: IdCardArchiveCase) {
  const token = idCardToken.value || sanitizeParam(route.query.id)
  if (!token) {
    return
  }
  const bah = sanitizeParam(archiveCase.bah)
  const sjh = sanitizeParam(archiveCase.sjh)
  const location = {
    path: archivePath.value,
    query: {
      id: token,
      bah,
      ...(sjh ? { sjh } : {}),
    },
  }
  if (router.resolve(location).fullPath === route.fullPath) {
    await loadSelectedArchiveCase(archiveCase)
    return
  }
  await router.push(location)
}

function selectImage(index: number) {
  if (!Number.isInteger(index) || index < 0 || index >= filteredImages.value.length) { return }
  selectedImageIndex.value = index
  thumbStripRef.value?.scrollToIndex(index)
  syncPositionToRoute()
}

// The anchor belongs to the current ordered image set, never a previous
// dossier, category, or stale response. Focus changes alone cannot move it.
let selectionAnchor: { scope: GalleryImage[], index: number } | null = null

// Only explicit user operations produce feedback; restore and pruning never do.
let selectionMessage: ReturnType<typeof notify.info> | undefined
function withSelectionFeedback(change: () => void) {
  const { archiveNotifySelected, archiveNotifyDeselected } = archiveDisplaySettings.value
  if (!archiveNotifySelected && !archiveNotifyDeselected) {
    change()
    return
  }
  const before = selectedIds.value
  change()
  const after = selectedIds.value
  if (before === after) { return }
  let added = 0
  let removed = 0
  for (const key of after) { if (!before.has(key)) { added++ } }
  for (const key of before) { if (!after.has(key)) { removed++ } }
  const parts: string[] = []
  if (added && archiveNotifySelected) { parts.push(`已选中 ${added} 张影像`) }
  if (removed && archiveNotifyDeselected) { parts.push(`已取消选中 ${removed} 张影像`) }
  if (!parts.length) { return }
  selectionMessage?.close()
  const message = `${parts.join('，')} · 当前已选 ${after.size} 张`
  selectionMessage = (added && archiveNotifySelected && !(removed && archiveNotifyDeselected) ? notify.success : notify.info)(message, { duration: 1500, grouping: false })
}
function dismissSelectionMessage() {
  selectionMessage?.close()
  selectionMessage = undefined
}

function handleCardClick(index: number, event: MouseEvent) {
  const scope = filteredImages.value
  const image = scope[index]
  if (!image) {
    return
  }
  const additive = event.ctrlKey || event.metaKey
  if (showSelectionStatus.value) {
    if (event.shiftKey) {
      const anchor = selectionAnchor?.scope === scope ? selectionAnchor.index : index
      withSelectionFeedback(() => selectItems(scope.slice(Math.min(anchor, index), Math.max(anchor, index) + 1), scope, additive))
      selectionAnchor = { scope, index: anchor }
    }
    else {
      if (additive) {
        withSelectionFeedback(() => toggleSelect(image))
      }
      selectionAnchor = { scope, index }
    }
  }
  if (index !== selectedImageIndex.value) {
    selectImage(index)
  }
}

function toggleImageSelection(image: GalleryImage, intent: SelectionIntent = 'toggle') {
  if (!showSelectionStatus.value || loading.value || idCardLoading.value) {
    return
  }
  // Virtual-list rows may wrap the source object. Resolve by stable image
  // identity within the current dossier rather than comparing object proxies.
  const key = keyOf(image)
  const current = key && images.value.find(item => keyOf(item) === key)
  if (!current) {
    return
  }
  const scope = filteredImages.value
  const index = scope.findIndex(item => keyOf(item) === key)
  if (index >= 0) {
    selectionAnchor = { scope, index }
  }
  withSelectionFeedback(() => {
    if (intent === 'select') { selectCheckedImage(current) }
    else if (intent === 'deselect') { deselectImage(current) }
    else { toggleSelect(current) }
  })
}

function selectType(value: number | 'all') {
  selectedType.value = value
  selectedImageIndex.value = 0
  syncPositionToRoute()
}

function imagesOfType(type: number) {
  return images.value.filter(image => Number(image.btype) === type)
}

function isTypeSelected(type: number) {
  const typeImages = imagesOfType(type)
  return typeImages.length > 0 && typeImages.every(isSelected)
}

function isTypeIndeterminate(type: number) {
  const typeImages = imagesOfType(type)
  return typeImages.some(isSelected) && !isTypeSelected(type)
}

function toggleTypeSelection(type: number) {
  withSelectionFeedback(() => toggleItems(imagesOfType(type)))
}

function toggleAllSelection() {
  withSelectionFeedback(() => toggleItems(images.value))
}

function toggleFilteredSelection() {
  withSelectionFeedback(() => toggleItems(filteredImages.value))
}

function toggleCurrent(intent: SelectionIntent = 'toggle') {
  if (currentImage.value) {
    toggleImageSelection(currentImage.value, intent)
  }
}

function handleSaveType(image: GalleryImage, type: number) {
  if (currentImage.value !== image) {
    ElMessage.warning('当前影像已切换，请重新确认分类')
    return
  }
  saveImageType(image, type)
}

const printOpen = ref(false)
const printSnapshot = shallowRef<GalleryImage[]>([])
const printSecurityMark = ref('')
const printFilename = ref('')
const studioExporting = ref(false)
let studioPdfController: AbortController | undefined
let printEpoch = -1
let printLookup = -1

function canPrint() {
  return showSelectionStatus.value && userStore.isSessionVerified && auth('record:read') && userStore.sessionEpoch === printEpoch
    && getImageLookupVersion() === printLookup && !loading.value && !idCardLoading.value
}

function closePrint() {
  studioPdfController?.abort()
  studioPdfController = undefined
  studioExporting.value = false
  printOpen.value = false
  printSnapshot.value = []
  printFilename.value = ''
  cancelPrint()
}

function handlePrint() {
  if (!showSelectionStatus.value || !userStore.isSessionVerified || !auth('record:read') || loading.value || idCardLoading.value || printing.value) { return }
  if (!selectedItems.value.length || selectedItems.value.length > ARCHIVE_PRINT_MAX_IMAGES) {
    ElMessage.warning(`请选择 1–${ARCHIVE_PRINT_MAX_IMAGES} 张影像，超出上限请分批打印`)
    return
  }
  printSnapshot.value = selectedItems.value.map(image => ({ ...image }))
  printFilename.value = archivePrintFilename(printSnapshot.value, patientList.value)
  printEpoch = userStore.sessionEpoch
  printLookup = getImageLookupVersion()
  printSecurityMark.value = archiveSettings.archiveWatermarkEnabled
    ? `${resolveArchiveWatermarkUserId(userStore.profile, userStore.account)} · ${formatArchiveWatermarkTime(new Date())}`
    : ''
  printOpen.value = true
}

watch(printOpen, (open) => { if (!open) { closePrint() } })

async function confirmStudioPdf(plan: PrintPlan) {
  const allowed = () => printOpen.value && canPrint() && auth('record:pdf:export')
  if (!allowed() || studioExporting.value || printing.value || !supportsDirectPdf(plan)) { return }
  const ids = plan.images.map(image => image.id)
  if (ids.some(id => id === undefined) || new Set(ids).size !== ids.length || ids.some(id => !printSnapshot.value.some(image => image.id === id))) {
    ElMessage.warning('打印影像清单无效，请重新打开工作台')
    return
  }
  const current = new AbortController()
  studioPdfController = current
  studioExporting.value = true
  const valid = () => !current.signal.aborted && studioPdfController === current && allowed()
  try {
    const response = await getSelectedImagesPdfExportPlan(ids as number[])
    if (!valid()) { return }
    const authorization = response?.data
    if (!authorization || authorization.format !== 'PDF' || authorization.executionMode !== 'CLIENT_PDF'
      || authorization.selectedCount !== ids.length || !Number.isSafeInteger(authorization.clientPdfMaxImages)
      || authorization.clientPdfMaxImages < 1 || ids.length > Math.min(20, authorization.clientPdfMaxImages)) {
      throw new Error('本次选页不符合客户端 PDF 导出条件，请分批导出或使用原有导出功能')
    }
    requireArchiveExportSize(authorization.estimatedBytes)
    const blob = requireArchiveExportBlob(await createPrintLayoutPdf(plan, current.signal))
    if (!valid()) { return }
    downloadBlob(blob, `${plan.filename}.pdf`, 1000)
    ElMessage.success('已生成排版 PDF')
  }
  catch (error) {
    if (valid()) { ElMessage.error(error instanceof Error ? error.message : 'PDF 导出失败') }
  }
  finally {
    if (studioPdfController === current) {
      studioPdfController = undefined
      studioExporting.value = false
    }
  }
}

function confirmPrint(plan: PrintPlan) {
  if (!printOpen.value || !canPrint() || studioExporting.value) { closePrint(); return }
  void printSelected(plan.images, plan, () => printOpen.value && canPrint())
}

watch([images, () => route.query.bah, () => route.query.sjh, () => route.query.id, showSelectionStatus, () => userStore.sessionEpoch, () => userStore.isSessionVerified, () => auth('record:read'), () => auth('record:pdf:export'), () => archiveSettings.archiveWatermarkEnabled, () => archiveSettings.archiveWatermarkOpacity], () => {
  if (printOpen.value) { closePrint() }
}, { flush: 'sync' })

async function handleDownloadAction() {
  const current = downloadJob.value
  if (!current) {
    await handleDownload()
    return
  }
  if (current.status === 'SUCCESS') {
    await downloadPreparedArchive()
    return
  }
  if (isJobRunning(current)) {
    if (await confirmCancel('病案 ZIP')) {
      await cancelDownloadJob()
    }
    return
  }
  dismissDownloadJob()
  await nextTick()
  await handleDownload()
}

async function handleExportPdfAction() {
  const current = pdfJob.value
  if (!current) {
    await exportSelectedPdf(selectedItems.value)
    return
  }
  if (current.status === 'SUCCESS') {
    await downloadPreparedPdf()
    return
  }
  if (isJobRunning(current)) {
    if (await confirmCancel('病案 PDF')) {
      await cancelPdfJob()
    }
    return
  }
  dismissPdfJob()
  await nextTick()
  await exportSelectedPdf(selectedItems.value)
}

function selectRecentLookup(item: ArchiveSearchHistoryItem) {
  searchIdCard.value = ''
  searchBah.value = item.bah
  searchSjh.value = item.sjh
  void handleSearch()
}

function goBack() {
  router.push('/statistics-detail')
}

function navigate(delta: number) {
  if (!filteredImages.value.length) {
    return
  }
  const next = Math.min(
    filteredImages.value.length - 1,
    Math.max(0, selectedImageIndex.value + delta),
  )
  selectImage(next)
}

function isImagePreviewOpen() {
  return [...document.querySelectorAll<HTMLElement>('.el-image-viewer__wrapper')].some((viewer) => {
    const style = window.getComputedStyle(viewer)
    return style.display !== 'none' && style.visibility !== 'hidden'
  })
}

function openCurrentImageViewer() {
  if (isWallLayout.value) {
    archiveWallRef.value?.openImageViewer()
  }
  else {
    previewPanelRef.value?.openImageViewer()
  }
}

function closeImageViewers() {
  previewPanelRef.value?.closeImageViewer()
  archiveWallRef.value?.closeImageViewer()
}

/** 焦点在自带激活语义的控件上时，Enter/Space 交给控件本身（按钮点击、勾选框切换），避免双重触发。 */
function isActivatableTarget(target: HTMLElement | null): boolean {
  if (!target) {
    return false
  }
  if (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable) {
    return true
  }
  return Boolean(target.closest('button, a, select, [role="checkbox"], [role="switch"], [role="radio"], [role="combobox"], [role="menuitem"], [role="option"], [role="slider"], [contenteditable], .el-dialog, .el-message-box, .el-popover, .el-select__popper, .reader-more-panel, .reader-adjustments'))
}

function onKeydown(e: KeyboardEvent) {
  if (printOpen.value || readingSettingsOpen.value) { return }
  if (e.defaultPrevented || e.isComposing || e.altKey) {
    return
  }
  const target = e.target as HTMLElement | null
  if (isActivatableTarget(target)) {
    return
  }
  if (!filteredImages.value.length) {
    return
  }

  const previewOpen = isImagePreviewOpen()
  // Only undo inside the reader, not in text inputs or other app surfaces.
  if ((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key.toLowerCase() === 'z') {
    if (showSelectionStatus.value && !e.repeat && !loading.value && !idCardLoading.value
      && target?.closest('.preview-panel, .archive-wall, .thumb-item, .el-image-viewer__wrapper')) {
      let undone = false
      withSelectionFeedback(() => { undone = undoSelection() })
      if (undone) {
        e.preventDefault()
        selectionAnchor = null
      }
    }
    return
  }
  if (e.ctrlKey || e.metaKey) { return }

  // 全局统一快捷键（无论缩略图/平铺/全屏模式）：
  // 空格 = 开启全屏预览，再按一次关闭；回车 = 选中；Shift+回车 = 取消当前预览图。
  if (e.key === ' ' || e.code === 'Space') {
    e.preventDefault()
    if (previewOpen) {
      closeImageViewers()
    }
    else {
      openCurrentImageViewer()
    }
    return
  }
  if (e.key === 'Enter') {
    e.preventDefault()
    if (showSelectionStatus.value && !e.repeat && !loading.value && !idCardLoading.value) {
      toggleCurrent(e.shiftKey ? 'deselect' : 'select')
    }
    return
  }

  // 全屏查看器自己监听方向键（左右切图），页面再处理一次会一次翻两张，交还给查看器。
  // W/S 不在查看器的监听里，走页面 selectImage 后由 watcher 同步查看器翻页。
  if (previewOpen && (e.key === 'ArrowLeft' || e.key === 'ArrowRight'
    || e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
    return
  }

  if (e.key === 'ArrowLeft') {
    e.preventDefault()
    navigate(-1)
  }
  else if (e.key === 'ArrowRight') {
    e.preventDefault()
    navigate(1)
  }
  else if ((previewMode.value === 'single' || isWallLayout.value) && e.key === 'ArrowUp') {
    e.preventDefault()
    navigate(-1)
  }
  else if ((previewMode.value === 'single' || isWallLayout.value) && e.key === 'ArrowDown') {
    e.preventDefault()
    navigate(1)
  }
  else if (e.key === 'w' || e.key === 'W') {
    e.preventDefault()
    navigate(-1)
  }
  else if (e.key === 's' || e.key === 'S') {
    e.preventDefault()
    navigate(1)
  }
  else if (e.key === 'Home') {
    e.preventDefault()
    selectImage(0)
  }
  else if (e.key === 'End') {
    e.preventDefault()
    selectImage(filteredImages.value.length - 1)
  }
}

watch(filteredImages, () => {
  selectionAnchor = null
  if (selectedImageIndex.value >= filteredImages.value.length) {
    selectedImageIndex.value = 0
  }
  thumbStripRef.value?.resetVisible()
  nextTick(() => thumbStripRef.value?.scrollToIndex(selectedImageIndex.value))
})

watch(
  [() => route.query.bah, () => route.query.sjh, () => route.query.id],
  () => void syncSearchFromRoute(),
  { immediate: true },
)

watch([() => route.query.page, () => route.query.type], applyPositionFromRoute)

watch(
  [images, selectionStorageKey, () => archiveSettings.archiveRememberSelection],
  () => nextTick(restoreSelection),
)

watch(selectedIds, persistSelection)
watch([selectionStorageKey, showSelectionStatus, () => userStore.sessionEpoch, () => userStore.isSessionVerified], () => { clearUndo(); dismissSelectionMessage() }, { flush: 'sync' })

watch(() => archiveSettings.archiveRememberSelection, (enabled) => {
  if (!enabled && selectionStorageKey.value) {
    localStorage.removeItem(selectionStorageKey.value)
  }
})

onMounted(() => {
  document.body.classList.add('archive-immersive')
  window.addEventListener('keydown', onKeydown)
  window.addEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, handleRuntimeSettingsUpdated)
  void loadArchiveSettings()
})

onUnmounted(() => {
  dismissSelectionMessage()
  document.body.classList.remove('archive-immersive')
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, handleRuntimeSettingsUpdated)
})
</script>

<template>
  <div class="archive-page" :class="`scrollbars-${archiveDisplaySettings.archiveScrollbarMode}`">
    <PrintStudio v-if="printOpen" v-model="printOpen" :images="printSnapshot" :filename="printFilename" :security-mark="printSecurityMark" :security-opacity="archiveSettings.archiveWatermarkOpacity" :printing="printing || studioExporting" :can-export-pdf="auth('record:pdf:export')" @pdf="confirmStudioPdf" @print="confirmPrint" @close="closePrint" />
    <ArchiveMoreSettings
      class="archive-more-settings-float"
      :view-mode="viewMode"
      :preview-mode="previewMode"
      :type-display-mode="typeDisplayMode"
      :thumbnail-size="archiveDisplaySettings.archiveThumbnailSize"
      :fit-mode="archiveDisplaySettings.archiveFitMode"
      :preview-scale="archiveDisplaySettings.archivePreviewScale"
      :scrollbar-mode="archiveDisplaySettings.archiveScrollbarMode"
      :department-colors-enabled="archiveDisplaySettings.archiveDepartmentColorsEnabled"
      :layout-mode="archiveDisplaySettings.archiveLayoutMode"
      :wall-card-width="archiveDisplaySettings.archiveWallCardWidth"
      :wall-density="archiveDisplaySettings.archiveWallDensity"
      :wall-arrangement="archiveDisplaySettings.archiveWallArrangement"
      :wall-show-meta="archiveDisplaySettings.archiveWallShowMeta"
      :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
      :notify-selected="archiveDisplaySettings.archiveNotifySelected"
      :notify-deselected="archiveDisplaySettings.archiveNotifyDeselected"
      :selection-enabled="showSelectionStatus"
      @update:view-mode="selectViewMode($event); updateArchiveLocalPreferences({ archiveViewMode: $event })"
      @update:preview-mode="updateArchiveLocalPreferences({ archivePreviewMode: $event })"
      @update:type-display-mode="updateArchiveLocalPreferences({ archiveTypeDisplayMode: $event })"
      @update:fit-mode="updateArchiveLocalPreferences({ archiveFitMode: $event })"
      @update:preview-scale="updateArchiveLocalPreferences({ archivePreviewScale: $event })"
      @update:scrollbar-mode="updateArchiveLocalPreferences({ archiveScrollbarMode: $event })"
      @update:department-colors-enabled="updateArchiveLocalPreferences({ archiveDepartmentColorsEnabled: $event })"
      @update:thumbnail-size="updateArchiveLocalPreferences({ archiveThumbnailSize: $event })"
      @update:layout-mode="updateArchiveLocalPreferences({ archiveLayoutMode: $event })"
      @update:wall-card-width="updateArchiveLocalPreferences({ archiveWallCardWidth: $event })"
      @update:wall-density="updateArchiveLocalPreferences({ archiveWallDensity: $event })"
      @update:wall-arrangement="updateArchiveLocalPreferences({ archiveWallArrangement: $event })"
      @update:show-type-code="updateArchiveLocalPreferences({ archiveShowTypeCode: $event })"
      @update:wall-show-meta="updateArchiveLocalPreferences({ archiveWallShowMeta: $event })"
      @update:notify-selected="updateArchiveLocalPreferences({ archiveNotifySelected: $event })"
      @update:notify-deselected="updateArchiveLocalPreferences({ archiveNotifyDeselected: $event })"
      @reset-category="resetArchiveCategory"
      @reset="resetArchiveLocalPreferences"
    />

    <div
      class="archive-workspace"
      :class="{
        'has-viewer': showViewer,
        'is-empty': !showViewer,
        'is-list-mode': viewMode === 'list',
        'is-wall-layout': isWallLayout,
        'is-viewer-empty': showViewer && !filteredImages.length && viewerEmptyKind !== 'loading',
      }"
      :style="archiveWorkspaceStyle"
    >
      <section v-if="isWallLayout" class="archive-wall-shell">
        <ArchiveWall
          ref="archiveWallRef"
          :images="filteredImages"
          :selected-index="selectedImageIndex"
          :is-selected="isSelected"
          :card-width="archiveDisplaySettings.archiveWallCardWidth"
          :density="archiveDisplaySettings.archiveWallDensity"
          :arrangement="archiveDisplaySettings.archiveWallArrangement"
          :show-meta="archiveDisplaySettings.archiveWallShowMeta"
          :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
          :selection-enabled="showSelectionStatus"
          :saving-type="savingType"
          :loading="loading"
          @select="selectImage"
          @card-click="handleCardClick"
          @toggle="toggleImageSelection"
          @save-type="handleSaveType"
        />

        <div class="archive-wall-toolbar" aria-label="全景平铺操作工具条">
          <div class="archive-wall-summary">
            <strong>病案号 {{ searchBah || '-' }}</strong>
            <span v-if="currentImage?.sjh || searchSjh">上架号 {{ currentImage?.sjh || searchSjh }}</span>
            <span>{{ filteredImages.length }} 张影像</span>
          </div>

          <div class="archive-wall-toolbar-controls">
            <el-select
              :model-value="selectedType"
              class="archive-wall-type-select"
              size="small"
              aria-label="筛选影像分类"
              @update:model-value="selectType($event as number | 'all')"
            >
              <el-option :label="`全部类型 (${images.length})`" value="all" />
              <el-option
                v-for="item in typeStats"
                :key="item.value"
                :label="`${item.label} (${item.count})`"
                :value="item.value"
              />
            </el-select>

            <template v-if="showSelectionStatus">
              <el-button size="small" :type="filteredImagesSelected ? 'primary' : undefined" plain @click="toggleFilteredSelection">
                {{ filteredImagesSelected ? '取消当前全选' : '全选当前类型' }}
              </el-button>
              <span class="archive-wall-selected-count" aria-live="polite">已选 {{ selectedCount }} 张</span>
            </template>

            <div v-if="!isExternalTicketMode" class="archive-wall-toolbar-actions">
              <el-button
                size="small"
                :type="downloadButtonType || undefined"
                :icon="Download"
                :loading="downloadButtonLoading"
                :disabled="loading || idCardLoading"
                @click="handleDownloadAction"
              >
                {{ downloadButtonLabel }}
              </el-button>
              <el-button
                v-if="showSelectionStatus"
                size="small"
                :icon="Download"
                :disabled="!selectedCount"
                :loading="selectedZipCreating || selectedZipCancelling || selectedZipDownloading"
                @click="handleSelectedZipAction"
              >
                {{ selectedZipLabel }}
              </el-button>
              <el-button size="small" :icon="Printer" :loading="printing" :disabled="!selectedCount" @click="handlePrint">
                打印选中页面
                <template v-if="selectedCount">
                  （{{ selectedCount }}）
                </template>
              </el-button>
              <el-button
                size="small"
                :type="pdfButtonType || undefined"
                :icon="Document"
                :loading="pdfButtonLoading"
                :disabled="!pdfJob && !selectedCount"
                @click="handleExportPdfAction"
              >
                {{ pdfButtonLabel }}
              </el-button>
            </div>
          </div>
        </div>
      </section>

      <template v-else>
        <section class="archive-sidebar">
          <ArchiveHeader
            ref="archiveHeaderRef"
            v-model:search-id-card="searchIdCard"
            v-model:search-bah="searchBah"
            v-model:search-sjh="searchSjh"
            :loading="loading || idCardLoading"
            :show-back="showBackToStatisticsDetail"
            :can-refresh="showViewer"
            :lookup-presentation="!showViewer"
            :show-history-trigger="showViewer"
            :image-index="selectedImageIndex"
            :image-total="filteredImages.length"
            @jump="selectImage"
            @back="goBack"
            @refresh="handleRefresh"
            @search="handleSearch"
          />

          <ArchiveSearchBar
            v-model:search-id-card="searchIdCard"
            v-model:search-bah="searchBah"
            v-model:search-sjh="searchSjh"
            :loading="loading || idCardLoading"
            :labelled="!showViewer"
            @search="handleSearch"
          />

          <ArchiveCaseList
            :cases="archiveCases"
            :active-bah="searchBah"
            :active-sjh="searchSjh"
            :masked-id-card="maskedIdCard"
            :department-colors-enabled="archiveDisplaySettings.archiveDepartmentColorsEnabled"
            :loading="idCardLoading"
            @select="selectArchiveCase"
          />

          <PatientCard :patient="patient" :sjh="currentImage?.sjh || searchSjh" :loading="patientLoading" />

          <ArchiveQueryFailure
            v-if="errorMsg && !isExternalTicketMode"
            :message="errorMsg"
            :reason="lookupReason"
            :request-id="requestId"
            :query="submittedImageQuery"
            @retry="handleRefresh"
          />
          <el-alert v-else-if="errorMsg" :title="errorMsg" type="error" show-icon />

          <template v-if="images.length > 0">
            <TypeFilterBar
              v-model:selected-type="selectedType"
              v-model:display-mode="typeDisplayMode"
              :type-stats="typeStats"
              :total-count="images.length"
              :all-selected="allImagesSelected"
              :all-indeterminate="allImagesIndeterminate"
              :is-type-selected="isTypeSelected"
              :is-type-indeterminate="isTypeIndeterminate"
              @select-type="selectType"
              @toggle-all-selection="toggleAllSelection"
              @toggle-type-selection="toggleTypeSelection"
            />
          </template>

          <!-- 尚未查询：用最近查询代替插画，一次点击即可回到上次的病案；外部访问没有搜索记录，保留原空态。 -->
          <template v-else-if="!showViewer && !loading && !idCardLoading && !errorMsg">
            <ArchiveRecentLookups
              v-if="showSelectionStatus"
              class="archive-empty-recent"
              heading-tag="h3"
              :limit="recentLookupLimit"
              @select="selectRecentLookup"
            >
              <template #actions>
                <el-button class="archive-history-link" text size="small" @click="archiveHeaderRef?.openAllHistory()">
                  全部记录
                  <FaIcon name="i-lucide:chevron-right" aria-hidden="true" />
                </el-button>
              </template>
              <template #empty>
                <span class="archive-history-empty">
                  <FaIcon name="i-lucide:history" class="archive-history-empty__icon" aria-hidden="true" />
                  <span class="archive-history-empty__copy">
                    <strong>暂无查询记录</strong>
                    <span>最近 {{ recentLookupLimit }} 次成功查询会显示在这里</span>
                  </span>
                </span>
              </template>
            </ArchiveRecentLookups>
            <div v-else class="empty-state">
              <AppEmpty icon="i-lucide:scan-search" description="输入身份证号、病案号或上架号查询影像" />
            </div>
          </template>

          <!--
            底部操作区：上排是「对选中影像」的三项操作，选中数量只写一次；下排是不依赖选择的整份下载。
            按钮可见文字收短，完整说明（含进度）放在 aria-label / title 中。
          -->
          <div v-if="images.length > 0 && (showSelectionStatus || !isExternalTicketMode)" class="archive-bottom-actions">
            <div class="archive-selection-actions" role="group" :aria-label="`对已选 ${selectedCount} 张影像的操作`">
              <span v-if="showSelectionStatus" class="archive-selection-count" aria-live="polite" :class="{ 'is-empty': !selectedCount }">
                已选 <b>{{ selectedCount }}</b> 张
              </span>
              <el-button
                v-if="showSelectionStatus"
                :icon="Download"
                :disabled="!selectedCount"
                :loading="selectedZipCreating || selectedZipCancelling || selectedZipDownloading"
                :aria-label="selectedZipLabel"
                :title="selectedZipLabel"
                @click="handleSelectedZipAction"
              >
                {{ selectedZipShortLabel }}
              </el-button>
              <el-button
                v-if="!isExternalTicketMode"
                :icon="Printer"
                :loading="printing"
                :disabled="!selectedCount"
                :aria-label="`打印选中页面（${selectedCount}）`"
                :title="`打印选中页面（${selectedCount}）`"
                @click="handlePrint"
              >
                打印
              </el-button>
              <el-button
                v-if="!isExternalTicketMode"
                :type="pdfButtonType || undefined"
                :icon="Document"
                :loading="pdfButtonLoading"
                :disabled="!pdfJob && !selectedCount"
                :aria-label="pdfButtonLabel"
                :title="pdfButtonLabel"
                @click="handleExportPdfAction"
              >
                {{ pdfShortLabel }}
              </el-button>
            </div>
            <el-button
              v-if="!isExternalTicketMode"
              class="archive-download-all"
              :type="downloadButtonType || undefined"
              :icon="Download"
              :loading="downloadButtonLoading"
              :disabled="loading || idCardLoading"
              @click="handleDownloadAction"
            >
              {{ downloadButtonLabel }}
            </el-button>
          </div>
        </section>

        <div v-if="showViewer" class="viewer-layout">
          <ThumbStrip
            ref="thumbStripRef"
            v-model:view-mode="viewMode"
            :images="filteredImages"
            :empty-kind="viewerEmptyKind"
            :selected-index="selectedImageIndex"
            :is-selected="isSelected"
            :thumbnail-size="archiveDisplaySettings.archiveThumbnailSize"
            :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
            :preload-count="archiveSettings.archivePreloadCount"
            @select="selectImage"
            @card-click="handleCardClick"
            @toggle="toggleImageSelection"
          />
        </div>

        <PreviewPanel
          v-if="showViewer"
          ref="previewPanelRef"
          v-model:display-mode="previewMode"
          :image="currentImage"
          :preview-list="previewList"
          :index="selectedImageIndex"
          :total="filteredImages.length"
          :is-selected="currentImage ? isSelected(currentImage) : false"
          :show-selection-status="showSelectionStatus"
          :saving-type="savingType"
          :loading="loading || idCardLoading"
          :fit-mode="archiveDisplaySettings.archiveFitMode"
          :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
          :preview-scale="archiveDisplaySettings.archivePreviewScale"
          :empty-description="viewerEmptyDescription"
          :empty-kind="viewerEmptyKind"
          @toggle="toggleCurrent"
          @save-type="handleSaveType"
          @navigate="navigate"
          @select="selectImage"
        />
      </template>
    </div>
  </div>
</template>

<style scoped>
/* Only programmatically restored reader focus: keep real controls and
 * the existing high-contrast focus indicators intact, including the viewer. */
:global([data-mrr-reader-handoff]:focus) {
  outline: none;
}

.archive-page {
  position: relative;
  box-sizing: border-box;
  height: 100%;
  min-height: 0;
  padding: 8px;
  background: var(--surface-muted);
}

.archive-page.scrollbars-hidden :deep(.case-list),
.archive-page.scrollbars-hidden :deep(.archive-sidebar),
.archive-page.scrollbars-hidden :deep(.thumb-strip),
.archive-page.scrollbars-hidden :deep(.preview-stage),
.archive-page.scrollbars-hidden :deep(.archive-wall) {
  scrollbar-width: none;
}

.archive-page.scrollbars-hidden :deep(.case-list::-webkit-scrollbar),
.archive-page.scrollbars-hidden :deep(.archive-sidebar::-webkit-scrollbar),
.archive-page.scrollbars-hidden :deep(.thumb-strip::-webkit-scrollbar),
.archive-page.scrollbars-hidden :deep(.preview-stage::-webkit-scrollbar),
.archive-page.scrollbars-hidden :deep(.archive-wall::-webkit-scrollbar) {
  display: none;
}

.archive-page.scrollbars-semi-hidden :deep(.case-list),
.archive-page.scrollbars-semi-hidden :deep(.archive-sidebar),
.archive-page.scrollbars-semi-hidden :deep(.thumb-strip),
.archive-page.scrollbars-semi-hidden :deep(.preview-stage),
.archive-page.scrollbars-semi-hidden :deep(.archive-wall) {
  scrollbar-gutter: stable both-edges;
  scrollbar-color: transparent transparent;
  scrollbar-width: thin;
}

.archive-page.scrollbars-semi-hidden :deep(.case-list::-webkit-scrollbar),
.archive-page.scrollbars-semi-hidden :deep(.archive-sidebar::-webkit-scrollbar),
.archive-page.scrollbars-semi-hidden :deep(.thumb-strip::-webkit-scrollbar),
.archive-page.scrollbars-semi-hidden :deep(.preview-stage::-webkit-scrollbar),
.archive-page.scrollbars-semi-hidden :deep(.archive-wall::-webkit-scrollbar) {
  display: block;
  width: 6px;
  height: 6px;
}

.archive-page.scrollbars-semi-hidden :deep(.case-list::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.archive-sidebar::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.thumb-strip::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.preview-stage::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.archive-wall::-webkit-scrollbar-thumb) {
  background: transparent;
}

.archive-page.scrollbars-semi-hidden :deep(.case-list:hover),
.archive-page.scrollbars-semi-hidden :deep(.archive-sidebar:hover),
.archive-page.scrollbars-semi-hidden :deep(.thumb-strip:hover),
.archive-page.scrollbars-semi-hidden :deep(.preview-stage:hover),
.archive-page.scrollbars-semi-hidden :deep(.archive-wall:hover) {
  scrollbar-color: hsl(var(--scrollbar-color)) transparent;
}

.archive-page.scrollbars-semi-hidden :deep(.case-list:hover::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.archive-sidebar:hover::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.thumb-strip:hover::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.preview-stage:hover::-webkit-scrollbar-thumb),
.archive-page.scrollbars-semi-hidden :deep(.archive-wall:hover::-webkit-scrollbar-thumb) {
  background: hsl(var(--scrollbar-color));
}

.archive-more-settings-float {
  position: fixed;
  top: calc(var(--g-header-actual-height) + var(--g-tabbar-actual-height) + 16px);
  right: 16px;

  /* 档案袋局部叠放：高于顶栏，低于 Element Plus 弹层；见 DESIGN.md §2.8。 */
  z-index: calc(var(--mrr-z-header) + 10);
}

.archive-workspace {
  min-width: 0;
  height: 100%;
}

.archive-workspace.has-viewer {
  display: grid;
  grid-template-columns: minmax(280px, 320px) var(--archive-thumb-column-width, 218px) minmax(0, 1fr);
  gap: var(--mrr-space-3);
  height: 100%;
  min-height: 0;
}

.archive-workspace.has-viewer.is-list-mode {
  grid-template-columns: minmax(280px, 320px) minmax(160px, 200px) minmax(0, 1fr);
}

.archive-workspace.has-viewer.is-wall-layout {
  display: block;
}

.archive-wall-shell {
  position: relative;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
  gap: var(--mrr-space-2);
  width: 100%;
  min-width: 0;
  height: 100%;
  min-height: 0;
}

/* Keep the floating surface in layout flow: the image scroller ends above
 * it, regardless of wrapping, selection counts or the current permissions. */
.archive-wall-toolbar {
  z-index: 20;
  box-sizing: border-box;
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
  width: min(100%, 1280px);
  min-width: 0;
  min-height: 56px;
  padding: var(--mrr-space-2) var(--mrr-space-3);
  margin-inline: auto;
  background: var(--surface);
  border: 1px solid var(--divider);
  border-radius: var(--mrr-radius-xl);
  box-shadow: var(--mrr-shadow-md);
}

.archive-wall-summary {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
}

.archive-wall-summary strong {
  color: var(--text-primary);
}

.archive-wall-summary span + span::before {
  margin-right: var(--mrr-space-2);
  color: var(--divider);
  content: "·";
}

.archive-wall-toolbar-controls,
.archive-wall-toolbar-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: 100%;
}

.archive-wall-toolbar-controls {
  flex: 1 1 auto;
  justify-content: flex-end;
}

.archive-wall-toolbar-actions {
  flex: 0 1 auto;
}

.archive-wall-type-select {
  flex: 0 1 168px;
  min-width: 0;
}

.archive-wall-selected-count {
  flex: none;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  white-space: nowrap;
}

.archive-wall-toolbar :deep(.el-button),
.archive-wall-toolbar :deep(.el-select__wrapper) {
  box-sizing: border-box;
  height: var(--mrr-control-height-compact);
  min-height: var(--mrr-control-height-compact);
  margin: 0;
}

.archive-wall-toolbar :deep(.el-button) {
  max-width: 100%;
  padding-inline: var(--mrr-space-2);
}

.archive-sidebar {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.has-viewer .archive-sidebar {
  overflow: hidden auto;
}

.archive-bottom-actions {
  display: grid;
  flex: none;
  gap: var(--mrr-space-2);
  padding-top: var(--mrr-space-3);
  margin-top: auto;
}

/* flex 而非固定列：外部 / 兼容模式下按钮数量不同，余下按钮平分宽度。 */
.archive-selection-actions {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.archive-selection-actions :deep(.el-button) {
  flex: 1 1 0;
  padding-inline: var(--mrr-space-2);
}

.archive-selection-actions :deep(.el-button > span) {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.archive-selection-count {
  flex: none;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  white-space: nowrap;
}

.archive-selection-count b {
  font-family: var(--mrr-font-mono);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  color: var(--mrr-foreground);
}

.archive-selection-count.is-empty b {
  color: var(--mrr-muted-foreground);
}

.archive-download-all {
  width: 100%;
}

.archive-bottom-actions :deep(.el-button) {
  min-width: 0;
  margin: 0;
}

:global(body.archive-immersive .toolbar-container) {
  display: none !important;
}

:global(body.archive-immersive .layout .wrapper .main-container) {
  height: 100%;
  min-height: 0;
}

:global(body.archive-immersive .layout .wrapper .main-container .main) {
  flex: 1 1 0;
  height: auto;
  min-height: 0;
  padding: 0 !important;
  margin-top: var(--g-tabbar-actual-height) !important;
  overflow: hidden;
}

.archive-workspace.is-empty {
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 24px;
  overflow-y: auto;
}

.is-empty .archive-sidebar {
  box-sizing: border-box;
  gap: var(--mrr-space-5);
  width: min(100%, 560px);
  padding: var(--mrr-space-6);
  margin-block: auto;
  background: var(--surface);
  border: 1px solid var(--divider);
  border-radius: var(--mrr-radius-2xl);
  box-shadow: var(--mrr-shadow-sm);
}

.is-empty .search-card {
  padding: 0;
  background: transparent;
  border: 0;
}

/* 只覆盖居中查询卡：标签/输入框对齐，阅读侧栏与首页嵌入版不受影响。 */
.is-empty .archive-sidebar :deep(.archive-header) {
  padding: 0;
}

.is-empty .archive-sidebar :deep(.archive-heading) {
  padding: 0;
}

.is-empty .archive-sidebar :deep(.archive-title) {
  flex: 0 1 auto;
  min-width: 0;
}

.is-empty .archive-sidebar :deep(.search-fields) {
  gap: var(--mrr-space-4);
}

.is-empty .archive-sidebar :deep(.record-search-fields),
.is-empty .archive-sidebar :deep(.id-card-search-fields) {
  gap: var(--mrr-space-3);
}

.is-empty .archive-sidebar :deep(.search-field) {
  gap: var(--mrr-space-1);
}

.is-empty .archive-sidebar :deep(.archive-identifier-input .el-input__wrapper) {
  padding-inline-start: var(--mrr-space-3);
}

.is-empty .archive-sidebar :deep(.archive-identifier-input .el-input__inner::placeholder) {
  letter-spacing: normal;
}

.is-empty .archive-sidebar :deep(.id-card-search-fields > .el-button) {
  min-width: 96px;
  padding-inline: var(--mrr-space-3);
}

.is-empty .empty-state {
  min-height: 120px;
}

/* 最近查询是次级信息；一条分隔线配轻底空态，不增加嵌套边框。 */
.archive-empty-recent {
  gap: var(--mrr-space-2);
  padding-top: var(--mrr-space-4);
  border-top: 1px solid var(--divider);
}

.archive-empty-recent :deep(.recent-lookups__head) {
  align-items: center;
}

.archive-empty-recent :deep(.recent-lookups__list) {
  max-height: 320px;
  overflow-y: auto;
}

.archive-history-link {
  color: var(--el-color-primary);
}

.archive-history-empty {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  padding: var(--mrr-space-3);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-lg);
}

.archive-history-empty__icon {
  flex: none;
  font-size: var(--mrr-font-size-title-compact);
  color: var(--mrr-muted-foreground);
}

.archive-history-empty__copy {
  display: grid;
  gap: var(--mrr-space-1);
  min-width: 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
}

.archive-history-empty__copy strong {
  font-size: var(--mrr-font-size-sm);
  font-weight: 500;
  color: var(--mrr-foreground);
}

@media (max-width: 520px) {
  .is-empty .archive-sidebar {
    padding: var(--mrr-space-4);
  }

  .is-empty .archive-sidebar :deep(.id-card-search-fields) {
    grid-template-columns: minmax(0, 1fr);
  }

  .is-empty .archive-sidebar :deep(.id-card-search-fields > .el-button) {
    width: 100%;
    min-width: 0;
  }
}

.viewer-layout {
  position: relative;
  display: flex;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

/* Open reading workspace: two column dividers instead of framed panels.
 * The separator is decorative and does not consume layout or hit targets. */
.viewer-layout::before,
.viewer-layout::after {
  position: absolute;
  inset-block: 0;
  z-index: 2;
  width: 1px;
  pointer-events: none;
  content: "";
  background: var(--divider);
}

.viewer-layout::before {
  inset-inline-start: 0;
}

.viewer-layout::after {
  inset-inline-end: 0;
}

@media (max-width: 1100px) {
  .viewer-layout::before {
    display: none;
  }
}

@media (max-width: 760px) {
  .viewer-layout::after {
    display: none;
  }
}

.empty-state {
  display: grid;
  place-items: center;
  min-height: 240px;
}

@media (max-width: 1100px) {
  .archive-more-settings-float {
    top: calc(var(--g-header-actual-height) + var(--g-tabbar-actual-height) + 12px);
    right: 12px;
  }

  .archive-workspace.has-viewer,
  .archive-workspace.has-viewer.is-list-mode {
    grid-template-columns: 1fr;
    height: auto;
    min-height: initial;
  }

  .archive-workspace.has-viewer.is-wall-layout {
    height: 100%;
  }

  .archive-workspace.is-empty {
    padding: 16px;
  }

  .has-viewer .archive-sidebar {
    overflow: visible;
  }

  .archive-workspace.has-viewer .preview-panel {
    height: min(68vh, 640px);
    min-height: 420px;
  }

  .archive-workspace.has-viewer.is-viewer-empty .preview-panel {
    height: 320px;
    min-height: 0;
  }

  .archive-wall-shell {
    grid-template-rows: minmax(240px, 60vh) auto;
    height: auto;
  }

  .archive-wall-toolbar {
    align-items: stretch;
  }

  .archive-wall-toolbar-controls {
    justify-content: flex-start;
  }
}

@media (min-width: 761px) and (max-width: 1100px) {
  .archive-workspace.has-viewer:not(.is-wall-layout),
  .archive-workspace.has-viewer.is-list-mode:not(.is-wall-layout) {
    grid-template-columns: minmax(160px, min(28%, var(--archive-thumb-column-width, 218px))) minmax(0, 1fr);
  }

  .archive-workspace.has-viewer.is-list-mode:not(.is-wall-layout) {
    grid-template-columns: minmax(160px, 200px) minmax(0, 1fr);
  }

  .archive-workspace.has-viewer .archive-sidebar {
    display: grid;
    grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
    grid-column: 1 / -1;
    align-items: start;
  }

  .archive-workspace.has-viewer .archive-sidebar > :deep(*) {
    grid-column: 1 / -1;
  }

  .archive-workspace.has-viewer .archive-sidebar > :deep(.patient-card) {
    grid-column: 1;
    align-self: stretch;
  }

  .archive-workspace.has-viewer .archive-sidebar > :deep(.type-bar) {
    grid-column: 2;
  }

  .archive-workspace.has-viewer .archive-sidebar > :deep(.type-bar .type-tabs:not(.type-tabs--single-column)) {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .archive-bottom-actions {
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
    margin-top: 0;
  }

  .archive-workspace.has-viewer .viewer-layout {
    height: min(68vh, 640px);
    min-height: 420px;
  }

  .archive-workspace.has-viewer.is-viewer-empty .viewer-layout {
    height: 340px;
    min-height: 0;
  }

  .archive-workspace.has-viewer.is-viewer-empty .preview-panel {
    height: 340px;
  }

  .archive-workspace.has-viewer .viewer-layout :deep(.thumb-panel) {
    max-height: none;
  }
}

@media (max-width: 720px) {
  .archive-wall-toolbar-actions {
    flex-basis: 100%;
  }

  .archive-wall-type-select {
    flex-basis: 148px;
  }
}

/*
 * 底部工具条底色为不透明表面（毛玻璃已在生产 UI 下线），86 与现代浏览器表现一致，
 * 无需额外回退。
 */
</style>
