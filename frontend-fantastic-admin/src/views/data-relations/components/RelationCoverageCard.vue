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
  if (!coverageIncluded) { return { label: '遗留关联' } }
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
  <MrrSectionCard class="relation-card">
    <div class="relation-card__header">
      <div>
        <strong>{{ relation.label }}</strong>
        <code>{{ relation.tableName }}</code>
      </div>
      <MrrStatusTag v-if="coverageDisplay.percentage == null && relation.status !== 'LEGACY'" label="未知" tone="neutral" />
      <MrrStatusTag v-else :label="relationStatusLabel(relation.status)" :title="relation.status" :tone="relationTagType(relation.status)" />
    </div>
    <p>{{ relation.relation }}</p>
    <div class="coverage-row">
      <strong>{{ coverageDisplay.label }}</strong>
      <span v-if="relation.estimated && coverageDisplay.percentage != null">非空率估算，未核实孤立或冲突</span>
    </div>
    <el-progress
      v-if="coverageDisplay.percentage != null"
      :percentage="coverageDisplay.percentage"
      :stroke-width="8"
      :show-text="false"
    />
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
    <small class="relation-card__provenance">来源：{{ relation.source }} · 统计时间：{{ formatDateTime(relation.analyzedAt) }}</small>
  </MrrSectionCard>
</template>

<style scoped>
.relation-card__header,
.coverage-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.relation-card__header > div {
  display: grid;
  flex: 1 1 auto;
  gap: var(--mrr-space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}

.relation-card code {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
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
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 96px), 1fr));
  gap: var(--mrr-space-3);
  padding: var(--mrr-space-2) 0;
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
