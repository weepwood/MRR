<script setup lang="ts">
import type { OperationAlert, OperationReport } from '@/api/modules/logs'
import { computed } from 'vue'
import AppEmpty from '@/components/AppEmpty/index.vue'

const props = defineProps<{
  report: OperationReport
  alerts: boolean
  disabled: boolean
}>()
const emit = defineEmits<{
  investigate: [item: OperationAlert]
  day: [date: string]
  action: [action: string]
  locate: [id: string]
}>()
const names = { QUERY: '短时集中查询', DOWNLOAD: '频繁下载', DENIED: '连续访问被拒' }
const rules = computed(() => props.report.alerts.rules)
const analysis = computed(() => props.report.analysis)
const peak = computed(() => Math.max(...analysis.value.hours.map(row => row.count)))
const dailyPeak = computed(() => Math.max(...analysis.value.days.map(row => row.amount), 1))
</script>

<template>
  <section v-if="alerts" class="audit-insights" aria-label="预警明细">
    <strong>5 分钟滚动窗口 · 同一账号</strong>
    <div class="rule-list">
      <span>查询 ≥ {{ rules.queries }} 次</span>
      <span>下载 ≥ {{ rules.downloads }} 次</span>
      <span>连续拒绝 ≥ {{ rules.denied }} 次</span>
    </div>
    <p>按所选账号和时间计算，每类展示峰值。仅计已响应的查询和下载。拒绝按全部可识别请求的顺序判断。预警需人工核查。</p>
    <p v-if="report.alerts.hasMore" role="status">
      仅列出最近 20 组，请缩短时间或指定账号。
    </p>
    <AppEmpty v-if="!report.alerts.items.length" description="当前账号和时段内未发现达到阈值的记录" />
    <article v-for="item in report.alerts.items" :key="`${item.username}:${item.rule}`" class="alert-item">
      <div>
        <strong>{{ names[item.rule] }} · {{ item.amount }} 次</strong>
        <div>{{ item.username }}</div>
      </div>
      <div>
        <span>{{ item.firstTime }} 至 {{ item.lastTime }}</span>
        <div v-if="item.requestId">
          <el-button link type="primary" @click="emit('locate', item.requestId)">
            峰值请求 {{ item.requestId }}
          </el-button>
        </div>
      </div>
      <el-button :disabled="disabled" @click="emit('investigate', item)">
        核查时段
      </el-button>
    </article>
  </section>
  <section v-else class="audit-insights" aria-label="行为分析明细">
    <div class="rule-list">
      <span>导出请求 <b>{{ analysis.exports }}</b></span>
      <span>下载请求 <b>{{ analysis.downloads }}</b></span>
      <span>有变更的请求 <b>{{ analysis.changes }}</b></span>
    </div>
    <p>统计整个筛选范围，含被拒和未通过的请求。直接导出下载同时计入两项，分段下载可产生多次请求。</p>
    <AppEmpty v-if="!report.total" description="当前筛选条件下没有可分析的记录" />
    <template v-else>
      <strong>每日趋势</strong>
      <button v-for="day in analysis.days" :key="day.date" type="button" class="activity-day" :disabled="disabled" @click="emit('day', day.date)">
        <span>{{ day.date }}</span>
        <span class="track"><i :style="{ width: `${100 * day.amount / dailyPeak}%` }" /></span>
        <span>{{ day.amount }} 次 · 导出 {{ day.exports }} · 下载 {{ day.downloads }}</span>
      </button>
      <strong>活跃时段</strong>
      <p>按服务器时间汇总同一小时的请求数，最活跃的时段已加粗。</p>
      <div class="hour-grid">
        <div v-for="h in analysis.hours" :key="h.value" class="activity-hour" :class="{ peak: h.count === peak }">
          <span>{{ h.value }} 时</span>
          <b>{{ h.count }}</b>
        </div>
      </div>
      <strong>常用操作</strong>
      <div class="actions">
        <el-button v-for="item in report.actions" :key="item.value" link type="primary" :disabled="disabled" @click="emit('action', item.value)">
          {{ report.labels[item.value] }} · {{ item.count }}
        </el-button>
      </div>
    </template>
  </section>
</template>

<style scoped>
.audit-insights {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

p {
  margin: 0;
  color: var(--mrr-muted-foreground);
}

.actions,
.rule-list,
.alert-item {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
}

.rule-list,
.alert-item {
  padding: var(--mrr-space-3);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.alert-item {
  justify-content: space-between;
  border-inline-start: 3px solid var(--el-color-warning);
}

.alert-item > div {
  min-width: 0;
}

.activity-day {
  display: grid;
  grid-template-columns: 100px minmax(0, 1fr) minmax(210px, auto);
  gap: var(--mrr-space-2);
  align-items: center;
  color: var(--el-color-primary);
  text-align: start;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.activity-day:disabled {
  cursor: default;
  opacity: 0.65;
}

.activity-day:hover,
.peak {
  font-weight: 700;
  background: var(--el-color-primary-light-9);
}

.track,
.track i {
  display: block;
  height: 10px;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.track i {
  background: var(--el-color-primary);
}

.hour-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(74px, 1fr));
  gap: var(--mrr-space-1);
}

.activity-hour {
  padding: var(--mrr-space-1);
  text-align: center;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.activity-hour b { display: block; }

.peak {
  color: var(--el-color-primary);
  border-color: currentcolor;
}

@media (max-width: 640px) {
  .activity-day {
    grid-template-columns: 1fr;
  }
}
</style>
