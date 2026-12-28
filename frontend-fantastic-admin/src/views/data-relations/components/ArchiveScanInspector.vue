<script setup lang="ts">
import type { ArchiveScanCursor } from '@/api/modules/data-relations'
import { ChevronLeft, ChevronRight, FileText, Maximize2, Minimize2, RefreshCw, X } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { getArchiveScanPage } from '@/api/modules/data-relations'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import MrrResizeHandle from '@/components/MrrResizeHandle/index.vue'
import MrrScanContentDialog from '@/components/MrrScanContentDialog/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { getMedicalRecordTypeLabel } from '@/constants/medical-record-types'
import { migrationStatusMeta } from '@/constants/migration-status'
import OcrPanel from '@/features/archive/ocr/OcrPanel.vue'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

const props = defineProps<{ archiveId: number, compact?: boolean }>()
const emit = defineEmits<{ denied: [], directoryReady: [] }>()
const selectedId = ref<number | null>(null)
const rows = ref<Record<string, unknown>[]>([])
const nextCursor = ref<ArchiveScanCursor | null>(null)
const cursors = ref<(ArchiveScanCursor | null)[]>([null])
const page = ref(0)
const busy = ref(false)
const failed = ref(false)
let generation = 0
let controller: AbortController | undefined
interface NavigationIntent { edge: 'first' | 'last', focusMode: boolean }
let retryIntent: NavigationIntent | undefined
const crossing = ref(false)
const selectedIndex = computed(() => rows.value.findIndex(row => Number(row.id) === selectedId.value))
const selected = computed(() => rows.value[selectedIndex.value])
const focusMode = ref(false)
const listCollapsed = ref(false)
const ocrOpen = ref(false)
const ocrPanel = ref<InstanceType<typeof OcrPanel>>()
const canRead = computed(() => hasPermission('system:read') && hasPermission('record:read'))
const canOcr = computed(() => canRead.value && hasPermission('ocr:read'))
const listRegion = ref<HTMLElement>()
const inspector = ref<HTMLElement>()
const review = ref<HTMLElement>()
const inspectorWidth = useLayoutWidth(inspector)
const reviewWidth = useLayoutWidth(review)
const listWidth = ref(168)
const ocrWidth = ref(320)
const listMax = computed(() => Math.max(130, Math.min(280, Math.floor(inspectorWidth.value - 332))))
const ocrMax = computed(() => Math.max(260, Math.min(480, Math.floor(reviewWidth.value - 332))))
const directory = computed(() => props.compact && selectedId.value === null)
const splitList = computed(() => !directory.value && inspectorWidth.value >= 500)
const splitOcr = computed(() => canOcr.value && ocrOpen.value && !focusMode.value && reviewWidth.value >= 620)
const listTarget = computed({
  get: () => Math.min(listWidth.value, listMax.value),
  set: (value) => { listWidth.value = value },
})
const ocrTarget = computed({
  get: () => Math.min(ocrWidth.value, ocrMax.value),
  set: (value) => { ocrWidth.value = value },
})

function toggleFocus() {
  focusMode.value = !focusMode.value
  if (focusMode.value) { ocrOpen.value = false }
  else { listCollapsed.value = false }
}
// Restore focus when resizing removes the narrow-only disclosure.
watch(splitList, async (split) => {
  if (!split) { return }
  const restore = inspector.value?.contains(document.activeElement) && document.activeElement?.classList.contains('scan-list-disclosure')
  listCollapsed.value = false
  if (restore) {
    await nextTick()
    listRegion.value?.querySelector<HTMLButtonElement>(`[data-scan-id="${selectedId.value}"]`)?.focus()
  }
})
watch(canOcr, (allowed) => { if (!allowed) { ocrOpen.value = false } }, { flush: 'sync' })
function clear() {
  ocrOpen.value = false
  selectedId.value = null
  focusMode.value = false
  listCollapsed.value = false
}
// 只有主动关闭才回到原行；刷新、撤权、换案、跨组清理不转移焦点。
async function closeReader() {
  const id = selectedId.value
  const current = generation
  clear()
  if (!props.compact || id === null) { return }
  await nextTick()
  if (current === generation && canRead.value && selectedId.value === null) {
    listRegion.value?.querySelector<HTMLButtonElement>(`[data-scan-id="${id}"]`)?.focus()
  }
}
function scanType(value: unknown) {
  if (value === 0 || value === '0') { return '未分类' }
  if (typeof value !== 'number' && typeof value !== 'string') { return '类型未知' }
  return getMedicalRecordTypeLabel(value, '类型未知').replace(/^\d{2}-/, '')
}
function migrationLabel(value: unknown) {
  return typeof value === 'string' && value.trim() ? migrationStatusMeta(value).label : '未知'
}
function selectRow(index: number, focus = false) {
  if (!canRead.value || busy.value || index < 0 || index >= rows.value.length) { return }
  const entering = directory.value
  selectedId.value = Number(rows.value[index].id)
  if (entering) {
    // 目录变成侧栏后行高改变，使用更新后的尺寸校准滚动位置。
    const current = generation
    const targetId = selectedId.value
    const fromDirectory = !crossing.value
    void nextTick(() => {
      if (current !== generation || !canRead.value || targetId !== selectedId.value) { return }
      revealSelected(focus)
      // 首次打开原图且阅读区大半在屏外时定位；切图不改变外层滚动位置。
      if (fromDirectory && review.value && review.value.getBoundingClientRect().top > window.innerHeight / 2) {
        inspector.value?.scrollIntoView({ block: 'start' })
      }
    })
  }
  else { revealSelected(focus) }
}
function revealSelected(focus: boolean) {
  const target = listRegion.value?.querySelector<HTMLButtonElement>(`[data-scan-id="${selectedId.value}"]`)
  if (focus) { target?.focus() }
  else if (target && listRegion.value) {
    const bounds = target.getBoundingClientRect()
    const list = listRegion.value.getBoundingClientRect()
    if (bounds.top < list.top) { listRegion.value.scrollTop -= list.top - bounds.top }
    else if (bounds.bottom > list.bottom) { listRegion.value.scrollTop += bounds.bottom - list.bottom }
  }
}
function navigateImage(direction: -1 | 1, index = selectedIndex.value, focus = false) {
  if (!canRead.value || busy.value || index < 0) { return }
  const next = index + direction
  if (next >= 0 && next < rows.value.length) {
    selectRow(next, focus)
    return
  }
  if ((direction === 1 && nextCursor.value) || (direction === -1 && page.value > 0)) {
    void load(page.value + direction, { edge: direction === 1 ? 'first' : 'last', focusMode: focusMode.value })
  }
}
function navigateList(event: KeyboardEvent) {
  if (!(event.target instanceof HTMLButtonElement) || !event.target.matches('.scan-row')) { return }
  const index = rows.value.findIndex(row => String(row.id) === (event.target as HTMLButtonElement).dataset.scanId)
  if (index < 0) { return }
  if (event.key === 'ArrowUp' || event.key === 'ArrowDown') {
    event.preventDefault()
    navigateImage(event.key === 'ArrowUp' ? -1 : 1, index, true)
  }
  else if (event.key === 'Home' || event.key === 'End') {
    event.preventDefault()
    selectRow(event.key === 'Home' ? 0 : rows.value.length - 1, true)
  }
}
function comparePosition(a: ArchiveScanCursor, b: ArchiveScanCursor) {
  if (a.pages === null && b.pages !== null) { return 1 }
  if (a.pages !== null && b.pages === null) { return -1 }
  return (a.pages ?? 0) - (b.pages ?? 0) || a.id - b.id
}
function reset() {
  generation++
  controller?.abort()
  controller = undefined
  clear()
  rows.value = []
  nextCursor.value = null
  cursors.value = [null]
  page.value = 0
  busy.value = false
  failed.value = false
  crossing.value = false
  retryIntent = undefined
  listWidth.value = 168
  ocrWidth.value = 320
}
async function load(index = 0, intent?: NavigationIntent) {
  if (!canRead.value || busy.value || index < 0 || index >= cursors.value.length) { return }
  const archive = props.archiveId
  const cursor = cursors.value[index]
  const current = ++generation
  controller?.abort()
  controller = new AbortController()
  clear()
  rows.value = []
  nextCursor.value = null
  page.value = index
  busy.value = true
  failed.value = false
  crossing.value = !!intent
  retryIntent = intent
  try {
    const data = (await getArchiveScanPage(archive, cursor, controller.signal)).data
    if (generation !== current || !canRead.value || props.archiveId !== archive) { return }
    if (!data || data.archiveId !== archive || data.rows.length > 50) { throw new Error('Invalid archive page') }
    const ids = new Set<number>()
    let last = cursor
    for (const row of data.rows) {
      const id = Number(row.id)
      if (!Number.isSafeInteger(id) || id <= 0 || ids.has(id) || Number(row.archiveId) !== archive || !Number.isFinite(Number(row.uploadFlag)) || Number(row.uploadFlag) === 0) { throw new Error('Invalid scan identity') }
      const pages = row.pages
      if (pages !== null && (typeof pages !== 'number' || !Number.isSafeInteger(pages))) { throw new Error('Invalid page number') }
      const position = { id, pages }
      if (last && comparePosition(position, last) <= 0) { throw new Error('Invalid scan order') }
      ids.add(id)
      last = position
    }
    if (data.nextCursor && (!data.rows.length || !last || data.nextCursor.id !== last.id || data.nextCursor.pages !== last.pages)) { throw new Error('Invalid cursor') }
    rows.value = data.rows
    nextCursor.value = data.nextCursor
    cursors.value = cursors.value.slice(0, index + 1)
    if (data.nextCursor) { cursors.value.push(data.nextCursor) }
    retryIntent = undefined
    if (intent && rows.value.length) {
      const target = intent.edge === 'first' ? 0 : rows.value.length - 1
      // Only select after validating the new page. Restore focus after the list is rendered.
      busy.value = false
      focusMode.value = intent.focusMode
      selectRow(target)
      const targetId = selectedId.value
      await nextTick()
      if (generation === current && canRead.value && selectedId.value === targetId) {
        listRegion.value?.querySelector<HTMLButtonElement>(`[data-scan-id="${targetId}"]`)?.focus()
      }
    }
  }
  catch (error) {
    if (current !== generation) { return }
    if (isSessionAccessDenied(error)) {
      reset()
      emit('denied')
      return
    }
    failed.value = true
  }
  finally {
    if (current === generation) { busy.value = false; crossing.value = false }
  }
}

function retryPage() {
  void load(page.value, retryIntent)
}

// 工作台可能在目录返回前就已切回影像分区。等首组记录渲染完成再复核可见范围。
watch(busy, (loading) => {
  if (!loading && directory.value && page.value === 0 && rows.value.length && !failed.value) { emit('directoryReady') }
}, { flush: 'post' })
watch([() => props.archiveId, canRead], () => { reset(); void load() }, { immediate: true, flush: 'sync' })
watch([() => useUserStore().token, () => useUserStore().sessionEpoch], reset, { flush: 'sync' })
onBeforeUnmount(reset)
</script>

<template>
  <MrrSectionCard
    v-if="canRead" body-padding="compact"
    :title="compact ? undefined : '影像核对'"
    :description="compact ? undefined : '按页码和影像 ID 分页读取当前有效影像，每页最多 50 条；实时列表并非固定快照。'"
  >
    <div
      ref="inspector" class="scan-inspector"
      :class="{ 'scan-inspector--compact': compact, 'scan-inspector--directory': directory, 'scan-inspector--split': splitList, 'scan-inspector--focus': focusMode }"
      :style="{ '--scan-list-width': `${listTarget}px` }"
    >
      <el-button
        v-if="focusMode && !splitList"
        class="scan-list-disclosure"
        :aria-expanded="!listCollapsed"
        :aria-controls="`scan-list-pane-${archiveId}`"
        @click="listCollapsed = !listCollapsed"
      >
        {{ listCollapsed ? '展开影像列表' : '收起影像列表' }}
      </el-button>
      <div v-show="!focusMode || splitList || !listCollapsed" :id="`scan-list-pane-${archiveId}`" class="scan-list-pane">
        <div class="scan-pagination">
          <strong v-if="directory" class="scan-directory-title">
            影像目录
            <small v-if="!busy && !failed">本组 {{ rows.length }} 张</small>
          </strong>
          <template v-if="!compact || page > 0 || nextCursor">
            <el-button size="small" :text="compact" :icon="ChevronLeft" title="上一页" :disabled="busy || page === 0" @click="load(page - 1)">
              <span :class="{ 'sr-only': compact && !directory }">上一页</span>
            </el-button>
            <span>第 {{ page + 1 }} 组</span>
            <el-button size="small" :text="compact" :icon="ChevronRight" title="下一页" :disabled="busy || !nextCursor" @click="load(page + 1)">
              <span :class="{ 'sr-only': compact && !directory }">下一页</span>
            </el-button>
          </template>
          <strong v-else-if="!directory" class="scan-directory-title">影像目录</strong>
          <el-button size="small" :text="compact" :icon="RefreshCw" title="刷新列表" :disabled="busy" @click="reset(); load()">
            <span :class="{ 'sr-only': compact && !directory }">刷新列表</span>
          </el-button>
        </div>
        <AppError v-if="failed" size="compact" message="影像列表读取失败，请重试" @retry="retryPage" />
        <AppLoading v-else-if="busy" type="text" :rows="3" />
        <div v-else ref="listRegion" class="scan-list" role="group" aria-label="有效影像列表" @keydown="navigateList">
          <button
            v-for="(row, index) in rows" :key="Number(row.id)"
            type="button" class="scan-row" :data-scan-id="row.id"
            :aria-pressed="selectedId === Number(row.id)"
            :tabindex="compact && !directory && index !== selectedIndex ? -1 : undefined"
            @click="selectRow(index)"
          >
            <span>第 {{ row.pages ?? '—' }} 页</span>
            <template v-if="directory">
              <strong>{{ scanType(row.btype) }}</strong>
              <span>影像 #{{ row.id }}</span>
              <span>迁移：{{ migrationLabel(row.migrationStatus) }}</span>
              <span class="scan-open">查看原图 <ChevronRight aria-hidden="true" :size="15" /></span>
            </template>
            <small v-else>影像 #{{ row.id }} · {{ compact ? scanType(row.btype) : `类型 ${row.btype ?? '未知'}` }}</small>
          </button>
          <p v-if="rows.length" class="scan-list-note">
            <template v-if="directory">
              按页码和影像 ID 排序，每组最多 50 张。实时列表并非固定快照，方向键可跨组。
            </template>
            <template v-else>
              本组 {{ rows.length }} 条 · 方向键可跨组
            </template>
          </p>
          <AppEmpty v-if="!rows.length" size="compact" description="暂无可核对的有效影像" />
        </div>
      </div>
      <MrrResizeHandle v-if="splitList" v-model="listTarget" :min="130" :max="listMax" :default-width="168" label="调整影像列表宽度" :controls="`scan-list-pane-${archiveId}`" />
      <div v-if="!directory || (busy && crossing)" class="scan-main">
        <template v-if="selected && selectedId !== null">
          <div class="scan-toolbar">
            <strong>影像 #{{ selectedId }} · 第 {{ selected.pages ?? '—' }} 页</strong>
            <div class="scan-actions">
              <span class="scan-position">第 {{ page + 1 }} 组 · {{ selectedIndex + 1 }} / {{ rows.length }}</span>
              <el-button class="scan-step" size="small" :icon="ChevronLeft" :disabled="selectedIndex <= 0 && page === 0" @click="navigateImage(-1)">
                上一张
              </el-button>
              <el-button class="scan-step" size="small" :icon="ChevronRight" :disabled="selectedIndex >= rows.length - 1 && !nextCursor" @click="navigateImage(1)">
                下一张
              </el-button>
              <el-button size="small" :text="compact" :icon="focusMode ? Minimize2 : Maximize2" :aria-pressed="focusMode" @click="toggleFocus()">
                {{ focusMode ? '恢复布局' : '专注原图' }}
              </el-button>
              <el-button v-if="canOcr && !focusMode" size="small" :text="compact" :icon="FileText" :aria-expanded="ocrOpen" :aria-controls="`scan-ocr-pane-${archiveId}`" @click="ocrPanel?.togglePanel()">
                {{ ocrOpen ? '收起 OCR' : '识别文字' }}
              </el-button>
              <el-button size="small" :text="compact" :icon="X" @click="closeReader">
                关闭原图
              </el-button>
            </div>
          </div>
          <div ref="review" class="scan-review" :class="{ 'scan-review--ocr': splitOcr }" :style="{ '--scan-ocr-width': `${ocrTarget}px` }">
            <MrrScanContentDialog :scan-id="selectedId" :focused="focusMode" inline @close="closeReader" />
            <MrrResizeHandle v-if="splitOcr" v-model="ocrTarget" side="right" :min="260" :max="ocrMax" :default-width="320" label="调整 OCR 检查器宽度" :controls="`scan-ocr-pane-${archiveId}`" />
            <div v-if="canOcr && !focusMode" v-show="ocrOpen" :id="`scan-ocr-pane-${archiveId}`" class="scan-ocr-pane">
              <OcrPanel ref="ocrPanel" :scan-id="selectedId" :expected-archive-id="archiveId" :unclassified="selected.btype != null && Number(selected.btype) === 0" external-trigger inline @open-change="ocrOpen = $event" />
            </div>
          </div>
          <p class="scan-note">
            类型：{{ selected.btype ?? '未知' }} · 迁移：{{ compact ? migrationLabel(selected.migrationStatus) : selected.migrationStatus ?? '未知' }}
          </p>
        </template>
        <p v-else-if="busy && crossing" class="scan-note" role="status">
          正在读取相邻影像组…
        </p>
        <AppEmpty v-else size="compact" description="从影像列表选择一张原图开始核对" />
      </div>
    </div>
  </MrrSectionCard>
</template>

<style scoped>
.scan-inspector {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
  min-width: 0;
}

.scan-inspector--split {
  grid-template-columns: var(--scan-list-width) 12px minmax(0, 1fr);
  gap: 0;
}

.scan-list-pane,
.scan-ocr-pane {
  min-width: 0;
}

.scan-list-disclosure {
  justify-self: start;
}

@media (pointer: coarse) {
  .scan-list-disclosure {
    min-height: 44px;
  }
}

.scan-pagination {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1);
  align-items: center;
  margin-bottom: var(--mrr-space-2);
}

.scan-review {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
  align-items: start;
}

.scan-review--ocr {
  grid-template-columns: minmax(0, 1fr) 12px var(--scan-ocr-width);
  gap: 0;
}

.scan-inspector--focus .scan-review {
  grid-template-columns: minmax(0, 1fr);
}

.scan-list {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-1);
  max-height: 420px;
  overflow: auto;
}

.scan-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-1);
  padding: var(--mrr-space-2);
  color: var(--el-text-color-regular);
  text-align: left;
  overflow-wrap: anywhere;
  cursor: pointer;
  background: var(--el-fill-color-blank);
  border: 1px solid var(--el-border-color-light);
  border-radius: var(--el-border-radius-base);
}

.scan-row[aria-pressed="true"] {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
}

.scan-row:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: -2px;
}

.scan-row small,
.scan-note,
.scan-list-note,
.scan-position {
  color: var(--el-text-color-secondary);
}

.scan-main {
  min-width: 0;
}

.scan-toolbar,
.scan-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
}

.scan-toolbar,
.scan-actions,
.scan-pagination {
  min-width: 0;
  max-width: 100%;
  overflow-wrap: anywhere;
}

.scan-toolbar {
  margin-bottom: var(--mrr-space-2);
}

.scan-note,
.scan-list-note {
  margin-top: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
}

/* Flex children may have wider intrinsic text on Linux/fallback fonts.
 * Keep every action accessible without clipping the surrounding panel. */
.scan-pagination :deep(.el-button),
.scan-actions :deep(.el-button) {
  min-width: 0;
  max-width: 100%;
  height: auto;
  min-height: var(--mrr-control-height-compact);
  white-space: normal;
}

.scan-pagination :deep(.el-button > span),
.scan-actions :deep(.el-button > span) {
  min-width: 0;
  overflow-wrap: anywhere;
  white-space: normal;
}

.scan-pagination :deep(.el-icon),
.scan-actions :deep(.el-icon) {
  flex-shrink: 0;
}

.scan-pagination :deep(.el-button + .el-button),
.scan-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.scan-inspector:not(.scan-inspector--split) .scan-list {
  max-height: 180px;
}

.scan-directory-title {
  margin-right: auto;
  font-size: var(--mrr-font-size-lg);
}

.scan-directory-title small {
  margin-left: var(--mrr-space-2);
  font-weight: 400;
  color: var(--mrr-muted-foreground);
}

.scan-inspector--compact .scan-list-pane :deep(.el-button) {
  padding-inline: var(--mrr-space-2);
}

.scan-inspector--compact .scan-pagination {
  gap: var(--mrr-space-1);
  min-height: var(--mrr-control-height);
  font-size: var(--mrr-font-size-sm);
}

.scan-inspector--compact.scan-inspector--directory .scan-list {
  gap: 0;
  max-height: clamp(280px, 60vh, 840px);
  border-top: 1px solid var(--mrr-border);
}

.scan-inspector--directory .scan-row {
  flex-shrink: 0;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.5fr) repeat(2, minmax(0, 1fr)) auto;
  gap: var(--mrr-space-3);
  align-items: center;
  min-height: var(--mrr-table-row-height);
  padding: var(--mrr-space-3) var(--mrr-space-2);
  font-size: var(--mrr-font-size-md);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
  border: 0;
  border-bottom: 1px solid var(--mrr-border);
  border-radius: 0;
}

.scan-inspector--directory .scan-row:hover,
.scan-inspector--directory .scan-row:focus-visible {
  background: var(--mrr-muted);
}

.scan-inspector--directory .scan-row strong,
.scan-inspector--directory .scan-row > span:first-child {
  color: var(--mrr-foreground);
}

.scan-open {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-tone-primary-ink);
}

.scan-inspector--compact .scan-row[aria-pressed="true"] {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-tone-primary-soft);
}

.scan-inspector--compact .scan-row[aria-pressed="true"] small {
  color: inherit;
}

.scan-inspector--compact {
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-space-3));
}

/* 加载中先为首幅原图预留半屏，打开后的滚动定位无需等待异步解码。 */
.scan-inspector--compact .scan-review {
  min-height: 50vh;
}

.scan-inspector--compact .scan-list-note {
  margin-bottom: 0;
  line-height: 1.6;
}

/* 保留原图查看器的全部操作和热键；只在核对台将调整工具停靠在图像下缘。 */
.scan-inspector--compact :deep(.scan-viewer) {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
}

.scan-inspector--compact :deep(.scan-viewport) {
  grid-row: 1;
}

.scan-inspector--compact :deep(.scan-viewer-toolbar) {
  grid-row: 2;
  justify-content: center;
  border-top: 1px solid var(--mrr-border);
}

.scan-inspector--compact :deep(.scan-viewer-toolbar .el-button[aria-pressed="true"]) {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-tone-primary-border);
}

.scan-inspector--compact :deep(.scan-viewer-toolbar .el-button:not(:hover):not(:focus-visible):not([aria-pressed="true"])) {
  background: transparent;
  border-color: transparent;
  box-shadow: none;
}

@media (max-width: 760px) {
  .scan-inspector--directory .scan-row {
    grid-template-columns: repeat(2, minmax(0, 1fr)) auto;
    gap: var(--mrr-space-1);
    font-size: var(--mrr-font-size-sm);
  }

  .scan-inspector--directory .scan-open {
    grid-row: 1 / span 2;
    grid-column: 3;
  }

  .scan-inspector--compact .scan-actions {
    justify-content: flex-start;
  }
}

@media (max-width: 480px) {
  .scan-inspector--compact {
    scroll-margin-top: calc(4 * var(--mrr-space-4));
  }

  .scan-inspector--compact .scan-toolbar {
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: var(--mrr-space-1);
  }

  .scan-inspector--compact .scan-actions {
    display: contents;
  }

  .scan-inspector--compact .scan-toolbar strong,
  .scan-inspector--compact .scan-position,
  .scan-inspector--compact .scan-step {
    grid-column: span 3;
  }

  .scan-inspector--compact .scan-position {
    text-align: right;
  }

  .scan-inspector--compact .scan-actions :deep(.el-button:not(.scan-step)) {
    grid-column: span 2;
    gap: var(--mrr-space-1);
    padding-inline: 0;
  }
}

@media (pointer: coarse) {
  .scan-inspector--compact .scan-actions :deep(.el-button),
  .scan-inspector--compact .scan-pagination :deep(.el-button) {
    min-width: 44px;
    min-height: 44px;
  }
}
</style>
