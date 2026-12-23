<script setup lang="ts">
/* eslint-disable vue/singleline-html-element-content-newline */
import type { ImageAuditAnalytics } from '@/api/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import type { MrrLineSeries } from '@/types/chart'
import { useMediaQuery } from '@vueuse/core'
import { computed } from 'vue'
import { MrrBarChart, MrrChartCard, MrrHorizontalBarChart, MrrLineChart } from '@/components/charts'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { mrrChartColorToken } from '@/config/chart-theme'
import { formatNumber } from '@/utils/display-format'
import { actionLabel, targetLabel } from '../audit-display'

defineOptions({ name: 'AuditAnalytics' })

const props = withDefaults(defineProps<{
  analytics: ImageAuditAnalytics
  loading?: boolean
}>(), { loading: false })

const emit = defineEmits<{
  exportUser: [username: string]
  exportTarget: [target: string]
}>()

const compact = useMediaQuery('(max-width: 520px)')
const userActions: MrrTableAction[] = [{
  key: 'export-user',
  label: '导出访问明细',
  icon: 'i-lucide:download',
  tone: 'primary',
  placement: 'inline',
}]
const targetActions: MrrTableAction[] = [{
  key: 'export-target',
  label: '导出访问人员',
  icon: 'i-lucide:download',
  tone: 'success',
  placement: 'inline',
}]
const {
  maxInlineActions,
  actionColumnWidth,
} = useTableActionLayout(1, 1)

const topTargets = computed(() => props.analytics.topTargets ?? [])
const maxUserCount = computed(() => Math.max(1, ...props.analytics.topUsers.map(item => item.count)))
const maxTargetCount = computed(() => Math.max(1, ...topTargets.value.map(item => item.count)))
const abnormalRate = computed(() => props.analytics.totalAccesses
  ? props.analytics.abnormalAccesses / props.analytics.totalAccesses * 100
  : 0)
const distribution = computed(() => props.analytics.actionDistribution.map(({ label, count }) => ({
  label: actionLabel(label),
  count,
})))
const trendCategories = computed(() => props.analytics.trend.map(item => formatDate(item.date)))
const trendSeries = computed<MrrLineSeries[]>(() => [{
  name: '访问次数',
  data: props.analytics.trend.map(item => item.count),
  color: mrrChartColorToken('primary'),
  area: true,
  smooth: true,
}])

function formatDate(value: string) {
  const parts = value.split('-')
  return parts.length === 3 ? `${parts[1]}-${parts[2]}` : value
}

function handleUserAction(action: string, username: string) {
  if (action === 'export-user') {
    emit('exportUser', username)
  }
}

function handleTargetAction(action: string, target: string) {
  if (action === 'export-target') {
    emit('exportTarget', target)
  }
}
</script>

<template>
  <section class="analytics-shell" :aria-busy="loading">
    <section class="mrr-metric-grid mrr-metric-grid--five mrr-metric-grid--mobile-compact">
      <MrrMetricCard
        label="访问用户数"
        icon="i-lucide:user-round"
        :value="loading ? '—' : formatNumber(analytics.uniqueUsers)"
      />
      <MrrMetricCard
        label="访问目标数"
        icon="i-lucide:files"
        :value="loading ? '—' : formatNumber(analytics.uniqueTargets)"
      />
      <MrrMetricCard
        label="访问次数"
        icon="i-lucide:chart-no-axes-combined"
        :value="loading ? '—' : formatNumber(analytics.totalAccesses)"
      />
      <MrrMetricCard
        label="异常访问告警"
        icon="i-lucide:triangle-alert"
        tone="danger"
        :value="loading ? '—' : formatNumber(analytics.abnormalAccesses)"
        :suffix="loading ? '' : `${abnormalRate.toFixed(1)}%`"
      />
      <MrrMetricCard
        label="平均响应耗时"
        icon="i-lucide:timer"
        tone="slate"
        :value="loading ? '—' : formatNumber(analytics.averageDurationMs, 1)"
        suffix="ms"
      />
    </section>

    <div class="ranking-grid">
      <MrrSectionCard class="ranking-card" title="按用户查看">
        <template #actions>
          <el-tag type="info" effect="plain">可导出</el-tag>
        </template>
        <el-table :data="analytics.topUsers" stripe :max-height="226" table-layout="fixed">
          <el-table-column v-if="!compact" type="index" label="排名" width="54" />
          <el-table-column prop="label" label="用户" min-width="80" show-overflow-tooltip />
          <el-table-column label="访问次数" min-width="82">
            <template #default="{ row }">
              <div class="count-cell"><div class="bar-track"><span :style="{ width: `${row.count / maxUserCount * 100}%` }" /></div><b>{{ formatNumber(row.count) }}</b></div>
            </template>
          </el-table-column>
          <el-table-column label="操作" :width="actionColumnWidth" align="center">
            <template #default="{ row }">
              <MrrTableActions
                :actions="userActions"
                :max-inline="maxInlineActions"
                @select="handleUserAction($event, row.label)"
              />
            </template>
          </el-table-column>
        </el-table>
      </MrrSectionCard>

      <MrrSectionCard class="ranking-card" title="按访问目标查看" description="脱敏目标仅显示摘要前八位，导出按完整目标匹配。">
        <template #actions>
          <el-tag type="success" effect="plain">可导出</el-tag>
        </template>
        <el-table :data="topTargets" stripe :max-height="226" table-layout="fixed">
          <el-table-column v-if="!compact" type="index" label="排名" width="54" />
          <el-table-column prop="label" label="访问目标" min-width="96" show-overflow-tooltip>
            <template #default="{ row }">{{ targetLabel(row.label) }}</template>
          </el-table-column>
          <el-table-column label="访问次数" min-width="82">
            <template #default="{ row }">
              <div class="count-cell"><div class="bar-track bar-track--teal"><span :style="{ width: `${row.count / maxTargetCount * 100}%` }" /></div><b>{{ formatNumber(row.count) }}</b></div>
            </template>
          </el-table-column>
          <el-table-column label="操作" :width="actionColumnWidth" align="center">
            <template #default="{ row }">
              <span v-if="!row.label?.trim() || row.label.includes('[REDACTED]')" title="脱敏标记无法唯一确定访问目标">无法区分</span>
              <MrrTableActions
                v-else
                :actions="targetActions"
                :max-inline="maxInlineActions"
                @select="handleTargetAction($event, row.label)"
              />
            </template>
          </el-table-column>
        </el-table>
      </MrrSectionCard>
    </div>

    <div class="trend-grid">
      <MrrChartCard title="每日访问次数" description="按访问日期统计，最多显示最近 14 个有记录的日期。" :loading="loading" :empty="!analytics.trend.length" empty-description="暂无趋势数据">
        <component :is="trendCategories.length === 1 ? MrrBarChart : MrrLineChart" :categories="trendCategories" :series="trendSeries" y-axis-name="访问次数" unit="次" :show-legend="false" :height="250" />
      </MrrChartCard>
      <MrrChartCard title="访问类型分布" :loading="loading" :empty="!distribution.some(item => item.count > 0)" empty-description="暂无访问记录">
        <MrrHorizontalBarChart :data="distribution" unit="次" :show-rank="false" :height="250" />
      </MrrChartCard>
    </div>
  </section>
</template>

<style scoped>
/* stylelint-disable @stylistic/selector-list-comma-newline-after, order/properties-order, at-rule-empty-line-before, media-feature-range-notation */
.analytics-shell { display: grid; min-width: 0; gap: var(--mrr-space-4); }
.ranking-grid, .trend-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); }

/* 排行卡与下方图表卡共用 MrrSectionCard 标题样式，保持同一字号与留白。 */
.ranking-card { min-width: 0; }
.ranking-card :deep(.mrr-section-card__header) { flex-flow: row wrap; align-items: center; }
.ranking-card :deep(.mrr-section-card__actions) { width: auto; }
.count-cell { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: var(--mrr-space-3); align-items: center; }
.count-cell b { font-variant-numeric: tabular-nums; text-align: right; }
.bar-track { height: 6px; overflow: hidden; background: var(--el-fill-color-light); border-radius: var(--mrr-radius-pill); }
.bar-track span { display: block; height: 100%; background: var(--color-primary); border-radius: inherit; }
.bar-track--teal span { background: var(--mrr-tone-teal); }
@media (max-width: 1160px) and (min-width: 901px), (max-width: 520px) {
  .bar-track { display: none; }
  .count-cell { display: block; text-align: right; }
}

@media (max-width: 900px) { .ranking-grid, .trend-grid { grid-template-columns: 1fr; } }

@media (max-width: 600px) {
  .analytics-shell .mrr-metric-grid--five {
    gap: var(--mrr-space-2);
  }

  .analytics-shell .mrr-metric-grid--five :deep(.mrr-metric-card .el-card__body) {
    grid-template-columns: auto minmax(0, 1fr);
    align-items: center;
  }
}
</style>
