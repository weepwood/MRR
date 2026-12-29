<script setup lang="ts">
import type { ArchiveSearchHistoryItem } from '@/features/archive/lookup/useArchiveSearchHistory'
import { CircleCheck, CircleX, Clock3 as Clock, FolderSearch, RefreshCw as Refresh, Settings } from 'lucide-vue-next'
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import AppEmpty from '@/components/AppEmpty/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import { ARCHIVE_SEARCH_RULES } from '@/features/archive/lookup/archive-search-rules'
import {
  ARCHIVE_SEARCH_HISTORY_DISPLAY_LIMIT,
  ARCHIVE_SEARCH_HISTORY_STORAGE_KEY,
  ARCHIVE_SEARCH_HISTORY_UPDATED_EVENT,
  isArchiveSearchHistoryIncomplete,
  loadArchiveSearchHistory,
  readArchiveSearchHistory,
  toggleArchiveSearchHistoryFavorite,
} from '@/features/archive/lookup/useArchiveSearchHistory'
import { useUserStore } from '@/store/modules/user'
import {
  archiveAccessMode,
  isExternalArchiveAccessMode,
} from '@/utils/archive-access-mode'
import { AUTH_STORAGE_KEYS } from '@/utils/auth-storage'
import { isMotionEnabled } from '@/utils/motion-preference'
import { hasPermission } from '@/utils/session'
import { openReadingSettings } from '../utils/reader-settings'

defineOptions({ name: 'ArchiveHeader' })

const props = withDefaults(defineProps<{
  loading?: boolean
  switching?: boolean
  imageIndex?: number
  imageTotal?: number
  showBack?: boolean
  /** 尚未查询时没有可刷新的内容，「刷新」不显示。 */
  canRefresh?: boolean
  canLookupNext?: boolean
  /** 仅用于未查询的居中卡片，阅读侧栏保持紧凑。 */
  lookupPresentation?: boolean
  /**
   * 空态卡片里已经内联了最近查询列表，此时隐藏这里的「最近查询」弹层入口；
   * 「查看全部」对话框仍保留，由页面通过 openAllHistory() 打开。
   */
  showHistoryTrigger?: boolean
}>(), {
  loading: false,
  imageIndex: 0,
  imageTotal: 0,
  showBack: false,
  canRefresh: true,
  lookupPresentation: false,
  showHistoryTrigger: true,
})

const emit = defineEmits<{
  back: []
  refresh: []
  nextLookup: []
  search: []
  jump: [index: number]
}>()
const searchBah = defineModel<string>('searchBah', { default: '' })
const searchSjh = defineModel<string>('searchSjh', { default: '' })
const searchIdCard = defineModel<string>('searchIdCard', { default: '' })

const editingPosition = ref(false)
const positionDraft = ref('')
const positionInput = ref<HTMLInputElement | null>(null)
const positionButton = ref<HTMLButtonElement | null>(null)
const positionInvalid = computed(() => !/^\d+$/.test(positionDraft.value)
  || Number(positionDraft.value) < 1 || Number(positionDraft.value) > props.imageTotal)

async function editPosition() {
  positionDraft.value = String(props.imageIndex + 1)
  editingPosition.value = true
  await nextTick()
  positionInput.value?.focus()
  positionInput.value?.select()
}

function cancelPosition(restoreFocus = false) {
  editingPosition.value = false
  if (restoreFocus) {
    void nextTick(() => positionButton.value?.focus({ preventScroll: true }))
  }
}

function submitPosition() {
  if (positionInvalid.value) {
    positionInput.value?.select()
    return
  }
  const index = Number(positionDraft.value) - 1
  cancelPosition(true)
  emit('jump', index)
}

// Do not carry a pending edit into a different image, filter or query.
watch([() => props.imageIndex, () => props.imageTotal, () => props.loading], () => cancelPosition())

const externalAccess = computed(() => isExternalArchiveAccessMode(archiveAccessMode.value))
const userStore = useUserStore()
const accessModeLabel = computed(() => {
  if (archiveAccessMode.value === 'external-ticket') {
    return '外部访问'
  }
  return archiveAccessMode.value === 'archive-legacy' ? '开发者模式' : ''
})
const searchHistory = ref<ArchiveSearchHistoryItem[]>([])
const historyIncomplete = ref(false)
const historyVisible = ref(false)
const allHistoryVisible = ref(false)
const historyStatus = ref<'success' | 'failure' | 'favorite'>('success')
let historyListenersAttached = false
let historyGeneration = 0
let historyRevision = 0

const displayedSuccessfulHistory = computed(() => searchHistory.value
  .filter(item => item.status === 'success')
  .slice(0, ARCHIVE_SEARCH_HISTORY_DISPLAY_LIMIT))
const successfulHistory = computed(() => searchHistory.value.filter(item => item.status === 'success'))
const failedHistory = computed(() => searchHistory.value.filter(item => item.status === 'failure'))
const favoriteHistory = computed(() => searchHistory.value.filter(item => item.favorite))
const activeHistory = computed(() => {
  if (historyStatus.value === 'favorite') {
    return favoriteHistory.value
  }
  return historyStatus.value === 'success' ? successfulHistory.value : failedHistory.value
})
const historyTimeFormatter = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

function formatHistoryTime(timestamp: number): string {
  return historyTimeFormatter.format(new Date(timestamp))
}

function handleHistoryUpdated() {
  historyRevision++
  searchHistory.value = externalAccess.value ? [] : readArchiveSearchHistory()
  historyIncomplete.value = !externalAccess.value && isArchiveSearchHistoryIncomplete()
}

function handleStorage(event: StorageEvent) {
  if (event.key === ARCHIVE_SEARCH_HISTORY_STORAGE_KEY || event.key === AUTH_STORAGE_KEYS.token || event.key === null) {
    void syncHistoryAccess()
  }
}

function selectHistory(item: ArchiveSearchHistoryItem) {
  historyVisible.value = false
  allHistoryVisible.value = false
  searchIdCard.value = ''
  searchBah.value = item.bah
  searchSjh.value = item.sjh
  emit('search')
}

// 与 --mrr-motion-move / overlay 档位对齐（WAAPI 读不到 CSS 变量，这里写同值常量）。
const FAVORITE_PRESS_MS = 180
const FAVORITE_BURST_MS = 220
const FAVORITE_BURST_DELAY_MS = 90
const FAVORITE_EASING = 'cubic-bezier(0.22, 1, 0.36, 1)'

function animateFavorite(button: HTMLButtonElement) {
  if (!isMotionEnabled()) {
    return
  }

  const icon = button.querySelector<SVGSVGElement>('.bookmark-icon')
  const bookmark = button.querySelector<HTMLElement>('.bookmark')

  // 收藏反馈：书签先压缩再回弹（不越过原尺寸），光圈紧接着扩散。
  // 原实现光圈要等 300ms 才出现，总长 600ms，点击后有明显的「慢半拍」。
  icon?.animate([
    { transform: 'scaleY(1)' },
    { transform: 'scaleY(0.7)', offset: 0.5 },
    { transform: 'scaleY(1)' },
  ], {
    duration: FAVORITE_PRESS_MS,
    easing: FAVORITE_EASING,
  })

  const circleSize = getComputedStyle(button).getPropertyValue('--icon-circle-size').trim() || '35px'
  bookmark?.animate([
    { width: '0px', height: '0px', opacity: 0, transform: 'translate(-50%, -50%)' },
    { width: circleSize, height: circleSize, opacity: 1, transform: 'translate(-50%, -50%)', offset: 0.9 },
    { opacity: 0, transform: 'translate(-50%, -50%)' },
  ], {
    duration: FAVORITE_BURST_MS,
    delay: FAVORITE_BURST_DELAY_MS,
    easing: FAVORITE_EASING,
    fill: 'forwards',
    pseudoElement: '::before',
  })
  bookmark?.animate([
    { transform: 'translate(-50%, -50%) scale(0)', opacity: 0 },
    { transform: 'translate(-50%, -50%) scale(0.8)', opacity: 1, offset: 0.4 },
    { transform: 'translate(-50%, -50%) scale(0.8)', opacity: 0 },
  ], {
    duration: FAVORITE_BURST_MS,
    delay: FAVORITE_BURST_DELAY_MS,
    easing: FAVORITE_EASING,
    fill: 'forwards',
    pseudoElement: '::after',
  })
}

function toggleHistoryFavorite(item: ArchiveSearchHistoryItem, event: MouseEvent) {
  if (!item.favorite) {
    animateFavorite(event.currentTarget as HTMLButtonElement)
  }
  searchHistory.value = toggleArchiveSearchHistoryFavorite(item.key)
}

function openAllHistory() {
  historyVisible.value = false
  historyStatus.value = 'success'
  allHistoryVisible.value = true
}

function attachHistoryListeners() {
  if (historyListenersAttached) {
    return
  }
  window.addEventListener(ARCHIVE_SEARCH_HISTORY_UPDATED_EVENT, handleHistoryUpdated)
  window.addEventListener('storage', handleStorage)
  historyListenersAttached = true
}

function detachHistoryListeners() {
  if (!historyListenersAttached) {
    return
  }
  window.removeEventListener(ARCHIVE_SEARCH_HISTORY_UPDATED_EVENT, handleHistoryUpdated)
  window.removeEventListener('storage', handleStorage)
  historyListenersAttached = false
}

async function syncHistoryAccess() {
  const generation = ++historyGeneration
  historyIncomplete.value = false
  searchHistory.value = []
  historyVisible.value = false
  allHistoryVisible.value = false
  // Invalidate old memory immediately; login persists auth storage later in the same tick.
  readArchiveSearchHistory()
  if (externalAccess.value) {
    detachHistoryListeners()
    searchHistory.value = []
    historyVisible.value = false
    allHistoryVisible.value = false
    return
  }

  attachHistoryListeners()
  await nextTick()
  if (generation !== historyGeneration || externalAccess.value) { return }
  searchHistory.value = readArchiveSearchHistory()
  historyIncomplete.value = isArchiveSearchHistoryIncomplete()
  const revision = historyRevision
  const history = await loadArchiveSearchHistory()
  if (generation === historyGeneration && revision === historyRevision && !externalAccess.value) {
    searchHistory.value = history
    historyIncomplete.value = isArchiveSearchHistoryIncomplete()
  }
}

watch([externalAccess, () => userStore.token, () => userStore.isSessionVerified, () => userStore.profile.id, () => userStore.sessionEpoch, () => hasPermission('record:read')], () => { void syncHistoryAccess() }, { immediate: true, flush: 'sync' })

onUnmounted(() => {
  historyGeneration++
  detachHistoryListeners()
})

defineExpose({ openAllHistory })
</script>

<template>
  <header class="archive-header">
    <div class="archive-heading" :class="{ 'archive-heading--external': externalAccess }">
      <div class="archive-title" :class="{ 'archive-title--lookup': props.lookupPresentation && !externalAccess }">
        <span v-if="props.lookupPresentation && !externalAccess" class="archive-title__icon" aria-hidden="true">
          <FaIcon name="i-lucide:folder-search" />
        </span>
        <div class="archive-title__copy">
          <div class="archive-title__heading">
            <h2>住院病案</h2>
            <MrrInfoTip v-if="!props.canRefresh && !externalAccess" label="查询规则" :content="ARCHIVE_SEARCH_RULES" placement="bottom" />
          </div>
          <p v-if="props.lookupPresentation && !externalAccess">
            按编号或身份信息查找病案影像
          </p>
        </div>
        <span v-if="accessModeLabel" class="access-mode-label">{{ accessModeLabel }}</span>
      </div>
      <div class="heading-actions">
        <el-button v-if="props.canLookupNext && !externalAccess" class="archive-heading-action" text size="small" :icon="FolderSearch" :disabled="props.switching" aria-label="查下一份" title="查下一份，选中病案号" @click="emit('nextLookup')" />
        <el-button v-if="props.canRefresh" class="archive-heading-action" text size="small" :icon="Refresh" :loading="props.loading && !props.switching" :disabled="props.switching" aria-label="刷新" :title="externalAccess ? '重新读取当前病案' : '重新读取病案并清空勾选'" @click="emit('refresh')" />
        <template v-if="!externalAccess">
          <el-popover
            v-if="props.showHistoryTrigger"
            v-model:visible="historyVisible"
            placement="bottom-end"
            trigger="click"
            width="min(380px, calc(100vw - 24px))"
          >
            <template #reference>
              <el-button class="archive-heading-action" text size="small" :icon="Clock" aria-label="最近查询" :title="`最近查询（${successfulHistory.length} 条成功查询）`" :aria-expanded="historyVisible" @keydown.esc="historyVisible = false" />
            </template>

            <div class="history-panel">
              <div class="history-header">
                <div class="history-heading-copy">
                  <strong>搜索记录</strong>
                  <span>{{ successfulHistory.length }} 条成功查询</span>
                </div>
                <div class="history-actions">
                  <el-button v-if="searchHistory.length" text size="small" aria-label="查看全部搜索记录" @click="openAllHistory">
                    查看全部
                  </el-button>
                </div>
              </div>

              <p v-if="historyIncomplete" role="status" class="history-read-notice">
                读取范围受限，仅显示部分近期记录。
              </p>
              <div v-if="displayedSuccessfulHistory.length" class="history-groups">
                <section class="history-group">
                  <div class="history-group-heading">
                    <span>最近查询</span>
                    <span>最多显示 {{ ARCHIVE_SEARCH_HISTORY_DISPLAY_LIMIT }} 条</span>
                  </div>
                  <div class="history-list">
                    <div v-for="item in displayedSuccessfulHistory" :key="item.key" class="history-item">
                      <button class="history-main" type="button" @click="selectHistory(item)">
                        <span class="history-main-content">
                          <span class="history-primary">{{ item.bah ? `病案号 ${item.bah}` : `上架号 ${item.sjh}` }}</span>
                          <span class="history-secondary">上架号 {{ item.sjh || '-' }} · {{ item.imageCount }} 张影像 · 查询 {{ item.queryCount }} 次</span>
                        </span>
                        <span class="history-main-trailing">
                          <time :datetime="new Date(item.searchedAt).toISOString()">{{ formatHistoryTime(item.searchedAt) }}</time>
                        </span>
                      </button>
                      <button
                        type="button"
                        class="history-favorite-button"
                        :class="{ 'is-favorite': item.favorite }"
                        :aria-pressed="item.favorite"
                        :aria-label="`${item.favorite ? '取消收藏' : '收藏'}${item.bah ? `病案号 ${item.bah}` : `上架号 ${item.sjh}`}`"
                        @click.stop="toggleHistoryFavorite(item, $event)"
                      >
                        <span class="bookmark" aria-hidden="true">
                          <svg class="bookmark-icon" viewBox="0 0 32 32" focusable="false">
                            <path d="M27 4v27a1 1 0 0 1-1.625.781L16 24.281l-9.375 7.5A1 1 0 0 1 5 31V4a4 4 0 0 1 4-4h14a4 4 0 0 1 4 4z" />
                          </svg>
                        </span>
                      </button>
                    </div>
                  </div>
                </section>
              </div>
              <AppEmpty v-else size="compact" icon="i-lucide:history" :description="historyIncomplete ? '当前读取范围内无成功查询记录' : '暂无成功查询记录'" />
            </div>
          </el-popover>

          <MrrDialog v-model="allHistoryVisible" title="查询记录" align-center width="560px" :destroy-on-close="false" :footer="false">
            <div class="history-dialog-content">
              <div class="history-dialog-header">
                <div class="history-filter-actions" role="group" aria-label="筛选搜索记录">
                  <button
                    type="button"
                    class="history-filter-button"
                    :class="{ 'is-active': historyStatus === 'success' }"
                    :aria-pressed="historyStatus === 'success'"
                    @click="historyStatus = 'success'"
                  >
                    <CircleCheck :size="14" aria-hidden="true" />
                    <span>成功查询</span><span class="history-filter-count">{{ successfulHistory.length }}</span>
                  </button>
                  <button
                    type="button"
                    class="history-filter-button"
                    :class="{ 'is-active': historyStatus === 'failure' }"
                    :aria-pressed="historyStatus === 'failure'"
                    @click="historyStatus = 'failure'"
                  >
                    <CircleX :size="14" aria-hidden="true" />
                    <span>失败查询</span><span class="history-filter-count">{{ failedHistory.length }}</span>
                  </button>
                  <button
                    type="button"
                    class="history-filter-button"
                    :class="{ 'is-active': historyStatus === 'favorite' }"
                    :aria-pressed="historyStatus === 'favorite'"
                    @click="historyStatus = 'favorite'"
                  >
                    <span>收藏病案</span><span class="history-filter-count">{{ favoriteHistory.length }}</span>
                  </button>
                </div>
              </div>
              <p v-if="historyIncomplete" role="status" class="history-read-notice">
                读取范围受限，仅显示部分近期记录。
              </p>
              <div class="history-dialog-results">
                <div v-if="activeHistory.length" :key="historyStatus" class="history-list history-dialog-list">
                  <div v-for="item in activeHistory" :key="item.key" class="history-item">
                    <button class="history-main" type="button" @click="selectHistory(item)">
                      <span class="history-main-content">
                        <span class="history-primary">{{ item.bah ? `病案号 ${item.bah}` : `上架号 ${item.sjh}` }}</span>
                        <span v-if="item.status === 'success'" class="history-secondary">上架号 {{ item.sjh || '-' }} · {{ item.imageCount }} 张影像 · 查询 {{ item.queryCount }} 次</span>
                        <span v-else class="history-secondary">{{ item.failureReason }}</span>
                      </span>
                      <span class="history-main-trailing">
                        <span v-if="item.status === 'failure'" class="history-status">查询失败</span>
                        <time :datetime="new Date(item.searchedAt).toISOString()">{{ formatHistoryTime(item.searchedAt) }}</time>
                      </span>
                    </button>
                    <button
                      type="button"
                      class="history-favorite-button"
                      :class="{ 'is-favorite': item.favorite }"
                      :aria-pressed="item.favorite"
                      :aria-label="`${item.favorite ? '取消收藏' : '收藏'}${item.bah ? `病案号 ${item.bah}` : `上架号 ${item.sjh}`}`"
                      @click.stop="toggleHistoryFavorite(item, $event)"
                    >
                      <span class="bookmark" aria-hidden="true">
                        <svg class="bookmark-icon" viewBox="0 0 32 32" focusable="false">
                          <path d="M27 4v27a1 1 0 0 1-1.625.781L16 24.281l-9.375 7.5A1 1 0 0 1 5 31V4a4 4 0 0 1 4-4h14a4 4 0 0 1 4 4z" />
                        </svg>
                      </span>
                    </button>
                  </div>
                </div>
                <AppEmpty
                  v-else
                  :key="historyStatus"
                  size="compact"
                  :icon="historyStatus === 'favorite' ? 'i-lucide:bookmark' : 'i-lucide:history'"
                  :description="historyIncomplete ? '当前读取范围内无对应记录' : historyStatus === 'success' ? '暂无成功查询记录' : historyStatus === 'failure' ? '暂无失败查询记录' : '暂无收藏病案'"
                />
              </div>
            </div>
          </MrrDialog>
        </template>
        <el-button class="archive-heading-action" text size="small" :icon="Settings" aria-label="更多显示设置" title="病案阅读设置" @click="openReadingSettings()" />
        <span v-if="props.switching" class="archive-image-position" aria-hidden="true">— / — 张</span>
        <span v-else-if="props.imageTotal > 0 && !props.loading" class="archive-image-position">
          <input
            v-if="editingPosition"
            ref="positionInput"
            v-model="positionDraft"
            class="archive-position-input"
            type="text"
            inputmode="numeric"
            autocomplete="off"
            :style="{ width: `${Math.max(1, String(props.imageTotal).length) + 0.5}ch` }"
            aria-label="前往影像序号"
            :aria-invalid="positionInvalid"
            :title="`请输入 1–${props.imageTotal} 的整数`"
            @keydown.enter.prevent.stop="submitPosition"
            @keydown.esc.prevent.stop="cancelPosition(true)"
            @blur="cancelPosition()"
          >
          <button
            v-else
            ref="positionButton"
            type="button"
            class="archive-position-button"
            aria-label="编辑当前影像序号"
            :title="`第 ${props.imageIndex + 1} 张，点击输入序号`"
            @click="editPosition"
          >{{ props.imageIndex + 1 }}</button>
          <span aria-live="polite"> / {{ props.imageTotal }} 张</span>
        </span>
      </div>
    </div>
  </header>
</template>

<style scoped>
.archive-header {
  display: grid;
  gap: var(--mrr-space-3);
  padding: 2px;
}

.archive-heading,
.heading-actions {
  display: flex;
  align-items: center;
}

.archive-heading {
  flex-wrap: wrap;
  gap: 4px 8px;
  justify-content: space-between;
  padding: 2px;
}

.heading-actions {
  flex: none;
  flex-wrap: wrap;
  gap: 2px;
  max-width: 100%;
  margin-inline-start: auto;
}

.archive-heading--external,
.archive-heading--external .heading-actions {
  flex-wrap: nowrap;
  white-space: nowrap;
}

.archive-heading--external .archive-title {
  min-width: 0;
}

.heading-actions > :deep(.archive-heading-action.el-button) {
  box-sizing: border-box;
  flex: 0 0 28px;
  width: 28px;
  height: 28px;
  padding: 0;
  margin: 0;
  color: var(--mrr-muted-foreground);
  border-radius: var(--mrr-control-radius);
}

.heading-actions > :deep(.archive-heading-action.el-button:hover),
.heading-actions > :deep(.archive-heading-action.el-button[aria-expanded="true"]) {
  color: var(--mrr-card-foreground);
  background: var(--mrr-navigation-rail-hover);
}

.heading-actions > :deep(.archive-heading-action .el-icon) {
  font-size: 16px;
}

.heading-actions > :deep(.archive-heading-action:focus-visible) {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.archive-image-position {
  flex: none;
  margin-inline-start: var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
  white-space: nowrap;
}

.archive-position-button,
.archive-position-input {
  box-sizing: content-box;
  padding: 0;
  font: inherit;
  font-variant-numeric: inherit;
  color: inherit;
  text-align: center;
  background: transparent;
  border: 0;
  border-radius: 2px;
}

.archive-position-button {
  cursor: text;
}

.archive-position-button:hover {
  color: var(--color-primary);
}

.archive-position-button:focus-visible,
.archive-position-input:focus {
  outline: 1px solid var(--mrr-ring);
  outline-offset: 2px;
}

.archive-position-input[aria-invalid="true"] {
  outline-color: var(--el-color-danger);
}

.history-read-notice {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.history-panel {
  display: grid;
  gap: 8px;
}

.history-header,
.history-item {
  display: flex;
  align-items: center;
}

.history-header {
  gap: 12px;
  justify-content: space-between;
  padding: 0 2px 8px;
  border-bottom: 1px solid var(--divider);
}

.history-heading-copy {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.history-heading-copy strong {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
}

.history-heading-copy > span {
  font-size: 11px;
  color: var(--text-secondary);
}

.history-actions {
  display: flex;
  flex: none;
  gap: 4px;
}

.history-list {
  display: grid;
  gap: 4px;
}

.history-groups {
  display: grid;
  gap: var(--mrr-space-2);
  max-height: min(420px, calc(100vh - 180px));
  padding-right: 3px;
  overflow: hidden auto;
  overscroll-behavior: contain;
}

.history-group-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px var(--mrr-space-2);
  font-size: 11px;
  font-weight: 600;
  color: var(--text-secondary);
}

.history-dialog-list {
  max-height: min(56vh, 520px);
  padding-right: 4px;
  overflow: hidden auto;
  overscroll-behavior: contain;
}

.history-filter-actions {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 3px;
  width: 100%;
  padding: 3px;
  background: var(--surface-muted);
  border-radius: var(--mrr-radius-md);
}

.history-dialog-header {
  display: grid;
  gap: var(--mrr-space-3);
  width: 100%;
}

.history-dialog-content {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.history-dialog-results {
  min-height: 144px;
}

.history-dialog-results :deep(.app-empty) {
  min-height: 144px;
  animation: none;
}

.history-dialog-results :deep(.app-empty-icon) {
  animation: none;
}

.history-filter-button {
  display: flex;
  gap: 5px;
  align-items: center;
  justify-content: center;
  min-width: 0;
  height: var(--mrr-control-height);
  min-height: var(--mrr-control-height);
  padding: 0 5px;
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  color: var(--text-secondary);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-sm);
  transition:
    color var(--mrr-motion-feedback) var(--mrr-ease-out),
    background-color var(--mrr-motion-feedback) var(--mrr-ease-out),
    box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.history-filter-button:hover {
  color: var(--text-primary);
}

.history-filter-button.is-active {
  color: var(--mrr-tone-primary-ink);
  background: var(--el-bg-color);
  box-shadow: 0 1px 2px rgb(0 0 0 / 8%);
}

.history-filter-button:focus-visible {
  outline: 2px solid var(--el-color-primary-light-5);
  outline-offset: 1px;
}

.history-filter-count {
  min-width: 18px;
  padding: 1px 5px;
  font-size: 11px;
  line-height: 16px;
  color: inherit;
  text-align: center;
  background: var(--surface-muted);
  border-radius: var(--mrr-radius-pill);
}

.history-filter-button.is-active .history-filter-count {
  background: var(--mrr-tone-primary-soft);
}

.history-status {
  flex: none;
  padding: 2px var(--mrr-space-2);
  font-size: 10px;
  font-weight: 600;
  color: var(--mrr-tone-danger-ink);
  background: var(--mrr-tone-danger-soft);
  border-radius: var(--mrr-radius-sm);
}

.history-item {
  gap: var(--mrr-space-2);
  padding: 5px 4px;
  border-radius: var(--mrr-radius-md);
  transition: background-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.history-item:hover {
  background: var(--surface-muted);
}

.history-favorite-button {
  --icon-size: 18px;
  --icon-secondary-color: var(--text-secondary);
  --icon-hover-color: var(--text-primary);
  --icon-primary-color: gold;
  --icon-circle-border: 1px solid var(--icon-primary-color);
  --icon-circle-size: 35px;

  position: relative;
  display: grid;
  flex: 0 0 var(--mrr-control-height);
  place-items: center;
  width: var(--mrr-control-height);
  height: var(--mrr-control-height);
  padding: 0;
  color: inherit;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 50%;
}

.history-favorite-button:focus-visible {
  outline: 2px solid var(--el-color-primary-light-5);
  outline-offset: 1px;
}

.bookmark {
  position: relative;
  display: grid;
  place-items: center;
  width: var(--icon-size);
  height: var(--icon-size);
  overflow: visible;
}

.bookmark-icon {
  width: var(--icon-size);
  height: var(--icon-size);
  fill: var(--icon-secondary-color);
  transform-origin: top;
  transition: fill var(--mrr-motion-feedback) var(--mrr-ease-out), transform var(--mrr-motion-move) var(--mrr-ease-out);
}

.bookmark::after {
  position: absolute;
  /* stylelint-disable-next-line declaration-block-no-redundant-longhand-properties -- Chrome 86 does not support inset. */
  top: 50%;
  right: auto;
  bottom: auto;
  left: 50%;
  width: 10px;
  height: 10px;
  margin: 0;
  content: "";
  border-radius: 50%;
  box-shadow:
    0 30px 0 -4px var(--icon-primary-color),
    30px 0 0 -4px var(--icon-primary-color),
    0 -30px 0 -4px var(--icon-primary-color),
    -30px 0 0 -4px var(--icon-primary-color),
    -22px 22px 0 -4px var(--icon-primary-color),
    -22px -22px 0 -4px var(--icon-primary-color),
    22px -22px 0 -4px var(--icon-primary-color),
    22px 22px 0 -4px var(--icon-primary-color);
  opacity: 0;
  transform: translate(-50%, -50%) scale(0);
}

.bookmark::before {
  position: absolute;
  /* stylelint-disable-next-line declaration-block-no-redundant-longhand-properties -- Chrome 86 does not support inset. */
  top: 50%;
  right: auto;
  bottom: auto;
  left: 50%;
  width: 0;
  height: 0;
  margin: 0;
  content: "";
  border: var(--icon-circle-border);
  border-radius: 50%;
  opacity: 0;
  transform: translate(-50%, -50%);
}

.history-favorite-button:hover .bookmark-icon {
  fill: var(--icon-hover-color);
}

.history-favorite-button:active .bookmark-icon {
  transform: var(--mrr-motion-decor, scale(0.86));
}

.history-favorite-button.is-favorite .bookmark-icon {
  fill: var(--icon-primary-color);
}

.history-main {
  display: grid;
  flex: 1;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 4px 12px;
  align-items: center;
  min-width: 0;
  padding: 5px var(--mrr-space-2);
  font: inherit;
  color: inherit;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-sm);
}

.history-main-content {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.history-main-trailing {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  align-self: center;
  justify-content: flex-end;
}

.history-main:focus-visible {
  outline: 2px solid var(--el-color-primary-light-5);
  outline-offset: 1px;
}

.history-primary,
.history-secondary,
.history-main time {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.history-primary {
  min-width: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary);
}

.history-secondary,
.history-main time {
  font-size: 11px;
  color: var(--text-secondary);
}

.history-secondary {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.archive-title {
  display: flex;
  gap: 8px;
  align-items: center;
}

.archive-title h2 {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--text-primary);
  letter-spacing: -0.5px;
}

/* 查询入口的标题强调业务身份，阅读状态不引入额外高度。 */
.archive-title--lookup {
  gap: var(--mrr-space-3);
}

.archive-title__icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 40px;
  height: 40px;
  font-size: var(--mrr-font-size-title-compact);
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  border-radius: var(--mrr-radius-lg);
}

.archive-title__copy {
  min-width: 0;
}

.archive-title__heading {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.archive-title--lookup h2 {
  font-size: var(--mrr-font-size-title-compact);
  font-weight: 650;
}

.archive-title__copy p {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.access-mode-label {
  padding: 2px var(--mrr-space-2);
  font-size: 12px;
  line-height: 1.4;
  color: var(--mrr-tone-primary-ink);
  background: var(--el-color-primary-light-9);
  border: 1px solid var(--el-color-primary-light-5);
  border-radius: var(--mrr-radius-pill);
}
</style>
