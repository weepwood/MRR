<script setup lang="ts">
import type { MigrationJob } from '@/api/modules/oss'
import { computed } from 'vue'
import { formatFileSize } from '../migration-file-size'
import { migrationPerformance } from '../migration-performance'
import MigrationStageMetrics from './MigrationStageMetrics.vue'

const props = defineProps<{ job: MigrationJob }>()
const performance = computed(() => migrationPerformance(props.job))
</script>

<template>
  <div class="auto-performance-grid" aria-label="迁移效率">
    <div><span>平均成功处理速度</span><strong>{{ performance.imagesPerSecond == null ? '—' : `${performance.imagesPerSecond.toFixed(2)} 张/s` }}</strong></div>
    <div><span>平均成功处理吞吐</span><strong>{{ performance.bytesPerSecond == null ? '—' : `${(performance.bytesPerSecond / 1048576).toFixed(2)} MB/s` }}</strong></div>
    <div><span>成功处理数据量</span><strong>{{ job.processedBytes == null ? '—' : job.processedBytes === 0 ? '0 B' : formatFileSize(job.processedBytes) }}</strong></div>
    <div><span>有效处理时长</span><strong>{{ performance.activeDuration }}</strong></div>
    <div><span>当前病案预计剩余</span><strong>{{ performance.estimatedRemaining }}</strong></div>
    <div><span>单本图片并发上限</span><strong>{{ job.imageConcurrency == null ? '—' : job.imageConcurrency > 1 ? `${job.imageConcurrency} 张` : '串行（1 张）' }}</strong></div>
    <div><span>领取速率上限</span><strong>{{ job.maxImagesPerSecond == null ? '—' : job.maxImagesPerSecond ? `${job.maxImagesPerSecond} 张/s` : '不限速' }}</strong></div>
  </div>
  <p class="performance-note">
    平均值按有效处理墙钟时间计算（含领取和限速等待，不含人工暂停和延迟重试等待）。处理数据量含校验复用的对象，并非实际网络流量；剩余时间仅估算当前病案。
  </p>
  <MigrationStageMetrics :job="job" />
</template>

<style scoped>
.auto-performance-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 140px), 1fr)); gap: var(--mrr-space-3, 12px); margin-top: var(--mrr-space-3, 12px); }
.auto-performance-grid > div { display: flex; flex-direction: column; gap: var(--mrr-space-1, 4px); padding: var(--mrr-space-3, 12px); background: var(--mrr-muted); border-radius: var(--mrr-radius-md); }

.auto-performance-grid span,
.performance-note { font-size: var(--mrr-font-size-xs, 12px); color: var(--mrr-muted-foreground); }
.auto-performance-grid strong { font-size: var(--mrr-font-size-lg, 18px); font-weight: 600; font-variant-numeric: tabular-nums; }
.performance-note { margin: var(--mrr-space-2, 8px) 0; line-height: 1.6; }
</style>
