<script setup lang="ts">
import type { RelationCoverage } from '@/api/modules/data-relations'
import { computed } from 'vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { formatNumber, formatPercent } from '../relation-format'

const props = defineProps<{ relation: RelationCoverage }>()
const coverageDisplay = computed(() => {
  const { source, coverageIncluded, coverage } = props.relation
  if (source === 'STATISTICS_UNAVAILABLE') { return { label: '统计不可用' } }
  if (source === 'PATIENT_LINK_NOT_MEASURED') { return { label: '待核实' } }
  if (source === 'POSTGRES_STATISTICS' && props.relation.totalCount === 0) { return { label: '无样本' } }
  if (!coverageIncluded && source !== 'PATIENT_ARCHIVE_ESTIMATE') { return { label: '遗留关联' } }
  if (coverage == null || !Number.isFinite(coverage) || coverage < 0 || coverage > 100) {
    return { label: '未知' }
  }
  return { label: formatPercent(coverage), percentage: coverage }
})

function relationTagType(status: RelationCoverage['status']) {
  if (status === 'UNKNOWN') { return 'neutral' }
  if (status === 'HEALTHY') { return 'success' }
  if (status === 'WARNING' || status === 'LEGACY') { return 'warning' }
  return 'danger'
}

function relationStatusLabel(status: RelationCoverage['status']) {
  return { HEALTHY: '高覆盖', WARNING: '警告', CRITICAL: '严重', LEGACY: '遗留关联', UNKNOWN: '未知' }[status] ?? status
}
</script>

<template>
  <MrrSectionCard
    class="relation-card"
    :title="relation.label"
    :description="`数据表 ${relation.tableName} · ${relation.relation} · 来源 ${relation.source}`"
  >
    <template #actions>
      <MrrStatusTag v-if="relation.source === 'PATIENT_ARCHIVE_ESTIMATE' && coverageDisplay.percentage != null" label="估算" tone="neutral" />
      <MrrStatusTag v-else-if="coverageDisplay.percentage == null && relation.status !== 'LEGACY'" label="未知" tone="neutral" />
      <MrrStatusTag v-else :label="relationStatusLabel(relation.status)" :title="relation.status" :tone="relationTagType(relation.status)" />
    </template>
    <div class="coverage-row">
      <strong>{{ coverageDisplay.label }}</strong>
      <el-progress
        v-if="coverageDisplay.percentage != null"
        :percentage="coverageDisplay.percentage"
        :stroke-width="6"
        :show-text="false"
      />
    </div>
    <p v-if="relation.estimated && coverageDisplay.percentage != null">
      非空率估算，未核实孤立或冲突
    </p>
    <p v-else-if="relation.source === 'PATIENT_LINK_NOT_MEASURED'">
      患者关联尚未统计
    </p>
    <dl>
      <div>
        <dt>总数</dt>
        <dd>{{ formatNumber(relation.totalCount) }}</dd>
      </div>
      <div>
        <dt>关联键非空</dt>
        <dd>{{ formatNumber(relation.linkedCount) }}</dd>
      </div>
      <div>
        <dt>缺失</dt>
        <dd :class="{ 'relation-count--missing': Number(relation.missingCount) > 0 }">
          {{ formatNumber(relation.missingCount) }}
        </dd>
      </div>
    </dl>
    <small class="relation-card__provenance">统计时间 {{ formatDateTime(relation.analyzedAt) }}</small>
  </MrrSectionCard>
</template>

<style scoped>
.relation-card :deep(.mrr-section-card__header) {
  flex-flow: row wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.relation-card :deep(.mrr-section-card__actions) {
  flex: none;
  width: auto;
}

.coverage-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  min-width: 0;
}

.coverage-row :deep(.el-progress) {
  flex: 1;
  min-width: 0;
}

.relation-card p {
  margin: var(--mrr-space-2) 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.coverage-row strong {
  font-size: var(--mrr-font-size-metric);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
}

.relation-card dl {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--mrr-space-1);
  padding: var(--mrr-space-3) 0;
  margin: var(--mrr-space-2) 0;
  border-top: 1px solid var(--mrr-border);
  border-bottom: 1px solid var(--mrr-border);
}

.relation-count--missing {
  color: var(--mrr-tone-warning-ink);
}

.relation-card__provenance {
  display: block;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.relation-card dl div {
  display: grid;
  gap: var(--mrr-space-1);
}

.relation-card dt {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.relation-card dd {
  margin: 0;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
</style>
