<script setup lang="ts">
import type { OperationsDiagnosticRun } from '@/api/modules/operations'
import AppEmpty from '@/components/AppEmpty/index.vue'
import MrrMetricCard from '@/components/MrrMetricCard/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'

defineProps<{
  run?: OperationsDiagnosticRun
  canManage: boolean
  running: boolean
  overviewLoading: boolean
}>()

const emit = defineEmits<{
  run: []
  navigate: [path: string]
}>()
</script>

<template>
  <div class="toolbar-row">
    <span>执行数据库、迁移、存储、备份、运行时、任务和错误检查，并给出处理入口。</span>
    <el-button v-if="canManage" type="primary" :loading="running" :disabled="overviewLoading" @click="emit('run')">
      {{ run ? '重新体检' : '开始全面体检' }}
    </el-button>
  </div>
  <AppEmpty
    v-if="!run"
    :icon="canManage ? 'i-lucide:stethoscope' : 'i-lucide:lock'"
    :description="canManage ? '点击“开始全面体检”执行实时检查' : '执行体检需要运维管理权限'"
  />
  <template v-else>
    <section class="mrr-metric-grid mrr-metric-grid--four metric-row">
      <MrrMetricCard icon="i-lucide:clipboard-check" label="检查总数" :value="run.summary.total" />
      <MrrMetricCard icon="i-lucide:circle-check" label="通过" value-tone="success" :value="run.summary.passed" />
      <MrrMetricCard icon="i-lucide:circle-x" label="严重故障" value-tone="danger" :value="run.summary.critical" />
      <MrrMetricCard icon="i-lucide:triangle-alert" label="警告" value-tone="warning" :value="run.summary.warnings" />
    </section>
    <div class="diagnostic-list">
      <MrrSectionCard
        v-for="check in run.checks"
        :key="check.code"
        class="check-card"
        :class="check.passed ? 'check-card--passed' : check.severity === 'CRITICAL' ? 'check-card--critical' : 'check-card--warning'"
      >
        <div class="check-row">
          <div class="check-copy">
            <div class="check-title-line">
              <strong>{{ check.name }}</strong>
              <code>{{ check.code }}</code>
            </div>
            <p>{{ check.message }}</p>
            <div v-if="!check.passed" class="suggestion-box">
              <strong>处理建议</strong>
              <span>{{ check.suggestion }}</span>
            </div>
          </div>
          <div class="check-actions">
            <MrrStatusTag :tone="check.passed ? 'success' : check.severity === 'CRITICAL' ? 'danger' : 'warning'" :label="check.passed ? '通过' : check.severity" />
            <el-button v-if="!check.passed && check.actionPath" size="small" @click="emit('navigate', check.actionPath)">
              {{ check.actionLabel }}
            </el-button>
          </div>
        </div>
        <details v-if="Object.keys(check.details || {}).length" class="details-panel">
          <summary>查看检测详情</summary>
          <pre class="detail-json">{{ JSON.stringify(check.details, null, 2) }}</pre>
        </details>
      </MrrSectionCard>
    </div>
  </template>
</template>

<style scoped>
.toolbar-row,
.check-row,
.check-title-line {
  display: flex;
  align-items: center;
}

.toolbar-row,
.check-row {
  justify-content: space-between;
}

.check-title-line {
  gap: var(--mrr-space-2);
}

.toolbar-row,
.check-copy > p {
  color: var(--mrr-muted-foreground);
}

.check-copy > p {
  margin: var(--mrr-space-1) 0 0;
}

.toolbar-row {
  gap: var(--mrr-space-4);
  margin-bottom: var(--mrr-space-3);
}

.metric-row {
  margin-top: var(--mrr-space-4);
}

.diagnostic-list {
  display: grid;
  gap: var(--mrr-space-3);
  margin-top: var(--mrr-space-4);
}

/*
 * 左侧状态条按检查结果着色：原来所有检查都是同一条灰边，几十项检查里要逐张看标签才知道哪项失败。
 * 状态仍由右侧文字标签表达，色条只是辅助扫读（DESIGN.md §1：状态不只靠颜色）。宽度与本页其他强调条一致取 3px。
 */
.mrr-section-card.check-card {
  border-left: 3px solid var(--mrr-border-strong);
}

.mrr-section-card.check-card--passed {
  border-left-color: var(--mrr-tone-success);
}

.mrr-section-card.check-card--warning {
  border-left-color: var(--mrr-tone-warning);
}

.mrr-section-card.check-card--critical {
  border-left-color: var(--mrr-tone-danger);
}

.check-copy {
  flex: 1;
  min-width: 0;
}

.check-title-line code {
  padding: 2px var(--mrr-space-2);
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
  background: var(--mrr-muted);
  border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px));
}

.check-actions {
  display: grid;
  flex: 0 0 auto;
  gap: var(--mrr-space-2);
  justify-items: end;
}

.suggestion-box {
  display: grid;
  gap: var(--mrr-space-1);
  padding: var(--mrr-space-2) var(--mrr-space-3);
  margin-top: var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.details-panel {
  margin-top: var(--mrr-space-3);
}

.details-panel summary {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-primary);
  cursor: pointer;
}

.detail-json {
  max-height: 240px;
  padding: var(--mrr-space-3);
  margin: var(--mrr-space-2) 0 0;
  overflow: auto;
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-regular);
  word-break: break-all;
  white-space: pre-wrap;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

@media (max-width: 760px) {
  .toolbar-row,
  .check-row {
    flex-direction: column;
    align-items: flex-start;
  }

  .check-actions {
    grid-auto-flow: column;
    justify-content: space-between;
    justify-items: stretch;
    width: 100%;
  }
}
</style>
