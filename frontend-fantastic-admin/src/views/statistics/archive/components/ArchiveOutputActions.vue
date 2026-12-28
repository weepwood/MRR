<script setup lang="ts">
import type { ArchiveExportControl } from '../utils/export-presentation'
import { useMediaQuery } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { ChevronRight, FileText as Document, Download, Printer } from 'lucide-vue-next'
import { computed } from 'vue'
import { actionDialog } from '@/ui/components/ActionDialog'
import { archiveDownloadLabel, exportProgress, isExportActive, isJobRunning, pdfCompactLabel, pdfExportLabel, resolveExportButtonType } from '../utils/export-presentation'
import ArchiveLookupNotice from './ArchiveLookupNotice.vue'

const props = defineProps<{
  wall?: boolean
  internal: boolean
  selectedCount: number
  selectionNotice: string
  printing: boolean
  pending: boolean
  changed: boolean
  blocked: boolean
  whole: ArchiveExportControl
  zip: ArchiveExportControl
  pdf: ArchiveExportControl
}>()
const emit = defineEmits<{ print: [], review: [], restore: [] }>()
const narrow = useMediaQuery('(max-width: 720px)')
const wideWall = computed(() => props.wall && !narrow.value)
const active = computed(() => [props.whole, props.zip, props.pdf].filter(isExportActive))
const selectionBusy = computed(() => active.value.some(item => item.requiresSelection))
const printLabel = computed(() => `打印选中页面（${props.selectedCount}）`)
const wholeLabel = computed(() => archiveDownloadLabel(props.whole.job))
const pdfLabel = computed(() => pdfExportLabel(props.pdf.job, props.selectedCount))
const zipLabel = computed(() => {
  if (isJobRunning(props.zip.job)) { return '取消选中 ZIP' }
  return props.zip.job?.status === 'SUCCESS' ? '重新下载选中 ZIP' : `导出选中 ZIP（${props.selectedCount}）`
})
const zipShortLabel = computed(() => {
  if (isJobRunning(props.zip.job)) { return '取消 ZIP' }
  return props.zip.job?.status === 'SUCCESS' ? '下载 ZIP' : 'ZIP'
})

function unavailable(item: ArchiveExportControl) {
  // 有未提交输入时仍允许停止旧任务，但不能生成、恢复或交付文件。
  return item.busy || (!isJobRunning(item.job) && (props.blocked || (item.requiresSelection && !props.selectedCount)))
}

async function activate(item: ArchiveExportControl) {
  if (unavailable(item)) { return }
  const current = item.job
  try {
    if (current && isJobRunning(current)) {
      const expectedId = current.id
      try {
        await actionDialog.confirm(
          `确定取消${item.name}的后台生成任务吗？`,
          '取消导出任务',
          { confirmButtonText: '取消任务', cancelButtonText: '返回', type: 'warning' },
        )
      }
      catch { return }
      await item.cancel(expectedId)
    }
    else if (current?.status === 'SUCCESS') {
      await item.download()
    }
    else {
      if (current) { item.dismiss() }
      await item.start()
    }
  }
  catch (error: unknown) {
    ElMessage.error((error as { message?: string })?.message || `${item.name} 操作失败`)
  }
}
</script>

<template>
  <div :class="wall ? 'archive-wall-toolbar-actions' : 'archive-bottom-actions'">
    <ArchiveLookupNotice v-if="internal" :pending="pending" :changed="changed" @restore="emit('restore')" />
    <div v-if="active.length" class="export-progress">
      <div v-for="item in active" :key="item.name" class="export-state">
        <span role="status">
          {{ item.name }} · {{ exportProgress(item) }}
        </span>
        <el-button
          v-if="item.issue?.retryable"
          size="small" link type="primary"
          :disabled="blocked || item.busy"
          :aria-label="`重新查询${item.name}进度`"
          @click="item.retryStatus(item.issue.id)"
        >
          重新查询进度
        </el-button>
      </div>
      <span v-if="selectionBusy" role="status">修改选页将停止本次导出</span>
    </div>
    <span v-if="selectionNotice" class="archive-selection-notice" role="status">{{ selectionNotice }}</span>
    <div v-if="internal" class="archive-selection-actions" :class="{ 'is-compact': !wideWall }" role="group" :aria-label="`对已选 ${selectedCount} 张影像的操作`">
      <button
        type="button"
        class="selection-review-trigger"
        :class="wall ? 'archive-wall-selected-count' : 'archive-selection-count'"
        aria-live="polite"
        aria-haspopup="dialog"
        :disabled="!selectedCount || pending"
        :aria-label="`查看已选 ${selectedCount} 张影像`"
        @click="emit('review')"
      >
        <span>已选 <b>{{ selectedCount }}</b> 张</span>
        <ChevronRight :size="14" aria-hidden="true" />
      </button>
      <el-button
        :icon="wideWall || !zip.job ? Download : undefined" :loading="zip.busy" :disabled="unavailable(zip)"
        :aria-label="zipLabel" :title="zipLabel" @click="activate(zip)"
      >
        {{ wideWall ? zipLabel : zip.busy ? 'ZIP' : zipShortLabel }}
      </el-button>
      <el-button
        :icon="Printer" :auto-insert-space="false" :loading="printing" :disabled="!selectedCount || blocked"
        :aria-label="printLabel" :title="printLabel" @click="emit('print')"
      >
        {{ wideWall ? printLabel : '打印' }}
      </el-button>
      <el-button
        :type="resolveExportButtonType(pdf.job, '') || undefined"
        :icon="wideWall || !pdf.job ? Document : undefined" :loading="pdf.busy" :disabled="unavailable(pdf)"
        :aria-label="pdfLabel" :title="pdfLabel" @click="activate(pdf)"
      >
        {{ wideWall ? pdfLabel : pdf.busy ? 'PDF' : pdfCompactLabel(pdf.job) }}
      </el-button>
    </div>
    <el-button
      class="archive-download-all" :type="resolveExportButtonType(whole.job, '') || undefined"
      :icon="Download" :loading="whole.busy" :disabled="unavailable(whole)"
      :aria-label="wholeLabel" :title="wholeLabel" @click="activate(whole)"
    >
      {{ wholeLabel }}
    </el-button>
  </div>
</template>

<style scoped>
.archive-selection-notice {
  grid-column: 1 / -1;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-primary);
}

.selection-review-trigger {
  display: inline-flex;
  flex: none;
  gap: var(--mrr-space-1);
  align-items: center;
  justify-content: center;
  min-height: var(--mrr-control-height);
  padding-inline: var(--mrr-space-2) var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  color: var(--mrr-tone-primary-ink);
  white-space: nowrap;
  cursor: pointer;
  background: var(--mrr-tone-primary-soft);
  border: 1px solid var(--mrr-tone-primary-border);
  border-radius: var(--mrr-control-radius);
}

.selection-review-trigger b {
  font-size: var(--mrr-font-size-sm);
}

.selection-review-trigger:enabled:hover {
  border-color: currentcolor;
}

.selection-review-trigger:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.selection-review-trigger:disabled {
  color: var(--mrr-muted-foreground);
  cursor: default;
  background: var(--mrr-control-bg-disabled);
  border-color: var(--mrr-border);
}

.archive-bottom-actions {
  display: grid;
  flex: none;
  gap: var(--mrr-space-2);
  padding-top: var(--mrr-space-3);
  margin-top: auto;
}

.archive-selection-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

/* 保留计数与操作名称。取消、重新下载等较长文案放不下时，按钮整体换行。 */
.archive-selection-actions.is-compact :deep(.el-button) {
  flex: 1 1 0;
  min-width: max-content;
  padding-inline: var(--mrr-space-1);
}

.archive-bottom-actions .archive-download-all {
  width: 100%;
}

.archive-bottom-actions :deep(.el-button) {
  min-width: 0;
  margin: 0;
}

.archive-wall-toolbar-actions,
.export-progress,
.export-state {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: 100%;
}

.export-progress {
  grid-column: 1 / -1;
  gap: var(--mrr-space-1) var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-secondary);
}

.archive-bottom-actions .export-progress {
  display: grid;
}

.export-state {
  justify-content: space-between;
  color: var(--text-primary);
}

.export-state :deep(.el-button) {
  flex: none;
}

@media (min-width: 1101px) {
  .archive-wall-toolbar-actions {
    flex: 1 1 0;
    justify-content: flex-end;
  }

  .archive-wall-toolbar-actions .export-progress {
    gap: 0 var(--mrr-space-2);
    justify-content: flex-end;
  }

  .archive-bottom-actions {
    padding-top: var(--mrr-space-1);
  }
}

@media (min-width: 761px) and (max-width: 1100px) {
  .archive-bottom-actions {
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
    margin-top: 0;
  }
}

@media (max-width: 720px) {
  .archive-wall-toolbar-actions,
  .archive-wall-toolbar-actions .archive-selection-actions {
    flex-basis: 100%;
  }
}

@media (max-width: 360px) {
  .archive-selection-actions {
    --mrr-button-icon-gap: var(--mrr-space-1);

    gap: var(--mrr-space-1);
  }

  .archive-wall-selected-count {
    gap: 0;
    padding-inline: var(--mrr-space-1);
  }
}
</style>
