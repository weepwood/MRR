<script setup lang="ts">
import type { IntegritySummary } from '@/api/modules/operations'
import MrrMetricCard from '@/components/MrrMetricCard/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { formatDateTime as formatTime } from '@/utils/display-format'
import { tableSequenceColumn } from '@/utils/table-sequence'

defineProps<{ integrity?: IntegritySummary, loading: boolean, failed: boolean }>()
const emit = defineEmits<{ refresh: [] }>()

function formatPercent(value: number | null, total: number) {
  if (total === 0) { return '无样本' }
  if (value == null || !Number.isSafeInteger(total) || total < 0) { return '未取得' }
  return Number.isFinite(value) && value >= 0 && value <= 1 ? `${(value * 100).toFixed(2)}%` : '未取得'
}

function formatNumber(value: number) {
  return Number.isFinite(value) && value >= 0 ? value.toLocaleString('zh-CN') : '未取得'
}
</script>

<template>
  <div class="integrity-panel" :aria-busy="loading">
    <div class="integrity-toolbar">
      <span>指标基于后台生成的最近一次完整性快照，避免每次打开页面扫描大表。</span>
      <el-button :loading="loading" @click="emit('refresh')">
        刷新
      </el-button>
    </div>
    <el-alert v-if="failed" title="完整性快照读取失败" type="error" :closable="false" show-icon />
    <el-alert v-else-if="integrity && integrity.status !== 'READY'" title="完整性快照尚未就绪或检查失败，不能判断为无异常" type="warning" :closable="false" />
    <template v-else-if="integrity?.status === 'READY'">
      <section aria-label="完整性样本指标" class="mrr-metric-grid mrr-metric-grid--three">
        <MrrMetricCard icon="i-lucide:file-check" label="样本 archive_id 非空率" :value="formatPercent(integrity.archiveCoverage, integrity.totalActiveScans)" />
        <MrrMetricCard icon="i-lucide:cloud" label="样本 OSS 地址非空率" :value="formatPercent(integrity.ossCoverage, integrity.totalActiveScans)" />
        <MrrMetricCard icon="i-lucide:file-question" label="样本缺失上架号" :value="formatNumber(integrity.missingSjh)" />
        <MrrMetricCard icon="i-lucide:unlink" label="样本断链记录" value-tone="danger" :value="formatNumber(integrity.brokenLinks)" />
        <MrrMetricCard icon="i-lucide:files" label="重复病案组" value-tone="danger" :value="formatNumber(integrity.duplicateArchiveGroups)" />
        <MrrMetricCard icon="i-lucide:images" label="样本有效扫描图片" :value="formatNumber(integrity.totalActiveScans)" :note="integrity.sampleScope" />
      </section>
      <MrrSectionCard title="各业务表关联情况" :description="`快照时间 ${formatTime(integrity.generatedAt)}`">
        <el-table :data="integrity.tables" border>
          <el-table-column v-bind="tableSequenceColumn()" />
          <el-table-column prop="table" label="数据表" min-width="180" />
          <el-table-column prop="total" label="统计范围内总数" min-width="130" />
          <el-table-column prop="linked" label="已填关联 ID" min-width="130" />
          <el-table-column prop="unlinked" label="缺少关联 ID" min-width="130" />
          <el-table-column label="关联 ID 非空率" min-width="130">
            <template #default="scope">
              {{ formatPercent(scope.row.coverage, scope.row.total) }}
            </template>
          </el-table-column>
        </el-table>
      </MrrSectionCard>
    </template>
  </div>
</template>

<style scoped>
.integrity-panel {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
}

.integrity-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}
</style>
