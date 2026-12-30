<script setup lang="ts">
import type { ArchiveLocalPreferences, ArchiveTypeDisplayMode } from './archive/composables/useArchiveLocalPreferences'
import type { SelectionIntent } from './archive/composables/useSelection'
import type { ArchiveEmptyKind } from './archive/constants'
import type { GalleryImage, ViewMode } from './archive/types'
import type { InitialPrintLayout, PrintPlan } from './archive/utils/print-document'
import type { ReadingSettingsTab } from './archive/utils/reader-settings'
import type { ViewportNavigation } from './archive/utils/reader-viewport'
import type { IdCardArchiveCase } from '@/api/modules/search'
import type { ArchiveSearchHistoryItem } from '@/features/archive/lookup/useArchiveSearchHistory'
import type { ArchivePreviewMode, EffectiveSystemSettings, SettingsSource } from '@/utils/system-settings'
import { useElementSize } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { ListFilter, Settings } from 'lucide-vue-next'
import { computed, nextTick, onMounted, onUnmounted, provide, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getSelectedImagesPdfExportPlan } from '@/api/modules/archive-export'
import { externalArchiveSession, logoutExternalArchive } from '@/api/modules/external-archive'
import { getArchiveSettings } from '@/api/modules/settings'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { getArchiveIdCardError } from '@/features/archive/lookup/archive-search-rules'
import ArchiveRecentLookups from '@/features/archive/lookup/ArchiveRecentLookups.vue'
import ArchiveSearchBar from '@/features/archive/lookup/ArchiveSearchBar.vue'
import { useUserStore } from '@/store/modules/user'
import { canSelectArchiveCase, chooseArchiveCase } from '@/utils/archive-case-selection'
import { ARCHIVE_LAYOUT_PDF_MAX_IMAGES, ARCHIVE_PRINT_MAX_IMAGES, requireArchiveExportBlob, requireArchiveExportSize } from '@/utils/archive-export-budget'
import { formatArchiveWatermarkTime, resolveArchiveWatermarkUserId } from '@/utils/archive-watermark'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { ID_CARD_PATTERN, normalizeIdCardInput } from '@/utils/identifier-input'
import { getArchiveLookupValidationMessage, requiresSjhForBah } from '@/utils/medical-record-code'
import { notify } from '@/utils/notification'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import {
  createDefaultSystemSettings,
  loadArchiveDefaults,
  SYSTEM_SETTINGS_UPDATED_EVENT,
} from '@/utils/system-settings'
import ArchiveCaseList from './archive/components/ArchiveCaseList.vue'
import ArchiveHeader from './archive/components/ArchiveHeader.vue'
import ArchiveHistoryNotice from './archive/components/ArchiveHistoryNotice.vue'
import ArchiveMoreSettings from './archive/components/ArchiveMoreSettings.vue'
import ArchiveNextLookup from './archive/components/ArchiveNextLookup.vue'
import ArchiveOutputActions from './archive/components/ArchiveOutputActions.vue'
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
import { useExternalReaderProtection } from './archive/composables/useExternalReaderProtection'
import { useSelection } from './archive/composables/useSelection'
import { buildTypeStats, getTypeLabel, LARGE_ARCHIVE_THRESHOLD, TYPE_OPTION_MAP } from './archive/constants'
import { isExportActive } from './archive/utils/export-presentation'
import { initialPrintLayout } from './archive/utils/print-document'
import { archivePrintFilename } from './archive/utils/print-filename'
import { createPrintLayoutPdf, supportsDirectPdf } from './archive/utils/print-output'
import { allowsExternalZip } from './archive/utils/reader-access'
import { archiveScrollbarModeKey } from './archive/utils/reader-scrollbar'
import { openReadingSettings, provideReaderBehavior, readingSettingsOpen } from './archive/utils/reader-settings'
import { viewportNavigationKey } from './archive/utils/reader-viewport'
import './archive/reader-scrollbar.css'

defineOptions({ name: 'StatisticsArchivePage' })

const recentLookupLimit = 10

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const { auth } = useAuth()

const lookup = useArchiveImages({
  sessionEpoch: () => userStore.sessionEpoch,
  sessionCurrent: () => userStore.isSessionVerified && userStore.sharedSessionIsCurrent(),
})
const {
  images,
  patientList,
  archiveCases,
  historyNotice,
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
  downloadPollIssue,
  retryDownloadStatus,
  downloadJobCancelling,
  downloadJobDownloading,
  loadImages,
  resetImageLookup,
  getImageLookupVersion,
  loadArchiveCasesByIdCard,
  loadArchiveCasesByToken,
  loadHistorySelection,
  clearIdCardSearch,
  handleDownload,
  cancelDownloadJob,
  downloadPreparedArchive,
  dismissDownloadJob,
  saveImageType,
} = lookup

const readingSource = ref<SettingsSource>()
const archiveSettings = reactive<EffectiveSystemSettings>(createDefaultSystemSettings())
const readerBehavior = provideReaderBehavior(archiveSettings)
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
// 首次渲染即采用已验证的本地偏好，避免等待远端设置期间先构建另一种目录。
const archiveLocalPreferences = ref<ArchiveLocalPreferences>(readArchiveLocalPreferences())
const recentExpanded = ref(!archiveLocalPreferences.value.archiveRecentCollapsed)
watch(() => archiveLocalPreferences.value.archiveRecentCollapsed, (collapsed) => { recentExpanded.value = !collapsed })
const viewMode = computed<ViewMode>(() => archiveLocalPreferences.value.archiveViewMode ?? archiveSettings.archiveDefaultView)
const previewMode = ref<ArchivePreviewMode>(archiveLocalPreferences.value.archivePreviewMode ?? archiveSettings.archivePreviewMode)
const typeDisplayMode = ref<ArchiveTypeDisplayMode>(archiveLocalPreferences.value.archiveTypeDisplayMode ?? 'double-column')
const searchBarRef = ref<InstanceType<typeof ArchiveSearchBar>>()
const nextLookupOpen = ref(false)
const archiveHeaderRef = ref<InstanceType<typeof ArchiveHeader> | null>(null)
const archivePage = ref<HTMLElement>()
const thumbStripRef = ref<InstanceType<typeof ThumbStrip> | null>(null)
const previewPanelRef = ref<InstanceType<typeof PreviewPanel> | null>(null)
const viewportNavigation = ref<ViewportNavigation | null>(null)
provide(viewportNavigationKey, viewportNavigation)
const archiveWallRef = ref<InstanceType<typeof ArchiveWall> | null>(null)
const wallToolbar = ref<HTMLElement>()
const { height: wallToolbarHeight } = useElementSize(wallToolbar, undefined, { box: 'border-box' })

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
  pdfPollIssue,
  retryPdfStatus,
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
const allImagesIndeterminate = computed(() => selectedItems.value.length > 0 && !allImagesSelected.value)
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
watch(wallToolbarHeight, (height, previous) => {
  if (height && !previous && selectedImageIndex.value > 0) { archiveWallRef.value?.revealCurrent() }
  else if (previous && height > previous) { archiveWallRef.value?.keepTargetVisible(height - previous) }
}, { flush: 'post' })
const archiveWorkspaceStyle = computed(() => ({
  '--archive-thumb-column-width': `${archiveDisplaySettings.value.archiveThumbnailSize + 18}px`,
}))
const archivePath = computed(() => route.name === 'archiveEmbedded' ? '/archive/embed' : '/archive')
const showBackToStatisticsDetail = computed(() => route.query.from === 'statistics-detail')
const {
  job: selectedZipJob,
  pollIssue: selectedZipIssue,
  retryStatus: retrySelectedZipStatus,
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

const visibleTypeStats = computed(() => showSelectionStatus.value
  ? typeStats.value
  : typeStats.value.filter(item => item.count > 0))
const showingHistory = computed(() => isExternalTicketMode.value
  ? externalArchiveSession.value?.history === true
  : showSelectionStatus.value && !idCardToken.value && archiveCases.value.length > 1)

const { resultBah, resultSjh, draftChanged, restoreLoaded, pendingResult, canSelect, searchPending, outputBlocked }
  = useArchiveLookupState(lookup, currentImage, () => ({
    internal: showSelectionStatus.value,
    external: isExternalTicketMode.value,
    id: sanitizeParam(route.query.id),
    bah: sanitizeParam(route.query.bah),
  }))

// 目录重验、清单重读期间立即移除旧影像与患者资料，只保留工作区的布局。
const switchingHistory = computed(() => showingHistory.value && !images.value.length && !errorMsg.value)
const isWallLayout = computed(() => archiveDisplaySettings.value.archiveLayoutMode === 'wall' && (images.value.length > 0 || switchingHistory.value))
const reader = computed(() => isWallLayout.value ? archiveWallRef.value : previewPanelRef.value)
const activeCaseBah = computed(() => switchingHistory.value ? sanitizeParam(route.query.bah) : resultBah.value || loadedImageQuery.value?.bah)
const activeCaseSjh = computed(() => switchingHistory.value ? sanitizeParam(route.query.sjh) : resultSjh.value || loadedImageQuery.value?.sjh)

const canLookupNext = computed(() => canSelect.value && userStore.isSessionVerified && auth('record:read') && auth('search:read'))
watch([isWallLayout, canLookupNext], () => { nextLookupOpen.value = false }, { flush: 'sync' })

useExternalReaderProtection(exitExternalArchive)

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

const { selectionStorageKey, forgetSelection } = useArchiveSelectionStorage(
  images,
  loadedImageQuery,
  selectedIds,
  keyOf,
  () => readingSource.value && showSelectionStatus.value ? archiveSettings.archiveRememberSelection : undefined,
)

function sanitizeParam(val: unknown): string {
  const value = Array.isArray(val) ? val[0] : val
  const text = String(value ?? '').trim()
  return text.startsWith(':') ? '' : text
}

function applyArchiveSettings(settings: EffectiveSystemSettings) {
  Object.assign(archiveSettings, settings)
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

function updateArchiveLocalPreferences(preferences: ArchiveLocalPreferences) {
  archiveLocalPreferences.value = { ...archiveLocalPreferences.value, ...preferences }
  writeArchiveLocalPreferences(archiveLocalPreferences.value)
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

function changeViewMode(mode: ViewMode) {
  updateArchiveLocalPreferences({ archiveViewMode: mode })
}

function resetArchiveLocalPreferences() {
  clearArchiveLocalPreferences()
  archiveLocalPreferences.value = {}
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

function resetArchiveCategory(tab: ReadingSettingsTab) {
  const keys: Partial<Record<ReadingSettingsTab, (keyof ArchiveLocalPreferences)[]>> = {
    display: ['archiveViewMode', 'archiveLayoutMode', 'archiveTypeDisplayMode', 'archiveThumbnailSize', 'archiveScrollbarMode', 'archiveDepartmentColorsEnabled', 'archiveWallCardWidth', 'archiveWallArrangement', 'archiveWallDensity', 'archiveWallShowMeta', 'archiveShowTypeCode'],
    image: ['archivePreviewMode', 'archiveFitMode', 'archivePreviewScale'],
    feedback: ['archiveNotifySelected', 'archiveNotifyDeselected'],
    workflow: ['archivePrintLayout', 'archiveSearchFocus', 'archiveRecentCollapsed', 'archiveCompactExport'],
  }
  const next = { ...archiveLocalPreferences.value }
  for (const key of keys[tab] ?? []) { delete next[key] }
  archiveLocalPreferences.value = next
  writeArchiveLocalPreferences(next)
  previewMode.value = archiveDisplaySettings.value.archivePreviewMode
  typeDisplayMode.value = archiveDisplaySettings.value.archiveTypeDisplayMode
}

const overriddenReadingFields = computed(() => {
  const local = archiveLocalPreferences.value
  return [
    local.archiveViewMode && '影像列表',
    local.archiveThumbnailSize && '缩略图宽度',
    local.archivePreviewMode && '预览模式',
    local.archiveFitMode && '小图缩放',
    local.archiveLayoutMode && '阅片布局',
    readerBehavior.longOverride.value !== undefined && '全屏长图',
    readerBehavior.hideOverride.value !== undefined && '工具栏自动隐藏',
  ].filter(Boolean).join('、')
})

function followReadingDefaults() {
  const next = { ...archiveLocalPreferences.value }
  delete next.archiveViewMode
  delete next.archiveThumbnailSize
  delete next.archivePreviewMode
  delete next.archiveFitMode
  delete next.archiveLayoutMode
  readerBehavior.follow('autoHide')
  readerBehavior.follow('autoLong')
  archiveLocalPreferences.value = next
  writeArchiveLocalPreferences(next)
  previewMode.value = archiveSettings.archivePreviewMode
}

async function loadArchiveSettings() {
  if (!showSelectionStatus.value) {
    readingSource.value = 'default'
    applyArchiveSettings(createDefaultSystemSettings())
    return
  }
  const epoch = userStore.sessionEpoch
  const { settings, source } = await loadArchiveDefaults(hasPermission('system:read'))
  if (!showSelectionStatus.value || epoch !== userStore.sessionEpoch) { return }
  readingSource.value = source
  applyArchiveSettings(settings)
}

function handleRuntimeSettingsUpdated(event: Event) {
  if (!showSelectionStatus.value) { return }
  const settings = (event as CustomEvent<EffectiveSystemSettings>).detail
  if (settings) {
    readingSource.value = 'server'
    applyArchiveSettings(settings)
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

  if (route.query.historyFrom !== undefined && showSelectionStatus.value) {
    await loadHistorySelection(sanitizeParam(route.query.historyFrom), bah, sjh, forceRefresh)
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
  return JSON.stringify([route.path, route.query.bah, route.query.sjh, route.query.id, route.query.historyFrom])
}

function applyPositionFromRoute() {
  if (readyPositionKey.value !== positionRouteKey() || loading.value || idCardLoading.value || !images.value.length) {
    return
  }
  restoreImagePosition()
}

function restoreImagePosition() {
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
  const message = getArchiveIdCardError(idCard)
  if (message) {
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
  if (bah === sanitizeParam(route.query.bah) && sjh === sanitizeParam(route.query.sjh) && !route.query.id && route.query.historyFrom === undefined) {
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
  await syncSearchFromRoute(true)
}

async function selectArchiveCase(archiveCase: IdCardArchiveCase) {
  if (!canSelectArchiveCase(archiveCase, isExternalTicketMode.value)
    || chooseArchiveCase(archiveCases.value, sanitizeParam(archiveCase.bah), sanitizeParam(archiveCase.sjh), isExternalTicketMode.value) !== archiveCase) { return }
  const token = idCardToken.value || sanitizeParam(route.query.id)
  const historyFrom = !token && showSelectionStatus.value && archiveCases.value[0]?.sjh
  if (!token && !historyFrom) { return }
  const bah = sanitizeParam(archiveCase.bah)
  const sjh = sanitizeParam(archiveCase.sjh)
  // 已接受同一住院时不切换、不清空选择。仅按规范化的完整编号对比较。
  if (showingHistory.value && !pendingResult.value && loadedImageQuery.value
    && activeCaseBah.value === bah && activeCaseSjh.value === sjh) {
    if (draftChanged.value) { restoreLoaded() }
    return
  }
  if (canSelect.value && loadedImageQuery.value?.bah === bah && loadedImageQuery.value.sjh === sjh) {
    restoreLoaded()
    return
  }
  const location = {
    path: archivePath.value,
    query: {
      ...(token ? { id: token } : { historyFrom: String(historyFrom) }),
      bah,
      ...(sjh ? { sjh } : {}),
    },
  }
  if (router.resolve(location).fullPath === route.fullPath) {
    if (historyFrom) { await syncSearchFromRoute(true) }
    else { await loadSelectedArchiveCase(archiveCase) }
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
// 全屏默认工具栏在顶部。选页提示悬停时会暂停计时，须避开工具栏的点击区域。
const selectionMessageOffset = computed(() => reader.value?.isImageViewerOpen ? 80 : undefined)
function withSelectionFeedback(change: () => void) {
  if (!canSelect.value) { return }
  const { archiveNotifySelected, archiveNotifyDeselected } = archiveDisplaySettings.value
  const wasExporting = isSelectionExportBusy()
  const before = selectedIds.value
  change()
  const after = selectedIds.value
  if (before === after) { return }
  if (wasExporting) {
    dismissSelectionMessage()
    selectionMessage = notify.info('选页已更改，已停止接收原选页导出结果', { offset: selectionMessageOffset.value })
    return
  }
  if (!archiveNotifySelected && !archiveNotifyDeselected) { return }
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
  const show = added && archiveNotifySelected && !(removed && archiveNotifyDeselected) ? notify.success : notify.info
  selectionMessage = show(message, { duration: 1500, grouping: false, offset: selectionMessageOffset.value })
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

function inlinePageReady() {
  return previewPanelRef.value?.isInlinePageReady(currentImage.value, selectedImageIndex.value) === true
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
const printInitial = shallowRef<InitialPrintLayout>()
let templateRequest: AbortController | undefined
const waitingForTemplate = computed(() => printOpen.value && !printInitial.value)
const printSnapshot = shallowRef<GalleryImage[]>([])
// 打印清单打开时只读当前档案已经加载的图片。只传选图序号，不保存原图或链接。
function loadedPrintIndices() {
  const loaded = new Set<string>()
  for (const img of archivePage.value?.querySelectorAll('img') ?? []) {
    const src = img.getAttribute('src')
    if (src && img.complete && img.naturalWidth > 0) { loaded.add(src) }
  }
  return printSnapshot.value.flatMap((image, i) => image.imageUrl && loaded.has(image.imageUrl) ? [i] : [])
}

const retainedSelection = ref<number | null>(null)
const pagePrint = computed(() => {
  if (!showSelectionStatus.value || !userStore.isSessionVerified || !auth('record:read')) { return undefined }
  return canSelect.value && !outputBlocked.value && !printing.value && !printOpen.value ? 'enabled' : 'disabled'
})
const printSecurityMark = ref('')
const printFilename = ref('')
const studioExporting = ref(false)
let studioPdfController: AbortController | undefined
const printStudio = shallowRef<InstanceType<typeof PrintStudio> | null>(null)
let printEpoch = -1
let printLookup = -1

function canPrint() {
  return showSelectionStatus.value && userStore.isSessionVerified && auth('record:read') && userStore.sharedSessionIsCurrent() && userStore.sessionEpoch === printEpoch
    && getImageLookupVersion() === printLookup && !outputBlocked.value
}

function closePrint() {
  templateRequest?.abort()
  templateRequest = undefined
  printInitial.value = undefined
  studioPdfController?.abort()
  studioPdfController = undefined
  studioExporting.value = false
  printOpen.value = false
  printSnapshot.value = []
  retainedSelection.value = null
  printFilename.value = ''
  cancelPrint()
}

async function handlePrint(page?: GalleryImage) {
  if (pagePrint.value !== 'enabled' || !userStore.sharedSessionIsCurrent()) { return }
  if (page && (page !== currentImage.value || !inlinePageReady())) { return }
  const source = page ? [page] : selectedItems.value.slice()
  if (!source.length || source.length > ARCHIVE_PRINT_MAX_IMAGES) {
    ElMessage.warning(`请选择 1–${ARCHIVE_PRINT_MAX_IMAGES} 张影像，超出上限请分批打印`)
    return
  }
  // 单页打印不触碰选页、撤销历史或运行中的选页导出。
  retainedSelection.value = page ? selectedCount.value : null
  printSnapshot.value = source.map(image => ({ ...image }))
  printFilename.value = archivePrintFilename(printSnapshot.value, patientList.value)
  printEpoch = userStore.sessionEpoch
  printLookup = getImageLookupVersion()
  printSecurityMark.value = archiveSettings.archiveWatermarkEnabled
    ? `${resolveArchiveWatermarkUserId(userStore.profile, userStore.account)} · ${formatArchiveWatermarkTime(new Date())}`
    : ''
  printOpen.value = true
  const local = archiveLocalPreferences.value.archivePrintLayout
  if (local) {
    printInitial.value = initialPrintLayout(local)
    return
  }

  // 每次打开只取一次白名单。取消、换档和会话变化后丢弃迟到的响应。
  const request = new AbortController()
  templateRequest = request
  let raw: Record<string, string> | undefined
  try {
    raw = (await getArchiveSettings(request.signal)).data
  }
  catch (error) {
    if (request.signal.aborted) { return }
    if (isSessionAccessDenied(error)) {
      closePrint()
      ElMessage.error('阅片访问已被拒绝，请重新确认权限')
      return
    }
  }
  if (request.signal.aborted || request !== templateRequest) { return }
  templateRequest = undefined
  const selectionChanged = page
    ? page !== currentImage.value || !inlinePageReady()
    : selectedItems.value.length !== source.length || selectedItems.value.some((image, index) => source[index] !== image)
  if (!printOpen.value || !canPrint() || selectionChanged) {
    closePrint()
    return
  }
  if (!raw) { ElMessage.warning('未能读取全院打印模板，本次使用内置 A4 单图，请核对排版') }
  printInitial.value = initialPrintLayout(undefined, raw)
}

watch(printOpen, (open) => { if (!open) { closePrint() } })

async function confirmStudioPdf(plan: PrintPlan) {
  const allowed = () => ownsPrintPlan(plan) && auth('record:pdf:export')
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
    if (!valid() || !await userStore.refreshOutputPermissions() || !valid()) { return }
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

function ownsPrintPlan(plan: PrintPlan) {
  return printOpen.value && canPrint() && printStudio.value?.ownsPlan(plan) === true
}

function confirmPrint(plan: PrintPlan) {
  if (!ownsPrintPlan(plan) || studioExporting.value || printing.value) { return }
  void printSelected(plan.images, plan, () => ownsPrintPlan(plan), () => userStore.refreshOutputPermissions())
}

// 权限复核会刷新用户对象。只比较实际的清单引用和权限值，避免 shallowRef 强制触发误关预览。
watch([() => images.value, () => route.query.bah, () => route.query.sjh, () => route.query.id, showSelectionStatus, () => userStore.sessionEpoch, () => userStore.isSessionVerified, () => auth('record:read'), () => auth('record:pdf:export'), () => archiveSettings.archiveWatermarkEnabled, () => archiveSettings.archiveWatermarkOpacity], () => {
  if (printOpen.value) { closePrint() }
}, { flush: 'sync' })

// 两种布局共享动作，三个导出实例仍各自校验会话、任务与选页范围。
const externalZip = computed(() => allowsExternalZip(externalArchiveSession.value))
const showOutputActions = computed(() => showSelectionStatus.value || externalZip.value)
const downloadDisabledReason = computed(() => auth('record:download') ? undefined : '无病案下载权限')
const outputControls = computed(() => ({
  internal: showSelectionStatus.value,
  compact: archiveLocalPreferences.value.archiveCompactExport,
  selectedCount: selectedCount.value,
  pending: pendingResult.value && !switchingHistory.value,
  changed: draftChanged.value,
  blocked: outputBlocked.value,
  printing: printing.value,
  whole: {
    name: '整档 ZIP',
    disabledReason: externalZip.value ? undefined : downloadDisabledReason.value,
    requiresSelection: false,
    job: downloadJob.value,
    issue: downloadPollIssue.value,
    busy: downloading.value || downloadJobDownloading.value || downloadJobCancelling.value,
    start: handleDownload,
    cancel: cancelDownloadJob,
    download: downloadPreparedArchive,
    dismiss: dismissDownloadJob,
    retryStatus: retryDownloadStatus,
  },
  zip: {
    name: '选页 ZIP',
    disabledReason: downloadDisabledReason.value,
    requiresSelection: true,
    job: selectedZipJob.value,
    issue: selectedZipIssue.value,
    busy: selectedZipCreating.value || selectedZipDownloading.value || selectedZipCancelling.value,
    start: startSelectedZip,
    cancel: cancelSelectedZip,
    download: downloadSelectedZip,
    dismiss: dismissSelectedZip,
    retryStatus: retrySelectedZipStatus,
  },
  pdf: {
    name: '选页 PDF',
    disabledReason: auth('record:pdf:export') ? undefined : '无 PDF 导出权限',
    requiresSelection: true,
    job: pdfJob.value,
    issue: pdfPollIssue.value,
    busy: exportingPdf.value || pdfJobDownloading.value || pdfJobCancelling.value,
    start: () => exportSelectedPdf(selectedItems.value),
    cancel: cancelPdfJob,
    download: downloadPreparedPdf,
    dismiss: dismissPdfJob,
    retryStatus: retryPdfStatus,
  },
}))

function isSelectionExportBusy() {
  return isExportActive(outputControls.value.zip) || isExportActive(outputControls.value.pdf)
}

function searchFromLookup(item: Pick<ArchiveSearchHistoryItem, 'bah' | 'sjh'>, identity = '') {
  if (!showSelectionStatus.value) { return }
  searchIdCard.value = identity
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

function visibleShortcutTarget() {
  if (reader.value?.isCurrentVisible(currentImage.value, selectedImageIndex.value)) { return true }
  // 手动滚远后先把目标带回视野，本次键盘操作不改变勾选。
  archiveWallRef.value?.revealCurrent(true)
  return false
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

let viewerTurning = false
function onKeydown(e: KeyboardEvent) {
  if (waitingForTemplate.value && e.key === 'Escape') { e.preventDefault(); closePrint(); return }
  if (nextLookupOpen.value || selectionReviewOpen.value || printOpen.value || readingSettingsOpen.value) { return }
  if (e.defaultPrevented || e.isComposing || e.altKey) {
    return
  }
  const target = e.target instanceof HTMLElement ? e.target : null
  if (isActivatableTarget(target)) {
    return
  }
  if (!filteredImages.value.length) {
    return
  }

  const previewOpen = reader.value?.isImageViewerOpen
  const inReader = target?.closest(previewOpen ? '.el-image-viewer__wrapper' : '.preview-panel, .archive-wall, .thumb-item')
  // Only undo inside the reader, not in text inputs or other app surfaces.
  if ((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key.toLowerCase() === 'z') {
    if (canSelect.value && !e.repeat && inReader) {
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
    if (!inReader) { return }
    e.preventDefault()
    if (e.repeat) { return }
    if (previewOpen) {
      reader.value?.closeImageViewer()
    }
    else if (visibleShortcutTarget() && reader.value?.isPageReady(currentImage.value, selectedImageIndex.value)) {
      reader.value.openImageViewer()
    }
    return
  }
  if (e.key === 'Enter') {
    if (!inReader) { return }
    e.preventDefault()
    if (canSelect.value && !e.repeat && !viewerTurning && visibleShortcutTarget()) {
      if (!e.shiftKey && !reader.value?.isPageReady(currentImage.value, selectedImageIndex.value)) {
        dismissSelectionMessage()
        selectionMessage = notify.info(`第 ${selectedImageIndex.value + 1} 张影像尚未就绪，请看清后再按回车`, { duration: 1800, offset: selectionMessageOffset.value })
        return
      }
      toggleCurrent(e.shiftKey ? 'deselect' : 'select')
    }
    return
  }

  // 全屏查看器自己监听方向键（左右切图），页面再处理一次会一次翻两张，交还给查看器。
  // W/S 不在查看器的监听里，走页面 selectImage 后由 watcher 同步查看器翻页。
  if (previewOpen && (e.key === 'ArrowLeft' || e.key === 'ArrowRight'
    || e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
    // 查看器先更新自己的索引，下一次 Vue 刷新才把新页传给父页面。
    if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      viewerTurning = true
      void nextTick(() => { viewerTurning = false })
    }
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

// 分类保存期间可能已经翻页或切换分类。只处理同档保存成功的等长替换。
watch(images, (next, previous) => {
  const type = selectedType.value
  if (!savingType.value || type === 'all' || !previous.length || next.length !== previous.length) { return }
  const index = selectedImageIndex.value
  const current = previous.filter(item => Number(item.btype) === type)[index]
  if (!current) { return }
  if (!filteredImages.value.length) {
    selectedType.value = 'all'
    selectedImageIndex.value = previous.indexOf(current)
  }
  else {
    const retained = filteredImages.value.indexOf(current)
    selectedImageIndex.value = retained >= 0 ? retained : Math.min(index, filteredImages.value.length - 1)
  }
  if (type !== selectedType.value || index !== selectedImageIndex.value) { syncPositionToRoute() }
}, { flush: 'sync' })

watch(filteredImages, () => {
  selectionAnchor = null
  if (selectedImageIndex.value >= filteredImages.value.length) {
    selectedImageIndex.value = 0
  }
  thumbStripRef.value?.resetVisible()
  nextTick(() => thumbStripRef.value?.scrollToIndex(selectedImageIndex.value))
})

// 影像清单通过归属与请求版本校验后即可翻页，首帧就用链接位置。
// 患者资料返回前，用户操作仍由 pendingLocalPosition 暂存，不能提前回写 URL。
watch(loadedImageQuery, (query) => {
  if (query && !readyPositionKey.value) { restoreImagePosition() }
}, { flush: 'sync' })

watch(
  [() => route.query.bah, () => route.query.sjh, () => route.query.id, () => route.query.historyFrom],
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
  if (document.documentElement.dataset.mrrStartup === 'pending') {
    window.addEventListener('mrr:app-ready', focusInitialField, { once: true })
  }
  else { focusInitialField() }
})

function focusInitialField() {
  // 启动壳隐藏期间 focus() 无效。只在空白页尚无人操作时应用偏好。
  const field = archiveLocalPreferences.value.archiveSearchFocus
  if (!field || !showSelectionStatus.value || showViewer.value || searchPending.value || Object.keys(route.query).length) { return }
  if (document.activeElement !== document.body || searchBah.value || searchSjh.value || searchIdCard.value) { return }
  searchBarRef.value?.focusField(field)
}

onUnmounted(() => {
  templateRequest?.abort()
  window.removeEventListener('mrr:app-ready', focusInitialField)
  dismissSelectionMessage()
  document.body.classList.remove('archive-immersive')
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, handleRuntimeSettingsUpdated)
})
</script>

<template>
  <div ref="archivePage" v-loading="waitingForTemplate" element-loading-text="正在读取打印模板，按 Esc 取消" class="archive-page" :aria-keyshortcuts="isExternalTicketMode ? 'Alt+Shift+X' : undefined" :role="route.name === 'archiveEmbedded' ? undefined : 'main'" :class="`scrollbars-${archiveDisplaySettings.archiveScrollbarMode}`">
    <!-- 页面没有可见标题栏，这里提供主标题供读屏与路由定位；独立页与嵌入页共用。 -->
    <h1 class="sr-only">
      {{ isExternalTicketMode ? '外部影像档案袋' : '影像档案袋' }}
    </h1>
    <ArchiveNextLookup
      v-if="isWallLayout && canLookupNext"
      v-model="nextLookupOpen"
      :recent-limit="recentLookupLimit"
      @search="searchFromLookup"
      @closed="archiveWallRef?.focusReader()"
    >
      <ArchiveCaseList
        v-if="archiveCases.length"
        :cases="archiveCases"
        :history="showingHistory"
        :visible-scrollbar="!archiveLocalPreferences.archiveScrollbarMode"
        :active-bah="activeCaseBah"
        :active-sjh="activeCaseSjh"
        :masked-id-card="maskedIdCard"
        :department-colors-enabled="archiveDisplaySettings.archiveDepartmentColorsEnabled"
        @select="nextLookupOpen = false; selectArchiveCase($event)"
      />
    </ArchiveNextLookup>
    <ArchiveSelectionReview
      v-if="canSelect"
      v-model="selectionReviewOpen"
      :export-running="isSelectionExportBusy()"
      :images="images"
      :current-image="currentImage"
      :is-selected="isSelected"
      :selected-type="selectedType"
      :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
      @jump="locateSelected"
      @return-to-reader="isWallLayout ? archiveWallRef?.revealCurrent(true) : previewPanelRef?.focusReader()"
      @remove="toggleImageSelection($event, 'deselect')"
    />
    <PrintStudio
      v-if="printOpen && printInitial"
      ref="printStudio"
      v-model="printOpen"
      v-model:preparation="printPreparation"
      :initial="printInitial"
      :images="printSnapshot"
      :loaded-indices="loadedPrintIndices"
      :retained-selection="retainedSelection"
      :filename="printFilename"
      :security-mark="printSecurityMark"
      :security-opacity="archiveSettings.archiveWatermarkOpacity"
      :printing="printing || studioExporting"
      :can-export-pdf="auth('record:pdf:export')"
      @pdf="confirmStudioPdf"
      @print="confirmPrint"
      @close="closePrint"
    />
    <ArchiveMoreSettings
      :local="archiveLocalPreferences"
      :reading-source="readingSource"
      :overridden-fields="overriddenReadingFields"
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
      @local-change="updateArchiveLocalPreferences"
      @follow-defaults="followReadingDefaults"
      @update:view-mode="changeViewMode"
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
        'is-external-reader': !showSelectionStatus,
        'has-history': showingHistory,
        'is-switching-history': switchingHistory,
        'has-two-type-columns': typeDisplayMode === 'double-column',
        'is-viewer-empty': showViewer && !filteredImages.length && viewerEmptyKind !== 'loading',
      }"
      :style="archiveWorkspaceStyle"
    >
      <section v-if="isWallLayout" class="archive-wall-shell" :style="{ '--wall-toolbar-height': `${wallToolbarHeight}px` }">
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
          :switching="switchingHistory"
          :saving-type="savingType || pendingResult"
          @select="selectImage"
          @card-click="handleCardClick"
          @toggle="toggleImageSelection"
          @save-type="handleSaveType"
        />

        <div ref="wallToolbar" class="archive-wall-toolbar" aria-label="全景平铺操作工具条">
          <div class="archive-wall-summary">
            <el-button v-if="showSelectionStatus" type="primary" plain size="small" :disabled="!canLookupNext" @click="nextLookupOpen = true">
              查下一份
            </el-button>
            <ArchiveHistoryNotice v-if="historyNotice && showSelectionStatus" :notice="historyNotice" />
            <el-popover v-if="archiveCases.length > 1" trigger="click" placement="bottom-start" :width="320">
              <template #reference>
                <el-button size="small">
                  病案列表 ({{ archiveCases.length }})
                </el-button>
              </template>
              <ArchiveCaseList
                embedded
                :cases="archiveCases"
                :history="showingHistory"
                :visible-scrollbar="!archiveLocalPreferences.archiveScrollbarMode"
                :active-bah="activeCaseBah"
                :active-sjh="activeCaseSjh"
                :external="isExternalTicketMode"
                @select="selectArchiveCase"
              />
            </el-popover>
            <div class="archive-wall-record">
              <strong>病案号 {{ resultBah || '—' }}</strong>
              <span class="archive-wall-total">{{ filteredImages.length }} 张影像</span>
              <span v-if="resultSjh" class="archive-wall-shelf">上架号 {{ resultSjh }}</span>
            </div>
          </div>

          <div class="archive-wall-toolbar-controls">
            <el-select
              :model-value="selectedType"
              class="archive-wall-type-select"
              size="small"
              aria-label="筛选影像分类"
              title="按分类筛选影像"
              @update:model-value="selectType($event as number | 'all')"
            >
              <template #prefix>
                <ListFilter :size="15" aria-hidden="true" />
              </template>
              <!-- 同一工具栏的摘要已显示筛选后张数，触发器把宽度留给分类编号和名称。 -->
              <template #label>
                {{ selectedType === 'all' ? '全部类型' : getTypeLabel(selectedType, archiveDisplaySettings.archiveShowTypeCode) }}
              </template>
              <el-option :label="`全部类型 (${images.length})`" value="all" />
              <el-option
                v-for="item in visibleTypeStats"
                :key="item.value"
                :label="`${item.label} (${item.count})`"
                :value="item.value"
              />
            </el-select>

            <template v-if="showSelectionStatus">
              <el-button size="small" :disabled="!canSelect" :type="filteredImagesSelected ? 'primary' : undefined" plain @click="toggleFilteredSelection">
                {{ filteredImagesSelected ? '取消当前全选' : '全选当前类型' }}
              </el-button>
            </template>
          </div>
          <ArchiveOutputActions v-if="showOutputActions" wall v-bind="outputControls" @restore="restoreLoaded" @review="selectionReviewOpen = true" @print="handlePrint()" />
          <el-button class="archive-wall-settings-trigger" text size="small" :icon="Settings" aria-label="更多显示设置" title="病案阅读设置" @click="openReadingSettings()" />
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
            :can-lookup-next="canLookupNext || (switchingHistory && showSelectionStatus)"
            :switching="switchingHistory"
            :lookup-presentation="!showViewer"
            :show-history-trigger="showViewer"
            :image-index="selectedImageIndex"
            :image-total="filteredImages.length"
            @next-lookup="searchBarRef?.focusRecordNumber()"
            @jump="selectImage"
            @back="goBack"
            @refresh="handleRefresh"
            @search="handleSearch"
          />

          <ArchiveSearchBar
            ref="searchBarRef"
            v-model:search-id-card="searchIdCard"
            v-model:search-bah="searchBah"
            v-model:search-sjh="searchSjh"
            :loading="searchPending"
            :labelled="!showViewer"
            @search="handleSearch"
          />

          <ArchiveHistoryNotice v-if="historyNotice && showSelectionStatus" :notice="historyNotice" />
          <ArchiveCaseList
            :cases="archiveCases"
            :history="showingHistory"
            :visible-scrollbar="!archiveLocalPreferences.archiveScrollbarMode"
            :active-bah="activeCaseBah"
            :active-sjh="activeCaseSjh"
            :masked-id-card="maskedIdCard"
            :external="isExternalTicketMode"
            :department-colors-enabled="archiveDisplaySettings.archiveDepartmentColorsEnabled"
            :loading="idCardLoading"
            @select="selectArchiveCase"
          />

          <PatientCard :compact="showingHistory" :switching="switchingHistory" :patient="patient" :sjh="resultSjh" :loading="patientLoading" :read-state="images.length && !isExternalTicketMode ? patientReadState : undefined" />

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

          <template v-if="images.length > 0 || switchingHistory">
            <TypeFilterBar
              v-model:selected-type="selectedType"
              v-model:display-mode="typeDisplayMode"
              :type-stats="visibleTypeStats"
              :switching="switchingHistory"
              :total-count="images.length"
              :hide-selection="!showSelectionStatus"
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
            <el-button v-if="showSelectionStatus && !recentExpanded" text class="archive-history-link" @click="recentExpanded = true">
              <FaIcon name="i-lucide:history" aria-hidden="true" />展开最近查询
            </el-button>
            <ArchiveRecentLookups
              v-else-if="showSelectionStatus"
              class="archive-empty-recent"
              heading-tag="h3"
              :limit="recentLookupLimit"
              @select="searchFromLookup"
            >
              <template #actions>
                <el-button v-if="archiveLocalPreferences.archiveRecentCollapsed" class="archive-history-link" text size="small" @click="recentExpanded = false">
                  收起
                </el-button>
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

          <ArchiveOutputActions
            v-if="(images.length || switchingHistory) && showOutputActions"
            v-bind="outputControls"
            @restore="restoreLoaded"
            @review="selectionReviewOpen = true"
            @print="handlePrint()"
          />
        </section>

        <div v-if="showViewer" class="viewer-layout">
          <ThumbStrip
            ref="thumbStripRef"
            :view-mode="viewMode"
            :show-view-switch="showSelectionStatus && images.length >= LARGE_ARCHIVE_THRESHOLD"
            :images="filteredImages"
            :empty-kind="viewerEmptyKind"
            :selected-index="selectedImageIndex"
            :is-selected="isSelected"
            :hide-selection="!showSelectionStatus"
            :selection-disabled="!canSelect"
            :thumbnail-size="archiveDisplaySettings.archiveThumbnailSize"
            :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
            :preload-count="archiveSettings.archivePreloadCount"
            @update:view-mode="changeViewMode"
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
          :page-print="pagePrint"
          :preview-list="previewList"
          :index="selectedImageIndex"
          :total="filteredImages.length"
          :is-selected="currentImage ? isSelected(currentImage) : false"
          :show-selection-status="canSelect"
          :saving-type="savingType || pendingResult"
          :loading="(pendingResult && !images.length) || switchingHistory"
          :switching="switchingHistory"
          :fit-mode="archiveDisplaySettings.archiveFitMode"
          :show-type-code="archiveDisplaySettings.archiveShowTypeCode"
          :preview-scale="archiveDisplaySettings.archivePreviewScale"
          :empty-kind="viewerEmptyKind"
          @viewer-close="thumbStripRef?.restoreAfterViewer()"
          @print-page="handlePrint"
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
  padding: var(--mrr-space-2);
  background: var(--surface-muted);
}

.is-switching-history :deep(.empty-list) {
  visibility: hidden;
}

.archive-workspace :deep(.archive-wall .history-loading) {
  height: 100%;
}

.archive-workspace :deep(.history-loading) {
  display: grid;
  place-items: center;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.has-history :deep(.archive-image-position) {
  min-width: 52px;
  text-align: end;
}

@media (prefers-reduced-motion: no-preference) {
  .archive-workspace :deep(.history-loading > span),
  .has-history :deep(.img-loading-tip) {
    animation: mrr-fade-enter var(--mrr-motion-feedback) var(--mrr-ease-out) var(--mrr-motion-move) backwards;
  }
}

.archive-workspace {
  min-width: 0;
  height: 100%;
}

.archive-workspace.has-viewer {
  --archive-sidebar-width: clamp(328px, 26.4vw, 376px);

  display: grid;
  grid-template-columns: var(--archive-sidebar-width) var(--archive-thumb-column-width, 218px) minmax(0, 1fr);
  gap: var(--mrr-space-3);
  height: 100%;
  min-height: 0;
}

.archive-workspace.has-viewer.is-list-mode {
  grid-template-columns: var(--archive-sidebar-width) minmax(160px, 200px) minmax(0, 1fr);
}

.archive-workspace.has-viewer.is-wall-layout {
  display: block;
}

.archive-wall-shell {
  --wall-edge: var(--mrr-space-4);

  position: relative;
  width: 100%;
  min-width: 0;
  height: 100%;
}

/* 只在滚动内容末尾留出工具条的实际高度，键盘翻页也避开同一区域。 */
.archive-wall-shell > .archive-wall {
  --wall-clearance: calc(var(--wall-toolbar-height) + var(--wall-edge) + var(--mrr-space-2));

  scroll-padding-bottom: var(--wall-clearance);
}

/* 留白随内容滚动，不改变平铺容器的可测尺寸。 */
.archive-wall-shell > .archive-wall::after {
  display: block;
  height: var(--wall-clearance);
  content: "";
}

.archive-wall-toolbar {
  position: absolute;
  right: 0;
  bottom: var(--wall-edge);
  left: 0;
  z-index: 20;
  box-sizing: border-box;
  display: grid;
  grid-template-columns: minmax(0, 1fr) repeat(4, auto);
  gap: var(--mrr-space-2);
  align-items: center;
  width: min(100% - 2 * var(--wall-edge), 1280px);
  min-width: 0;
  max-height: calc(100% - min(25%, 160px) - var(--wall-edge));
  padding: var(--mrr-space-2) var(--mrr-space-3);
  margin-inline: auto;
  overflow-y: auto;
  background: var(--surface);
  border: 1px solid var(--divider);
  border-radius: var(--mrr-radius-xl);
  box-shadow: var(--mrr-shadow-md), var(--mrr-shadow-sm);
}

.archive-wall-summary,
.archive-wall-toolbar-controls {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.archive-wall-record {
  display: flex;
  flex-wrap: wrap;
  column-gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
  overflow-wrap: anywhere;
}

.archive-wall-summary strong {
  color: var(--text-primary);
}

.archive-wall-total {
  white-space: nowrap;
}

.archive-wall-shelf {
  word-break: break-all;
  text-wrap: balance;
}

.archive-wall-settings-trigger {
  width: var(--mrr-control-height-compact);
}

.archive-wall-type-select {
  --mrr-field-padding-x-sm: 6px;

  width: clamp(144px, 12vw, 168px);
  min-width: 0;
}

.archive-wall-type-select :deep(.el-select__wrapper) {
  gap: var(--mrr-space-1);
}

.archive-wall-toolbar :deep(.el-button),
.archive-wall-toolbar :deep(.el-select__wrapper),
.archive-wall-toolbar :deep(.archive-wall-selected-count) {
  box-sizing: border-box;
  height: var(--mrr-control-height-compact);
  min-height: var(--mrr-control-height-compact);
  margin: 0;
}

.archive-wall-toolbar :deep(.el-button) {
  max-width: 100%;
  padding-inline: var(--mrr-space-2);
}

.archive-wall-toolbar .archive-wall-settings-trigger {
  padding: 0;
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

  .has-viewer.is-external-reader .archive-sidebar > :deep(.type-bar) {
    min-height: 64px;
  }

  /* 双列目录优先保留完整分类。仅住院列表收缩，极矮窗口再由整个侧栏接管滚动。 */
  .has-history .archive-sidebar > :deep(.case-history) {
    flex: 0 1 auto;
    min-height: 112px;
  }

  .has-history.has-two-type-columns .archive-sidebar > :deep(.type-bar) {
    flex: none;
    min-height: 0;
    overflow: visible;
  }
}

/* 矮屏优先省去重复的外边距，给患者资料、住院行和分类留出点击空间。 */
@media (min-width: 1101px) and (max-height: 863px) {
  .has-history.has-two-type-columns:not(.is-external-reader) .archive-sidebar {
    --history-row-height: 36px;
  }

  .has-history.has-two-type-columns:not(.is-external-reader) .archive-sidebar > :deep(.archive-header),
  .has-history.has-two-type-columns:not(.is-external-reader) .archive-sidebar :deep(.archive-heading),
  .has-history.has-two-type-columns .archive-sidebar > :deep(.archive-bottom-actions) {
    padding-block: 0;
  }

  .has-history.has-two-type-columns .archive-sidebar > :deep(.search-card),
  .has-history.has-two-type-columns:not(.is-external-reader) .archive-sidebar > :deep(.type-bar) {
    padding-block: var(--mrr-space-2);
  }

  .has-history.has-two-type-columns:not(.is-external-reader) .archive-sidebar :deep(.type-tabs) {
    gap: 2px var(--mrr-space-3);
  }

  .has-history.has-two-type-columns:not(.is-external-reader) .archive-sidebar :deep(.type-tab) {
    min-height: clamp(25px, 6.25vh - 22px, 32px);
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

  /* 窄屏的外层页面随内容增高，平铺区单独限制高度，滚动影像时保留工具条。 */
  .archive-wall-shell {
    --wall-edge: var(--mrr-space-2);
    --wall-inset: calc(var(--g-header-actual-height, 0px) + var(--g-tabbar-actual-height, 0px) + 2 * var(--mrr-space-2));

    height: calc(100vh - var(--wall-inset));
    height: calc(100dvh - var(--wall-inset));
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

  .archive-wall-toolbar {
    grid-template-columns: minmax(0, 1fr) auto auto;
  }

  .archive-wall-toolbar :deep(.archive-selection-actions),
  .archive-wall-toolbar :deep(.archive-download-all) {
    order: 1;
  }

  .archive-wall-toolbar :deep(.archive-download-all) {
    grid-column: 2 / -1;
    width: 100%;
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
  .archive-wall-toolbar {
    padding-inline: var(--mrr-space-2);
  }

  .archive-wall-toolbar :deep(.archive-selection-actions) {
    gap: var(--mrr-space-1);
  }
}

@media (max-width: 639px) {
  .archive-wall-toolbar {
    grid-template-columns: minmax(0, 1fr) auto;
  }

  .archive-wall-summary,
  .archive-wall-toolbar :deep(.archive-selection-actions),
  .archive-wall-toolbar :deep(.archive-download-all) {
    grid-column: 1 / -1;
  }

  .archive-wall-type-select {
    flex: 1;
  }
}

@media (max-width: 360px) {
  .archive-wall-shell {
    --wall-edge: var(--mrr-space-1);
  }

  .archive-wall-toolbar {
    padding-inline: var(--mrr-space-1);
  }
}
</style>
