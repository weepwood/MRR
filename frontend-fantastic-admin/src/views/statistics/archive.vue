<script setup lang="ts">
import type { ArchiveLocalPreferences, ArchiveTypeDisplayMode } from './archive/composables/useArchiveLocalPreferences'
import type { SelectionIntent } from './archive/composables/useSelection'
import type { ArchiveEmptyKind } from './archive/constants'
import type { GalleryImage, ViewMode } from './archive/types'
import type { PrintPlan } from './archive/utils/print-document'
import type { ReadingSettingsTab } from './archive/utils/reader-settings'
import type { ViewportNavigation } from './archive/utils/reader-viewport'
import type { IdCardArchiveCase } from '@/api/modules/search'
import type { ArchiveSearchHistoryItem } from '@/features/archive/lookup/useArchiveSearchHistory'
import type { ArchivePreviewMode, EffectiveSystemSettings } from '@/utils/system-settings'
import { ElMessage } from 'element-plus'
import { FileText as Document, Download, Printer, Settings } from 'lucide-vue-next'
import { computed, nextTick, onMounted, onUnmounted, provide, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getSelectedImagesPdfExportPlan } from '@/api/modules/archive-export'
import { logoutExternalArchive } from '@/api/modules/external-archive'
import AppEmpty from '@/components/AppEmpty/index.vue'
import ArchiveRecentLookups from '@/features/archive/lookup/ArchiveRecentLookups.vue'
import ArchiveSearchBar from '@/features/archive/lookup/ArchiveSearchBar.vue'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import { canSelectArchiveCase, chooseArchiveCase } from '@/utils/archive-case-selection'
import { ARCHIVE_LAYOUT_PDF_MAX_IMAGES, ARCHIVE_PRINT_MAX_IMAGES, requireArchiveExportBlob, requireArchiveExportSize } from '@/utils/archive-export-budget'
import { formatArchiveWatermarkTime, resolveArchiveWatermarkUserId } from '@/utils/archive-watermark'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { describeIdCardInput, ID_CARD_PATTERN, normalizeIdCardInput } from '@/utils/identifier-input'
import { getArchiveLookupValidationMessage, requiresSjhForBah } from '@/utils/medical-record-code'
import { notify } from '@/utils/notification'
import { hasPermission } from '@/utils/session'
import {
  createDefaultSystemSettings,
  loadEffectiveSystemSettings,
  SYSTEM_SETTINGS_UPDATED_EVENT,
} from '@/utils/system-settings'
import ArchiveCaseList from './archive/components/ArchiveCaseList.vue'
import ArchiveHeader from './archive/components/ArchiveHeader.vue'
import ArchiveLookupNotice from './archive/components/ArchiveLookupNotice.vue'
import ArchiveMoreSettings from './archive/components/ArchiveMoreSettings.vue'
import ArchiveQueryFailure from './archive/components/ArchiveQueryFailure.vue'
import ArchiveSelectionReview from './archive/components/ArchiveSelectionReview.vue'
import ArchiveWall from './archive/components/ArchiveWall.vue'
import PatientCard from './archive/components/PatientCard.vue'
import PreviewPanel from './archive/components/PreviewPanel.vue'
import PrintStudio from './archive/components/print/PrintStudio.vue'
import ThumbStrip from './archive/components/ThumbStrip.vue'
import TypeFilterBar from './archive/components/TypeFilterBar.vue'
import { useArchiveAccessScope } from './archive/composables/useArchiveAccessScope'
import { useArchiveImages } from './archive/composables/useArchiveImages'
import {
  clearArchiveLocalPreferences,
  readArchiveLocalPreferences,
  resolveArchiveDisplayPreferences,
  writeArchiveLocalPreferences,
} from './archive/composables/useArchiveLocalPreferences'
import { useArchiveLookupState } from './archive/composables/useArchiveLookupState'
import { useArchivePrint } from './archive/composables/useArchivePrint'
import { useArchiveSelectedZip } from './archive/composables/useArchiveSelectedZip'
import { useArchiveSelectionStorage } from './archive/composables/useArchiveSelectionStorage'
import { useSelection } from './archive/composables/useSelection'
import { buildTypeStats, TYPE_OPTION_MAP } from './archive/constants'
import { archiveDownloadLabel, isJobRunning, pdfCompactLabel, pdfExportLabel, resolveExportButtonType } from './archive/utils/export-presentation'
import { archivePrintFilename } from './archive/utils/print-filename'
import { createPrintLayoutPdf, supportsDirectPdf } from './archive/utils/print-output'
import { archiveScrollbarModeKey } from './archive/utils/reader-scrollbar'
import { openReadingSettings, readingSettingsOpen } from './archive/utils/reader-settings'
import { viewportNavigationKey } from './archive/utils/reader-viewport'
import './archive/reader-scrollbar.css'

defineOptions({ name: 'StatisticsArchivePage' })

const recentLookupLimit = 10

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const { auth } = useAuth()

const lookup = useArchiveImages({ sessionEpoch: () => userStore.sessionEpoch })
const {
  images,
  patientList,
  archiveCases,
  loading,
  patientLoading,
  patientReadState,
  idCardLoading,
  downloading,
  savingType,
  errorMsg,
  requestId,
  lookupReason,
  submittedImageQuery,
  loadedImageQuery,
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
} = lookup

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
const viewportNavigation = ref<ViewportNavigation | null>(null)
provide(viewportNavigationKey, viewportNavigation)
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
  printPreparation,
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
provide(archiveScrollbarModeKey, computed(() => archiveDisplaySettings.value.archiveScrollbarMode))
const typeStats = computed(() => buildTypeStats(images.value, archiveDisplaySettings.value.archiveShowTypeCode))
const isWallLayout = computed(() => archiveDisplaySettings.value.archiveLayoutMode === 'wall' && images.value.length > 0)
const archiveWorkspaceStyle = computed(() => ({
  '--archive-thumb-column-width': `${archiveDisplaySettings.value.archiveThumbnailSize + 18}px`,
}))
const archivePath = computed(() => route.name === 'archiveEmbedded' ? '/archive/embed' : '/archive')
const showBackToStatisticsDetail = computed(() => route.query.from === 'statistics-detail')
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

const { isExternalTicketMode, showSelectionStatus } = useArchiveAccessScope(() => ({
  epoch: userStore.sessionEpoch,
  verified: userStore.isSessionVerified,
  search: hasPermission('search:read'),
  read: hasPermission('record:read'),
  zip: auth('record:download'),
  pdf: auth('record:pdf:export'),
}), {
  zip() { dismissDownloadJob(); dismissSelectedZip() },
  pdf: dismissPdfJob,
  clear() {
    clearArchiveState()
    clearIdCardSearch()
    searchBah.value = ''
    searchSjh.value = ''
    searchIdCard.value = ''
  },
})

const { resultBah, resultSjh, draftChanged, restoreLoaded, pendingResult, canSelect, searchPending, outputBlocked }
  = useArchiveLookupState(lookup, currentImage, () => ({
    internal: showSelectionStatus.value,
    external: isExternalTicketMode.value,
    id: sanitizeParam(route.query.id),
    bah: sanitizeParam(route.query.bah),
  }))

function exitExternalArchive() {
  if (!isExternalTicketMode.value) { return }
  void logoutExternalArchive()
  void router.replace({ name: 'externalArchive', query: { exit: '1' } })
}

// Distinguish an empty successful response from transport/validation failures.
const viewerEmptyKind = computed<ArchiveEmptyKind>(() => {
  if (pendingResult.value) { return 'loading' }
  if (images.value.length) { return 'filtered' }
  if (lookupReason.value === 'NO_MATCHING_IMAGES') { return 'empty' }
  return errorMsg.value ? 'error' : 'idle'
})

const downloadButtonLoading = computed(() =>
  downloading.value || downloadJobDownloading.value || downloadJobCancelling.value,
)
const pdfButtonLoading = computed(() =>
  exportingPdf.value || pdfJobDownloading.value || pdfJobCancelling.value,
)
const downloadButtonType = computed(() => resolveExportButtonType(downloadJob.value, ''))
const pdfButtonType = computed(() => resolveExportButtonType(pdfJob.value, ''))
const downloadButtonLabel = computed(() => archiveDownloadLabel(downloadJob.value))
const pdfButtonLabel = computed(() => pdfExportLabel(pdfJob.value, selectedCount.value))
const pdfShortLabel = computed(() => pdfCompactLabel(pdfJob.value))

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
    if (outputBlocked.value && !isJobRunning(job)) { return }
    if (job?.status === 'SUCCESS') {
      await downloadSelectedZip()
    }
    else if (job && isJobRunning(job)) {
      if (await confirmCancel('选中 ZIP')) {
        await cancelSelectedZip(job.id)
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

const { selectionStorageKey, forgetSelection } = useArchiveSelectionStorage(
  images,
  loadedImageQuery,
  selectedIds,
  keyOf,
  () => archiveSettings.archiveRememberSelection,
)

function sanitizeParam(val: unknown): string {
  const value = Array.isArray(val) ? val[0] : val
  const text = String(value ?? '').trim()
  return text.startsWith(':') ? '' : text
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

  const selectedCase = chooseArchiveCase(archiveCases.value, bah, sjh, isExternalTicketMode.value)
  if (!selectedCase) {
    clearArchiveState('当前住院记录未能唯一定位，请核实编号或选择可用记录')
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
  const firstCase = chooseArchiveCase(result?.cases || [])
  if (!result?.token || !result.cases?.length) {
    clearArchiveState(errorMsg.value || '未查询到该患者的影像病案')
    return
  }

  // 只把返回的查询令牌交给路由，不让上一次身份证明文抢占下一次编号查询。
  if (normalizeIdCardInput(searchIdCard.value) === idCard) { searchIdCard.value = '' }
  const bah = sanitizeParam(firstCase?.bah)
  const sjh = sanitizeParam(firstCase?.sjh)
  await router.push({
    path: archivePath.value,
    query: {
      id: result.token,
      ...(bah ? { bah } : {}),
      ...(sjh ? { sjh } : {}),
    },
  })
}

async function handleSearch() {
  if (!showSelectionStatus.value || searchPending.value) { return }
  // 同号回车保留阅读位置与选择。仅在确实有结果时复用，失败和空结果都可以重查。
  if (loadedImageQuery.value && !draftChanged.value) { return }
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
  forgetSelection()
  selectedIds.value = new Set()
  await syncSearchFromRoute(true)
}

async function selectArchiveCase(archiveCase: IdCardArchiveCase) {
  if (!canSelectArchiveCase(archiveCase, isExternalTicketMode.value)
    || chooseArchiveCase(archiveCases.value, sanitizeParam(archiveCase.bah), sanitizeParam(archiveCase.sjh), isExternalTicketMode.value) !== archiveCase) { return }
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
  if (!canSelect.value) { return }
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
  if (canSelect.value) {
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
  if (!canSelect.value) {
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

const selectionReviewOpen = ref(false)
const selectionNotice = computed(() => {
  const otherCount = selectedType.value === 'all' ? 0 : selectedItems.value.filter(image => Number(image.btype) !== selectedType.value).length
  return [
    otherCount ? `另含其他分类 ${otherCount} 张` : '',
    selectedCount.value > ARCHIVE_PRINT_MAX_IMAGES ? `每次最多打印 ${ARCHIVE_PRINT_MAX_IMAGES} 张` : '',
  ].filter(Boolean).join(' · ')
})

function locateSelected(image: GalleryImage) {
  if (!canSelect.value || !isSelected(image)) { return }
  const position = images.value.indexOf(image)
  if (position < 0) { return }
  const visibleIndex = filteredImages.value.indexOf(image)
  if (visibleIndex < 0) { selectedType.value = 'all' }
  selectImage(visibleIndex < 0 ? position : visibleIndex)
}

function imagesOfType(type: number) {
  return images.value.filter(image => Number(image.btype) === type)
}

// 复用全案分类总数。选中数按影像行而非去重后的选择键计算，与逐行勾选一致。
const selectionByType = computed(() => {
  const groups = new Map(typeStats.value.map(({ value, count }) => [value, { count, selected: 0 }]))
  for (const image of selectedItems.value) {
    const group = groups.get(Number(image.btype))
    if (group) { group.selected++ }
  }
  return groups
})

function isTypeSelected(type: number) {
  const group = selectionByType.value.get(type)
  return !!group && group.count > 0 && group.selected === group.count
}

function isTypeIndeterminate(type: number) {
  const group = selectionByType.value.get(type)
  return !!group && group.selected > 0 && group.selected < group.count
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
    && getImageLookupVersion() === printLookup && !outputBlocked.value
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
  if (outputBlocked.value || !canSelect.value || !userStore.isSessionVerified || !auth('record:read') || printing.value) { return }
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
      || authorization.clientPdfMaxImages < 1 || ids.length > Math.min(ARCHIVE_LAYOUT_PDF_MAX_IMAGES, authorization.clientPdfMaxImages)) {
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
  if (outputBlocked.value && !isJobRunning(current)) { return }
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
      await cancelDownloadJob(current.id)
    }
    return
  }
  dismissDownloadJob()
  await nextTick()
  if (!outputBlocked.value) { await handleDownload() }
}

async function handleExportPdfAction() {
  const current = pdfJob.value
  if (outputBlocked.value && !isJobRunning(current)) { return }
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
      await cancelPdfJob(current.id)
    }
    return
  }
  dismissPdfJob()
  await nextTick()
  if (!outputBlocked.value) { await exportSelectedPdf(selectedItems.value) }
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
  if (selectionReviewOpen.value || printOpen.value || readingSettingsOpen.value) { return }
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
    if (canSelect.value && !e.repeat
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
    if (canSelect.value && !e.repeat) {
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

watch([selectionStorageKey, showSelectionStatus, () => userStore.sessionEpoch, () => userStore.isSessionVerified], () => { selectionReviewOpen.value = false; clearUndo(); dismissSelectionMessage() }, { flush: 'sync' })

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
  <div class="archive-page" :role="route.name === 'archiveEmbedded' ? undefined : 'main'" :class="`scrollbars-${archiveDisplaySettings.archiveScrollbarMode}`">
    <!-- 页面没有可见标题栏，这里提供主标题供读屏与路由定位；独立页与嵌入页共用。 -->
    <h1 class="sr-only">
      {{ isExternalTicketMode ? '外部影像档案袋' : '影像档案袋' }}
    </h1>
    <ArchiveSelectionReview
      v-if="canSelect"
      v-model="selectionReviewOpen"
      :images="images"
      :is-selected="isSelected"
      :selected-type="selectedType"
      :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
      @jump="locateSelected"
      @remove="toggleImageSelection($event, 'deselect')"
    />
    <PrintStudio v-if="printOpen" v-model="printOpen" v-model:preparation="printPreparation" :images="printSnapshot" :filename="printFilename" :security-mark="printSecurityMark" :security-opacity="archiveSettings.archiveWatermarkOpacity" :printing="printing || studioExporting" :can-export-pdf="auth('record:pdf:export')" @pdf="confirmStudioPdf" @print="confirmPrint" @close="closePrint" />
    <ArchiveMoreSettings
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
          :selection-enabled="canSelect"
          :saving-type="savingType || pendingResult"
          @select="selectImage"
          @card-click="handleCardClick"
          @toggle="toggleImageSelection"
          @save-type="handleSaveType"
        />

        <div class="archive-wall-toolbar" aria-label="全景平铺操作工具条">
          <div class="archive-wall-summary">
            <strong>病案号 {{ resultBah || '-' }}</strong>
            <span v-if="resultSjh">上架号 {{ resultSjh }}</span>
            <span>{{ filteredImages.length }} 张影像</span>
          </div>

          <div class="archive-wall-toolbar-controls">
            <ArchiveLookupNotice v-if="showSelectionStatus" :pending="pendingResult" :changed="draftChanged" @restore="restoreLoaded" />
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
              <el-button size="small" :disabled="!canSelect" :type="filteredImagesSelected ? 'primary' : undefined" plain @click="toggleFilteredSelection">
                {{ filteredImagesSelected ? '取消当前全选' : '全选当前类型' }}
              </el-button>
              <span v-if="selectionNotice" class="archive-selection-notice" role="status">{{ selectionNotice }}</span>
              <button type="button" class="archive-wall-selected-count" aria-live="polite" :disabled="!selectedCount || !canSelect" :aria-label="`查看已选 ${selectedCount} 张影像`" @click="selectionReviewOpen = true">
                已选 {{ selectedCount }} 张
              </button>
            </template>

            <el-button v-if="isExternalTicketMode" size="small" @click="exitExternalArchive">
              退出调阅
            </el-button>
            <div v-else class="archive-wall-toolbar-actions">
              <el-button
                size="small"
                :type="downloadButtonType || undefined"
                :icon="Download"
                :loading="downloadButtonLoading"
                :disabled="outputBlocked && !isJobRunning(downloadJob)"
                @click="handleDownloadAction"
              >
                {{ downloadButtonLabel }}
              </el-button>
              <el-button
                v-if="showSelectionStatus"
                size="small"
                :icon="Download"
                :disabled="!selectedCount || (outputBlocked && !isJobRunning(selectedZipJob))"
                :loading="selectedZipCreating || selectedZipCancelling || selectedZipDownloading"
                @click="handleSelectedZipAction"
              >
                {{ selectedZipLabel }}
              </el-button>
              <el-button size="small" :icon="Printer" :loading="printing" :disabled="!selectedCount || outputBlocked" @click="handlePrint">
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
                :disabled="(!pdfJob && !selectedCount) || (outputBlocked && !isJobRunning(pdfJob))"
                @click="handleExportPdfAction"
              >
                {{ pdfButtonLabel }}
              </el-button>
            </div>
            <el-button class="archive-wall-settings-trigger" text size="small" :icon="Settings" aria-label="更多显示设置" title="病案阅读设置" @click="openReadingSettings()" />
          </div>
        </div>
      </section>

      <template v-else>
        <section class="archive-sidebar archive-scroll-region">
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
            @logout="exitExternalArchive"
            @back="goBack"
            @refresh="handleRefresh"
            @search="handleSearch"
          />

          <ArchiveSearchBar
            v-model:search-id-card="searchIdCard"
            v-model:search-bah="searchBah"
            v-model:search-sjh="searchSjh"
            :loading="searchPending"
            :labelled="!showViewer"
            @search="handleSearch"
          />

          <ArchiveCaseList
            :cases="archiveCases"
            :active-bah="loadedImageQuery?.bah"
            :active-sjh="loadedImageQuery?.sjh"
            :masked-id-card="maskedIdCard"
            :external="isExternalTicketMode"
            :department-colors-enabled="archiveDisplaySettings.archiveDepartmentColorsEnabled"
            :loading="idCardLoading"
            @select="selectArchiveCase"
          />

          <PatientCard :patient="patient" :sjh="resultSjh" :loading="patientLoading" :read-state="images.length && !isExternalTicketMode ? patientReadState : undefined" />

          <ArchiveQueryFailure
            v-if="errorMsg && !isExternalTicketMode"
            :message="errorMsg"
            :reason="lookupReason"
            :request-id="requestId"
            :query="submittedImageQuery"
            @retry="handleRefresh"
          />
          <el-alert
            v-else-if="errorMsg && (!showViewer || viewerEmptyKind !== 'empty')"
            :title="errorMsg" :type="viewerEmptyKind === 'empty' ? 'info' : 'error'" show-icon
          />

          <template v-if="images.length > 0">
            <TypeFilterBar
              v-model:selected-type="selectedType"
              v-model:display-mode="typeDisplayMode"
              :type-stats="typeStats"
              :total-count="images.length"
              :selection-disabled="!canSelect"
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
            <ArchiveLookupNotice v-if="showSelectionStatus" :pending="pendingResult" :changed="draftChanged" @restore="restoreLoaded" />
            <span v-if="selectionNotice" class="archive-selection-notice" role="status">{{ selectionNotice }}</span>
            <div class="archive-selection-actions" role="group" :aria-label="`对已选 ${selectedCount} 张影像的操作`">
              <button v-if="showSelectionStatus" type="button" class="archive-selection-count" aria-live="polite" :class="{ 'is-empty': !selectedCount }" :disabled="!selectedCount || !canSelect" :aria-label="`查看已选 ${selectedCount} 张影像`" @click="selectionReviewOpen = true">
                已选 <b>{{ selectedCount }}</b> 张
              </button>
              <el-button
                v-if="showSelectionStatus"
                :icon="Download"
                :disabled="!selectedCount || (outputBlocked && !isJobRunning(selectedZipJob))"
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
                :disabled="!selectedCount || outputBlocked"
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
                :disabled="(!pdfJob && !selectedCount) || (outputBlocked && !isJobRunning(pdfJob))"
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
              :disabled="outputBlocked && !isJobRunning(downloadJob)"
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
            :selection-disabled="!canSelect"
            :thumbnail-size="archiveDisplaySettings.archiveThumbnailSize"
            :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
            :preload-count="archiveSettings.archivePreloadCount"
            @select="selectImage"
            @card-click="handleCardClick"
            @seek-viewport="(src, x, y) => previewPanelRef?.seekViewport(src, x, y)"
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
          :show-selection-status="canSelect"
          :saving-type="savingType || pendingResult"
          :loading="pendingResult && !images.length"
          :fit-mode="archiveDisplaySettings.archiveFitMode"
          :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
          :preview-scale="archiveDisplaySettings.archivePreviewScale"
          :empty-kind="viewerEmptyKind"
          @toggle="toggleCurrent"
          @save-type="handleSaveType"
          @navigate="navigate"
          @select="selectImage"
          @viewport="viewportNavigation = $event"
        />
      </template>
    </div>
  </div>
</template>

<style scoped>
.archive-page {
  position: relative;
  box-sizing: border-box;
  height: 100%;
  min-height: 0;
  padding: 8px;
  background: var(--surface-muted);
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

.archive-wall-settings-trigger {
  flex: none;
  width: var(--mrr-control-height-compact);
  padding: 0;
}

.archive-wall-type-select {
  flex: 0 1 168px;
  min-width: 0;
}

.archive-selection-notice {
  grid-column: 1 / -1;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-primary);
}

.archive-selection-count,
.archive-wall-selected-count {
  flex: none;
  padding: var(--mrr-space-1) 0;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  white-space: nowrap;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-sm);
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

.archive-selection-count:enabled,
.archive-wall-selected-count:enabled {
  color: var(--el-color-primary);
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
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
  left: 0;
}

.viewer-layout::after {
  right: 0;
}

@media (min-width: 1101px) {
  .has-viewer .archive-sidebar {
    gap: var(--mrr-space-2);
  }

  .has-viewer .archive-sidebar > :deep(.type-bar) {
    flex: 0 1 auto;
    min-height: 116px;
    overflow-y: auto;
  }

  .archive-bottom-actions {
    padding-top: var(--mrr-space-1);
  }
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
