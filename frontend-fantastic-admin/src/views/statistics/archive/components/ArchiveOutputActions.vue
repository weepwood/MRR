<script setup lang="ts">
import type { ArchiveExportControl } from '../utils/export-presentation'
import { ElMessage } from 'element-plus'
import { ChevronRight, FileText as Document, Download, LockKeyhole, Printer } from 'lucide-vue-next'
import { computed, ref } from 'vue'
import { actionDialog } from '@/ui/components/ActionDialog'
import { archiveDownloadLabel, isExportActive, isJobRunning, pdfCompactLabel, pdfExportLabel, resolveExportButtonType } from '../utils/export-presentation'
import ArchiveOutputNotices from './ArchiveOutputNotices.vue'

const props = defineProps<{
  compact?: boolean
  wall?: boolean
  internal: boolean
  selectedCount: number
  printing: boolean
  pending: boolean
  changed: boolean
  blocked: boolean
  whole: ArchiveExportControl
  zip: ArchiveExportControl
  pdf: ArchiveExportControl
}>()
const emit = defineEmits<{ print: [], review: [], restore: [] }>()
const reviewTrigger = ref<HTMLButtonElement>()
const tasks = computed(() => [props.whole, props.zip, props.pdf])
const active = computed(() => tasks.value.filter(isExportActive))
const finished = computed(() => tasks.value.filter(item => !isExportActive(item) && (
  item.job?.status === 'FAILED' || item.job?.status === 'EXPIRED' || (item.job?.status === 'SUCCESS' && item.job.expiresAt)
)))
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

function adjustSelection() {
  // 减到打印上限时提示会消失，弹窗关闭后应回到常驻的已选按钮。
  reviewTrigger.value?.focus({ preventScroll: true })
  emit('review')
}

function unavailable(item: ArchiveExportControl) {
  // 有未提交输入时仍允许停止旧任务，但不能生成、恢复或交付文件。
  return Boolean(item.disabledReason) || item.busy || (!isJobRunning(item.job) && (props.blocked || (item.requiresSelection && !props.selectedCount)))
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
    <ArchiveOutputNotices
      :wall="wall" :pending="internal && pending" :changed="internal && changed"
      :compact="compact" :finished="finished"
      :active="active" :blocked="blocked" :selected-count="selectedCount"
      @restore="emit('restore')" @review="adjustSelection"
    />
    <div v-if="internal" class="archive-selection-actions" role="group" :aria-label="`对已选 ${selectedCount} 张影像的操作`">
      <button
        ref="reviewTrigger"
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
        :icon="zip.disabledReason ? LockKeyhole : zip.job ? undefined : Download" :loading="zip.busy" :disabled="unavailable(zip)"
        :aria-label="zipLabel" :title="zip.disabledReason || zipLabel" @click="activate(zip)"
      >
        {{ zip.busy ? 'ZIP' : zipShortLabel }}
      </el-button>
      <el-button
        :icon="Printer" :auto-insert-space="false" :loading="printing" :disabled="!selectedCount || blocked"
        :aria-label="printLabel" :title="printLabel" @click="emit('print')"
      >
        打印
      </el-button>
      <el-button
        :type="resolveExportButtonType(pdf.job, '') || undefined"
        :icon="pdf.disabledReason ? LockKeyhole : pdf.job ? undefined : Document" :loading="pdf.busy" :disabled="unavailable(pdf)"
        :aria-label="pdfLabel" :title="pdf.disabledReason || pdfLabel" @click="activate(pdf)"
      >
        {{ pdf.busy ? 'PDF' : pdfCompactLabel(pdf.job) }}
      </el-button>
    </div>
    <el-button
      class="archive-download-all" :type="resolveExportButtonType(whole.job, '') || undefined"
      :icon="whole.disabledReason ? LockKeyhole : Download" :loading="whole.busy" :disabled="unavailable(whole)"
      :aria-label="wholeLabel" :title="whole.disabledReason || wholeLabel" @click="activate(whole)"
    >
      {{ wholeLabel }}
    </el-button>
  </div>
</template>

<style scoped>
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
.archive-selection-actions :deep(.el-button) {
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

/* 由平铺工具条统一分配列，避免提示、选页与整档下载互相挤压。 */
.archive-wall-toolbar-actions {
  display: contents;
}

.archive-wall-toolbar-actions .archive-selection-actions {
  display: grid;
  grid-template-columns: auto repeat(3, minmax(0, 1fr));
}

.archive-wall-toolbar-actions .archive-selection-actions :deep(.el-button) {
  min-width: 0;
  margin: 0;
}

@media (min-width: 1101px) {
  .archive-wall-toolbar-actions .archive-selection-actions {
    grid-template-columns: minmax(106px, auto) repeat(3, 72px);
  }

  .archive-wall-toolbar-actions .archive-download-all {
    min-width: 144px;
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

@media (max-width: 360px) {
  .archive-selection-actions {
    --mrr-button-icon-gap: var(--mrr-space-1);

    gap: var(--mrr-space-1);
  }

  .archive-wall-toolbar-actions .archive-selection-actions :deep(.el-button) {
    padding-inline: 2px;
  }

  .archive-wall-selected-count {
    gap: 0;
    padding-inline: var(--mrr-space-1);
  }
}
</style>
