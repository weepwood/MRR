<script setup lang="ts">
import type { MigrationJob } from '@/api/modules/oss'
import { computed } from 'vue'
import { formatStageBytes, formatStageDuration, stageMetrics } from '../stage-metrics'

const props = defineProps<{ job: MigrationJob }>()
const metrics = computed(() => stageMetrics(props.job))
</script>

<template>
  <details class="stage-details">
    <summary>分阶段性能观测</summary>
    <div v-if="metrics" class="stage-content">
      <p class="stage-note">
        已观测 {{ metrics.observed.toLocaleString('zh-CN') }} 次图片处理<span v-if="metrics.largest"> · 最大已观测耗时：{{ metrics.largest }}</span>
      </p>
      <p v-if="!metrics.completeCoverage" class="stage-note">
        历史任务升级或异常恢复可能缺少部分观测；以下仅统计已采集数据。
      </p>
      <div v-for="row in metrics.rows" :key="row.label" class="stage-row">
        <div><span>{{ row.label }}</span><strong>{{ formatStageDuration(row.ms) }} · {{ row.share.toFixed(1) }}%</strong></div>
        <div class="stage-track" aria-hidden="true">
          <span :style="{ width: `${row.share}%` }" />
        </div>
      </div>
      <div class="stage-payload">
        <div v-for="item in metrics.payloads" :key="item.label">
          <span>{{ item.label }}</span><strong>{{ formatStageBytes(item.bytes) }}</strong>
        </div>
      </div>
      <p class="stage-note">
        各阶段占比按已观测阶段累计耗时之和计算；并发图片的耗时可能重叠，不等于任务墙钟时间。源读取包含临时文件写入和摘要计算；PUT 调用耗时包含写入后的强制回读及条件碰撞核对；新版确认写入量仅在回读通过后累计，旧任务沿用历史统计口径。图片数据库处理含领取、结果确认及日志，不含调度查询。载荷为应用层统计，不是网卡流量；请求失败、SDK 重试及丢失回执的实际传输量未知。复用不等于新增写入。
      </p>
    </div>
    <p v-else class="stage-note empty-stage">
      暂无分阶段观测数据。旧任务没有观测记录，开始处理后将按已确认的检查点更新。
    </p>
  </details>
</template>

<style scoped>
.stage-details { padding: var(--mrr-space-3, 12px); border: 1px solid var(--el-border-color-lighter); border-radius: var(--mrr-radius-md, 8px); }
.stage-details summary { font-size: 13px; font-weight: 500; color: var(--el-text-color-primary); cursor: pointer; }
.stage-content { display: grid; gap: var(--mrr-space-3, 12px); padding-top: var(--mrr-space-3, 12px); }
.stage-note { margin: 0; font-size: 12px; line-height: 1.6; color: var(--el-text-color-secondary); }
.empty-stage { margin-top: 8px; }
.stage-row { display: grid; gap: 5px; }
.stage-row > div:first-child { display: flex; gap: 8px; justify-content: space-between; font-size: 12px; }

.stage-row strong,
.stage-payload strong { font-weight: 500; font-variant-numeric: tabular-nums; }
.stage-track { height: 5px; overflow: hidden; background: var(--el-fill-color); border-radius: 4px; }
.stage-track span { display: block; height: 100%; background: var(--el-color-primary); border-radius: 4px; }
.stage-payload { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; padding-block: 8px; border-top: 1px solid var(--el-border-color-lighter); }
.stage-payload > div { display: grid; gap: 4px; }
.stage-payload span { font-size: 12px; color: var(--el-text-color-secondary); }
</style>
