<script setup lang="ts">
import type { ArchiveExportControl } from '../utils/export-presentation'
import { CircleAlert, CirclePause, Clock3, FileDown, Info, TriangleAlert, Undo2 } from 'lucide-vue-next'
import { computed } from 'vue'
import { ARCHIVE_PRINT_MAX_IMAGES } from '@/utils/archive-export-budget'
import { exportProgress } from '../utils/export-presentation'

const props = defineProps<{
  compact?: boolean
  finished: ArchiveExportControl[]
  wall?: boolean
  pending: boolean
  changed: boolean
  active: ArchiveExportControl[]
  blocked: boolean
  selectedCount: number
}>()
defineEmits<{ restore: [], review: [] }>()

const selectionBusy = computed(() => props.active.some(item => item.requiresSelection))
const overLimit = computed(() => props.selectedCount > ARCHIVE_PRINT_MAX_IMAGES)

function finalStatus(item: ArchiveExportControl) {
  if (item.job?.status === 'FAILED') { return '生成失败，请重新导出' }
  if (item.job?.status === 'EXPIRED') { return '任务已过期，请重新导出' }
  const until = new Date(item.job?.expiresAt ?? '')
  if (Number.isNaN(until.getTime())) { return '已生成' }
  const pad = (value: number) => String(value).padStart(2, '0')
  return `有效至 ${pad(until.getMonth() + 1)}-${pad(until.getDate())} ${pad(until.getHours())}:${pad(until.getMinutes())}`
}

function retryProgress(event: MouseEvent, item: ArchiveExportControl) {
  if (!item.issue?.retryable) { return }
  // 重查按钮可能立即消失，先把该按钮的焦点交给同一任务的状态。
  const button = event.currentTarget
  if (button instanceof HTMLElement && document.activeElement === button) {
    button.parentElement?.querySelector<HTMLElement>('[role="status"]')?.focus({ preventScroll: true })
  }
  void item.retryStatus(item.issue.id)
}
</script>

<template>
  <div
    v-if="pending || changed || active.length || finished.length || overLimit"
    class="output-notices" :class="{ 'is-wall': wall, 'is-compact': compact }"
  >
    <div v-if="pending || changed" class="notice-row archive-lookup-notice" :class="pending ? 'is-info' : 'is-warning'">
      <component :is="pending ? Clock3 : CircleAlert" :size="16" aria-hidden="true" />
      <span role="status">{{ pending ? '正在核对病案，完成后可选页和导出' : '仍显示上次结果，请重新查询' }}</span>
      <button v-if="!pending" type="button" class="restore-lookup" @click="$emit('restore')">
        <Undo2 :size="14" aria-hidden="true" />恢复条件
      </button>
    </div>
    <div v-for="item in active" :key="item.name" class="notice-row export-state">
      <CirclePause v-if="item.issue && !item.issue.checking" class="interrupted" :size="16" aria-hidden="true" />
      <FileDown v-else :size="16" aria-hidden="true" />
      <span role="status" tabindex="-1">{{ item.name }} · {{ exportProgress(item) }}</span>
      <button
        v-if="item.issue?.retryable" type="button" class="retry-progress"
        :disabled="blocked || item.busy" :aria-label="`重新查询${item.name}进度`"
        @click="retryProgress($event, item)"
      >
        重新查询进度
      </button>
    </div>
    <div v-for="item in finished" :key="item.name" class="notice-row export-result" :class="item.job?.status === 'SUCCESS' ? 'is-info' : 'is-warning'">
      <Clock3 v-if="item.job?.status === 'SUCCESS'" :size="16" aria-hidden="true" />
      <CircleAlert v-else :size="16" aria-hidden="true" />
      <span role="status">{{ item.name }} · {{ finalStatus(item) }}</span>
    </div>
    <div v-if="selectionBusy" class="notice-row is-warning" role="status">
      <TriangleAlert :size="16" aria-hidden="true" />
      <span>修改选页将停止本次导出</span>
    </div>
    <div v-if="overLimit" class="notice-row is-info archive-selection-notice" role="status">
      <Info :size="16" aria-hidden="true" />
      <span>每次最多打印 <strong>{{ ARCHIVE_PRINT_MAX_IMAGES }} 张</strong></span>
      <button type="button" class="review-limit" aria-haspopup="dialog" :disabled="pending" @click="$emit('review')">
        调整选页
      </button>
    </div>
  </div>
</template>

<style scoped>
.output-notices {
  display: flex;
  flex-wrap: wrap;
  grid-column: 1 / -1;
  min-width: 0;
  max-width: 100%;
  overflow: hidden;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  line-height: 1.5;
  color: var(--mrr-foreground);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.notice-row {
  box-sizing: border-box;
  display: flex;
  flex: 1 0 100%;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: 100%;
  min-height: var(--mrr-space-6);
  padding: 2px var(--mrr-space-2);
}

.output-notices:not(.is-wall) .notice-row:only-child {
  padding-block: var(--mrr-space-1);
}

.notice-row > svg {
  flex: none;
}

.notice-row > span {
  flex: 1;
  overflow-wrap: anywhere;
}

.is-info,
.export-state > svg {
  color: var(--mrr-tone-info-ink);
}

.is-warning,
.export-state > .interrupted {
  color: var(--mrr-tone-warning-ink);
}

.is-info:only-child {
  background: var(--mrr-tone-info-soft);
}

.archive-lookup-notice.is-warning {
  background: var(--mrr-tone-warning-soft);
}

.notice-row button {
  display: inline-flex;
  flex: none;
  gap: var(--mrr-space-1);
  align-items: center;
  min-height: var(--mrr-space-6);
  padding: 0 var(--mrr-space-1);
  font-weight: 600;
  color: inherit;
  white-space: nowrap;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-tone-warning-border);
  border-radius: var(--mrr-radius-sm);
}

.notice-row .retry-progress,
.notice-row .review-limit {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-tone-primary-soft);
  border-color: transparent;
}

.notice-row button:enabled:hover {
  border-color: currentcolor;
}

.notice-row button:focus-visible {
  outline: 2px solid var(--mrr-ring);
}

.notice-row button:disabled {
  color: var(--mrr-muted-foreground);
  cursor: not-allowed;
  background: var(--mrr-control-bg-disabled);
}

.output-notices.is-wall {
  order: -1;
}

.is-wall .export-state {
  min-height: calc(var(--mrr-space-6) + var(--mrr-space-1));
}

@media (min-width: 601px) {
  .is-wall .notice-row {
    flex: 0 1 auto;
  }

  .is-wall .archive-selection-notice:only-child {
    flex-grow: 1;
  }

  /* 进度和重查按钮共用同一格，逐个恢复时旁边的操作不移位。 */
  .is-wall .export-state {
    flex-basis: 23em;
  }
}

.output-notices.is-compact .notice-row {
  gap: var(--mrr-space-1);
  min-height: 20px;
  padding-block: 0;
}

.is-compact:not(.is-wall) .export-state,
.is-compact:not(.is-wall) .export-result {
  flex: 1 1 auto;
}

.is-compact .export-state > svg:not(.interrupted),
.is-compact .export-result.is-info > svg {
  display: none;
}
</style>
