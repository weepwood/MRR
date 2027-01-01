<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { focusRetryResult } from '@/components/AppError/focus'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { formatIncidentRange, minuteLabel } from '@/features/monitoring/timeline'
import { formatDurationSeconds as formatDuration } from '@/utils/display-format'
import { usePublicStatus } from './use-public-status'

defineOptions({ name: 'PublicSystemStatusPage' })

const {
  homeHref,
  demoStatus,
  HISTORY_DAYS,
  summary,
  daily,
  selectedDate,
  loading,
  refreshing,
  summaryStale,
  dailyStale,
  incidentsStale,
  previousDay,
  nextDay,
  minuteStale,
  initialFailed,
  minuteLoading,
  minuteFailed,
  hoveredDay,
  tabDate,
  availability,
  hintX,
  hintY,
  previewDay,
  hideDay,
  leaveDay,
  dismissDay,
  detailDate,
  timeline,
  currentState,
  eventGroups,
  outages,
  lastSample,
  historyOpen,
  statusCopy,
  currentDurationText,
  formatDateTime,
  dailyTitle,
  selectDay,
  moveDay,
  refreshCurrentStatus,
} = usePublicStatus()

const detail = ref<HTMLElement>()
let eventDay: string | undefined

async function changeDay(date: string | null, event: MouseEvent) {
  const button = event.currentTarget as HTMLButtonElement
  void selectDay(date)
  await nextTick()
  // Chrome 可能等到下一次布局才把焦点从已禁用按钮移到 body。
  if (button.disabled && (document.activeElement === button || document.activeElement === document.body)) {
    detail.value?.focus()
  }
}

async function retryMinutes() {
  const date = detailDate.value
  await selectDay(selectedDate.value)
  await nextTick()
  if (date !== detailDate.value || minuteLoading.value) { return }
  focusRetryResult(detail.value?.querySelector<HTMLButtonElement>('.day-preview button') ?? detail.value)
}

function revealEventDay(date: string) {
  eventDay = date
  historyOpen.value = false
  void selectDay(date)
}

async function historyClosed() {
  const date = eventDay
  eventDay = undefined
  await nextTick()
  // 仅在明确跳转时改变弹窗默认的焦点归还位置。普通关闭仍回到历史入口。
  if (!date || historyOpen.value || date !== selectedDate.value) { return }
  if (document.activeElement === document.body || document.activeElement?.closest('.history-action')) {
    detail.value?.focus()
  }
}
</script>

<template>
  <main class="status-page">
    <div class="status-shell">
      <header class="status-header">
        <a class="brand" :href="homeHref" aria-label="返回 MRR">
          <span class="brand-mark"><i class="i-lucide:activity" aria-hidden="true" /></span>
          <strong>MRR</strong>
          <span class="brand-title">服务状态</span>
        </a>
        <el-button class="refresh-button mrr-button-flow" :auto-insert-space="false" :aria-disabled="refreshing || loading" :aria-busy="refreshing || loading" @click="refreshCurrentStatus(true)">
          <i class="i-lucide:refresh-cw" :class="{ spinning: refreshing }" aria-hidden="true" />
          刷新状态
        </el-button>
      </header>

      <p v-if="demoStatus" class="inline-warning">
        演示数据：以下状态为合成记录，不代表实际服务健康状况。
      </p>

      <section v-if="loading" class="state-panel loading-panel" aria-busy="true">
        <span class="loading-dot" />
        <div>
          <strong>正在读取运行历史</strong>
          <p>正在汇总最近 {{ HISTORY_DAYS }} 天的服务状态。</p>
        </div>
      </section>

      <section v-else-if="initialFailed" class="state-panel is-no-data" role="alert">
        <div class="state-copy">
          <h1><i class="i-lucide:circle-alert" aria-hidden="true" />暂时无法读取服务状态</h1>
          <p>请点击“刷新状态”重试。当前无法判断服务是否正常。</p>
        </div>
      </section>

      <template v-else>
        <section
          class="state-panel"
          :class="summaryStale ? 'is-stale' : `is-${currentState.toLowerCase().replace('_', '-')}`"
        >
          <div class="state-copy" aria-live="polite">
            <h1>
              <i v-if="summaryStale" class="i-lucide:clock" aria-hidden="true" />
              <i v-else-if="currentState === 'UP'" class="i-lucide:circle-check" aria-hidden="true" />
              <i v-else-if="currentState === 'DOWN'" class="i-lucide:triangle-alert" aria-hidden="true" />
              <i v-else class="i-lucide:clock" aria-hidden="true" />
              {{ statusCopy.title }}
            </h1>
            <p>{{ statusCopy.description }}</p>
            <div class="state-meta">
              <span>最近检查 <strong>{{ formatDateTime(summary?.lastCheckedAt) }}</strong></span>
              <span v-if="summary?.currentStatusSince && !summaryStale && currentState !== 'NO_DATA'">{{ currentDurationText }}</span>
            </div>
          </div>
        </section>

        <p v-if="summaryStale" class="inline-warning" role="alert">
          服务状态摘要刷新失败，显示上次检查结果。
        </p>

        <div class="service-panel">
          <section class="history-card" aria-label="运行历史">
            <div class="section-heading panel-heading">
              <h2>系统状态</h2>
              <span>最近 {{ HISTORY_DAYS }} 天</span>
              <div class="history-tools">
                <div class="legend" aria-label="状态图例">
                  <span><i class="up" />正常</span>
                  <span><i class="down" />异常</span>
                  <span><i class="no-data" />未采样</span>
                </div>
                <el-button class="history-action" text aria-haspopup="dialog" @click="historyOpen = true">
                  <i class="i-lucide:calendar-days" aria-hidden="true" />
                  {{ selectedDate ? '查看当天事件' : '查看历史事件' }}
                </el-button>
              </div>
            </div>
            <div class="history-body">
              <div class="section-heading">
                <h3>MRR 病案系统</h3>
                <div class="summary-card uptime">
                  <span>可用率</span><strong>{{ availability.uptime }}</strong>
                </div>
              </div>
              <div class="calendar">
                <p v-if="dailyStale" role="alert" class="inline-warning">
                  {{ daily.length ? '每日记录刷新失败，显示上次记录。' : '每日记录暂时无法读取，请刷新重试。' }}
                </p>
                <div v-if="daily.length" class="daily-track" role="group" aria-label="按方向键查看日期，回车筛选" @mouseleave="hideDay">
                  <button
                    v-for="(item, index) in daily"
                    :key="item.date"
                    type="button"
                    class="day-cell"
                    :class="[
                      `is-${item.status.toLowerCase().replace('_', '-')}`,
                      { 'is-selected': selectedDate === item.date },
                    ]"
                    :tabindex="tabDate === item.date ? 0 : -1"
                    :aria-label="dailyTitle(item)"
                    :aria-pressed="selectedDate === item.date"
                    @mouseenter="previewDay(item, $event)"
                    @pointerdown="previewDay(item, $event)"
                    @focus="previewDay(item, $event)"
                    @blur="leaveDay"
                    @keydown.esc="dismissDay(item.date)"
                    @keydown="moveDay($event, index)"
                    @click="selectDay(selectedDate === item.date ? null : item.date)"
                  />
                  <span
                    v-if="hoveredDay"
                    class="day-tooltip"
                    aria-hidden="true"
                    :style="{ '--hint-x': `${hintX}px`, 'bottom': `${hintY}px` }"
                  >{{ dailyTitle(hoveredDay) }}</span>
                </div>
                <p v-else-if="!dailyStale" class="no-records">
                  暂无每日记录
                </p>
                <div v-if="daily.length" class="track-labels">
                  <span>{{ daily.at(0)?.date ?? '—' }}</span>
                  <span>选择日期查看明细</span>
                  <span>{{ daily.at(-1)?.date ?? '—' }}</span>
                </div>
              </div>
              <div class="durations">
                <div class="summary-card">
                  <span>已监控</span><strong>{{ formatDuration(availability.monitored) }}</strong>
                </div>
                <div class="summary-card">
                  <span>累计异常</span><strong>{{ formatDuration(availability.downtime) }}</strong>
                </div>
              </div>
            </div>
          </section>

          <section ref="detail" class="day-detail mrr-focus-surface" tabindex="-1" aria-label="分时明细" :aria-busy="minuteLoading">
            <div class="section-heading">
              <h2>{{ detailDate }}<span class="date-context"> · {{ selectedDate ? '所选日期' : '今日' }}</span></h2>
              <div v-if="daily.length || selectedDate" class="date-controls" role="group" aria-label="切换分时日期">
                <el-button-group>
                  <el-button aria-label="前一天" :disabled="!previousDay" @click="previousDay && changeDay(previousDay, $event)">
                    <i class="i-lucide:chevron-left" aria-hidden="true" />
                  </el-button>
                  <el-button
                    :disabled="!selectedDate" :auto-insert-space="false" title="回到今天并清除日期筛选"
                    @click="changeDay(null, $event)"
                  >
                    今天
                  </el-button>
                  <el-button aria-label="后一天" :disabled="!nextDay" @click="nextDay && changeDay(nextDay, $event)">
                    <i class="i-lucide:chevron-right" aria-hidden="true" />
                  </el-button>
                </el-button-group>
              </div>
            </div>
            <p v-if="minuteLoading" role="status" class="no-records">
              正在读取当天运行记录…
            </p>
            <div v-else-if="minuteFailed" role="alert" class="day-preview">
              <span>当天分钟记录读取失败</span>
              <el-button @click="retryMinutes">
                重试
              </el-button>
            </div>
            <template v-else>
              <p v-if="minuteStale" class="inline-warning" role="alert">
                {{ selectedDate ? '所选日期' : '今日' }}分钟记录刷新失败，显示上次读取的记录。
              </p>
              <section class="day-samples" aria-label="当日采样">
                <p v-if="!lastSample" class="no-records">
                  当天暂无有效采样
                </p>
                <template v-else>
                  <dl class="sample-counts">
                    <div><dt>正常</dt><dd>{{ timeline.counts.UP }} <small>分钟</small></dd></div>
                    <div><dt>异常</dt><dd>{{ timeline.counts.DOWN }} <small>分钟</small></dd></div>
                    <div><dt>未采样</dt><dd>{{ timeline.counts.NO_DATA }} <small>分钟</small></dd></div>
                  </dl>
                  <div class="sample-caption">
                    <span>{{ outages.length ? `异常采样时段（${outages.length}）` : '已采样时段均正常' }}</span>
                    <span>最后采样 {{ minuteLabel(lastSample.end - 1) }}</span>
                  </div>
                  <ul v-if="outages.length" class="sample-ranges" aria-label="异常采样时段">
                    <li v-for="run in outages" :key="run.start">
                      <span>{{ minuteLabel(run.start) }} – {{ minuteLabel(run.end) }}</span>
                      <span>共 {{ run.end - run.start }} 分钟</span>
                    </li>
                  </ul>
                </template>
              </section>
            </template>
          </section>
        </div>

        <p v-if="incidentsStale && !historyOpen" class="inline-warning" role="alert">
          异常事件读取失败，请刷新重试。
        </p>
        <MrrDialog
          v-model="historyOpen" :title="selectedDate ? '当天事件' : '历史事件'"
          width="min(600px, 94vw)" :footer="false"
          @closed="historyClosed"
        >
          <template #header>
            <div class="events-heading">
              <h2 class="mrr-overlay-title">
                {{ selectedDate ? '当天事件' : '历史事件' }}
              </h2>
              <span>{{ selectedDate ?? `最近 ${HISTORY_DAYS} 天` }}</span>
            </div>
          </template>
          <p v-if="incidentsStale" class="inline-warning" role="alert">
            异常事件读取失败，当前列表可能不完整。
          </p>
          <p v-if="minuteFailed || minuteStale" class="inline-warning" role="alert">
            {{ detailDate }} 的分钟采样未更新，部分异常时段可能缺失。
          </p>
          <div v-if="eventGroups.length" class="incident-list">
            <section v-for="group in eventGroups" :key="group.date" class="incident-group">
              <div v-if="!selectedDate" class="incident-date">
                <h3><i class="i-lucide:calendar-days" aria-hidden="true" />{{ group.date }}</h3>
                <el-button v-if="group.canOpen" text class="incident-locate" @click="revealEventDay(group.date)">
                  查看当天<i class="i-lucide:chevron-right" aria-hidden="true" />
                </el-button>
              </div>
              <article v-for="row in group.rows" :key="row.key" class="incident-row" :data-source="row.source">
                <template v-if="row.source === 'record'">
                  <i v-if="row.incident.ongoing" class="i-lucide:circle-alert incident-icon ongoing" aria-label="进行中" role="img" />
                  <i v-else-if="row.incident.endedAt && !row.incident.observationLost" class="i-lucide:circle-check incident-icon ended" aria-label="已结束" role="img" />
                  <i v-else class="i-lucide:clock incident-icon" aria-hidden="true" />
                  <div class="incident-copy">
                    <strong>{{ row.incident.reason || '服务异常' }}</strong>
                    <p>{{ formatIncidentRange(row.incident, group.date, summary?.zoneId) }}</p>
                  </div>
                  <span class="incident-duration">{{ row.incident.observationLost ? '已观测' : row.incident.ongoing ? '已持续' : '持续' }} {{ formatDuration(row.incident.durationSeconds) }}</span>
                </template>
                <template v-else>
                  <i class="i-lucide:activity incident-icon sample" aria-hidden="true" />
                  <div class="incident-copy">
                    <strong>异常采样</strong>
                    <p>{{ minuteLabel(row.start) }} – {{ minuteLabel(row.end) }} · 实际中断时长未知</p>
                  </div>
                  <span class="incident-duration">采样时段 {{ row.end - row.start }} 分钟</span>
                </template>
              </article>
            </section>
          </div>
          <div v-else-if="!incidentsStale" class="events-empty" role="status">
            <i class="i-lucide:calendar-days" aria-hidden="true" />
            <span>{{ minuteLoading ? '正在读取采样记录…' : '暂无异常事件记录' }}</span>
          </div>
        </MrrDialog>
      </template>
    </div>
  </main>
</template>

<style scoped>
.status-page {
  --healthy: #13bf95;
  --outage: #ee6466;
  --unknown: var(--mrr-border);
  --inset: var(--mrr-space-4);

  box-sizing: border-box;
  display: flex;
  min-height: 100vh;
  padding: var(--mrr-space-8) var(--mrr-space-4);
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-foreground);
  overflow-wrap: anywhere;
  background: var(--mrr-card);
}

.status-shell {
  display: flex;
  flex-direction: column;
  gap: var(--mrr-space-5);
  width: min(688px, 100%);
  min-width: 0;
  margin: 0 auto;
}

.status-header,
.section-heading,
.day-preview,
.track-labels {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.brand,
.state-copy h1,
.state-meta,
.summary-card,
.legend,
.legend span,
.durations {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.brand {
  color: inherit;
  text-decoration: none;
}

.brand-mark {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  font-size: 20px;
  color: var(--mrr-card);
  background: var(--mrr-foreground);
  border-radius: 8px;
}

.brand strong {
  font-size: 24px;
  font-weight: 750;
  letter-spacing: -0.05em;
}

.brand-title {
  margin-inline-start: var(--mrr-space-1);
  font-weight: 500;
}

.refresh-button.el-button {
  padding-inline: var(--mrr-space-3);
  color: var(--mrr-card);
  background: var(--mrr-foreground);
  border-color: var(--mrr-foreground);
  border-radius: var(--mrr-radius-md);
}

.refresh-button.el-button:hover { opacity: 0.85; }
.refresh-button.el-button[aria-disabled="true"] { cursor: wait; opacity: 0.65; }
.spinning { animation: spin var(--mrr-motion-loop) linear infinite; }

.state-panel,
.service-panel {
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: 10px;
  box-shadow: none;
}

.state-panel {
  --accent: var(--mrr-muted-foreground);
  --tint: var(--mrr-workspace-bg);
  --edge: var(--mrr-border);

  overflow: hidden;
  border-color: var(--edge);
}

.state-panel.is-up {
  --accent: var(--healthy);
  --tint: rgb(19 191 149 / 14%);
  --edge: rgb(19 191 149 / 65%);
}

.state-panel.is-down,
.state-panel.is-stale {
  --accent: #e6a009;
  --tint: rgb(255 195 30 / 19%);
  --edge: rgb(232 169 0 / 64%);
}

.state-copy h1,
.section-heading h2,
.section-heading h3 {
  margin: 0;
  font-size: var(--mrr-font-size-md);
  font-weight: 600;
  line-height: 1.5;
}

.state-copy h1,
.panel-heading h2 { font-size: var(--mrr-font-size-lg); }

.state-copy h1 {
  padding: var(--inset);
  background: var(--tint);
}

.state-copy h1 i {
  flex: none;
  font-size: 19px;
  color: var(--accent);
}

.state-copy p { margin: var(--inset); }

.state-meta {
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-4);
  padding: 0 var(--inset) var(--inset);
}

.state-meta strong { font-weight: 400; }

.state-meta,
.track-labels,
.panel-heading > span,
.legend,
.durations,
.uptime,
.no-records,
.day-preview {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.loading-panel {
  display: flex;
  gap: var(--mrr-space-4);
  align-items: center;
  padding: var(--inset);
}

.loading-panel p { margin: var(--mrr-space-1) 0 0; }

.loading-dot {
  width: 12px;
  height: 12px;
  background: var(--mrr-muted-foreground);
  border-radius: 50%;
  animation: pulse var(--mrr-motion-loop-soft) ease-in-out infinite;
}

.inline-warning {
  padding: var(--mrr-space-3);
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-tone-warning-ink);
  background: var(--mrr-tone-warning-soft);
  border-radius: var(--mrr-radius-md);
}

.panel-heading,
.history-body,
.day-detail {
  padding: var(--inset);
}

.day-detail {
  border-bottom-right-radius: inherit;
  border-bottom-left-radius: inherit;
}

.panel-heading,
.history-body {
  border-bottom: 1px solid var(--mrr-border);
}

.section-heading,
.durations,
.day-preview { flex-wrap: wrap; }

.panel-heading { justify-content: flex-start; }

.history-tools {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  margin-inline-start: auto;
}

.legend {
  gap: var(--mrr-space-3);
  padding-inline-end: var(--mrr-space-4);
  border-inline-end: 1px solid var(--mrr-border);
}

.history-action.el-button {
  padding-inline: var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
}

.history-action i { margin-inline-end: var(--mrr-space-1); }

.legend span { gap: var(--mrr-space-1); }
.legend i { width: 8px; height: 8px; border-radius: 2px; }
.legend .up { background: var(--healthy); }
.legend .down { background: var(--outage); }
.legend .no-data { background: var(--unknown); }
.summary-card strong { font-weight: 500; color: var(--mrr-foreground); }
.durations { gap: var(--mrr-space-2) var(--mrr-space-5); margin-top: var(--mrr-space-3); }
.calendar .inline-warning { margin-top: var(--mrr-space-3); }
.no-records { margin: var(--inset) 0; text-align: center; }
.day-preview { margin-top: var(--mrr-space-3); }

.daily-track {
  position: relative;
  display: grid;
  grid-template-columns: repeat(90, minmax(0, 1fr));
  margin-top: var(--mrr-space-2);
}

.day-cell {
  position: relative;
  min-width: 0;
  height: 28px;
  padding: 0;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.day-cell::before {
  position: absolute;
  inset: 2px 1px;
  content: "";
  background: var(--unknown);
  border-radius: 1px;
}

.day-cell.is-up::before { background: var(--healthy); }
.day-cell.is-down::before { background: var(--outage); }

.day-cell.is-selected::before,
.day-cell:hover::before,
.day-cell:focus-visible::before {
  inset-block: 0;
  outline: 1px solid var(--mrr-foreground);
  outline-offset: 1px;
}

.day-tooltip {
  position: absolute;
  left: clamp(0px, calc(var(--hint-x) - 130px), max(0px, 100% - 260px));
  z-index: 3;
  box-sizing: border-box;
  width: min(260px, 100%);
  padding: var(--mrr-space-2) var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  line-height: 1.55;
  color: var(--mrr-foreground);
  white-space: pre-line;
  pointer-events: none;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  box-shadow: var(--mrr-shadow-sm);
}

.date-controls {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  margin-inline-start: auto;
}

.date-controls :deep(.el-button-group .el-button) {
  padding-inline: var(--mrr-space-3);
}

.sample-counts {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  padding: var(--mrr-space-3) 0;
  margin: var(--mrr-space-4) 0;
  text-align: center;
  background: var(--mrr-workspace-bg);
  border-radius: var(--mrr-radius-md);
}

.sample-counts > div + div { border-inline-start: 1px solid var(--mrr-border); }

.sample-counts dt,
.sample-counts small,
.sample-caption,
.sample-ranges {
  font-size: var(--mrr-font-size-xs);
  font-weight: 400;
  color: var(--mrr-muted-foreground);
}

.sample-counts dt::before {
  display: inline-block;
  width: 7px;
  height: 7px;
  margin-right: 5px;
  content: "";
  background: var(--unknown);
  border-radius: 50%;
}

.sample-counts div:first-child dt::before { background: var(--healthy); }
.sample-counts div:nth-child(2) dt::before { background: var(--outage); }

.sample-counts dd {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-title-compact);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.sample-caption,
.sample-ranges li {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1);
  justify-content: space-between;
}

.sample-ranges {
  max-height: 160px;
  padding: 0;
  margin: var(--mrr-space-2) 0 0;
  overflow-y: auto;
  list-style: none;
}

.sample-ranges li {
  padding: var(--mrr-space-2) 0;
  border-top: 1px solid var(--mrr-border);
}

.sample-ranges li:last-child { padding-bottom: 0; }
.sample-ranges li span:first-child { font-weight: 500; color: var(--mrr-foreground); }

.track-labels {
  display: flex;
  justify-content: space-between;
  margin-top: var(--mrr-space-2);
}

.events-heading,
.incident-date,
.incident-date h3 {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.events-heading span,
.incident-copy p,
.events-empty,
.incident-duration,
.incident-date h3,
.incident-locate.el-button {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.incident-list {
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.incident-group + .incident-group,
.inline-warning + .incident-list,
.inline-warning + .inline-warning { margin-top: var(--mrr-space-4); }

.incident-date {
  justify-content: space-between;
  min-height: 32px;
  padding-inline: var(--mrr-space-3) var(--mrr-space-1);
  background: var(--mrr-workspace-bg);
  border-radius: var(--mrr-radius-md);
}

.incident-date h3 { margin: 0; font-weight: 500; }
.incident-locate.el-button { padding-inline: var(--mrr-space-2); color: var(--mrr-foreground); }
.incident-locate i { margin-inline-start: var(--mrr-space-1); }

.incident-row {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: var(--mrr-space-2) var(--mrr-space-3);
  align-items: start;
  padding-block: var(--mrr-space-4);
  line-height: 1.5;
}

.incident-row + .incident-row { border-top: 1px solid var(--mrr-border); }
.incident-row:first-child { padding-top: 0; }
.incident-row:last-child { padding-bottom: 0; }
.incident-icon { margin-top: 2px; font-size: var(--mrr-font-size-lg); color: var(--mrr-muted-foreground); }
.incident-icon.ongoing { color: var(--mrr-tone-danger-ink); }
.incident-icon.ended { color: var(--mrr-tone-success-ink); }
.incident-icon.sample { color: var(--mrr-tone-warning-ink); }
.incident-copy strong { font-size: var(--mrr-font-size-sm); font-weight: 600; color: var(--mrr-foreground); }
.incident-copy p { margin: var(--mrr-space-1) 0 0; }
.incident-duration { padding-top: 2px; }

.events-empty {
  display: grid;
  gap: var(--mrr-space-3);
  justify-items: center;
  padding-block: var(--mrr-space-5);
}

.events-empty i { font-size: 24px; }

@keyframes spin {
  to { transform: rotate(360deg); }
}

@keyframes pulse {
  50% { opacity: 0.5; }
}

@media (max-width: 600px) {
  .status-page { --inset: var(--mrr-space-3); padding: var(--mrr-space-5) var(--mrr-space-3); }
  .status-shell { gap: var(--mrr-space-4); }
  .daily-track { grid-template-columns: repeat(30, minmax(0, 1fr)); row-gap: 2px; }
  .day-cell { height: 24px; }
  .panel-heading { row-gap: var(--mrr-space-1); }
  .history-tools { gap: var(--mrr-space-1); justify-content: space-between; width: 100%; }
  .legend { gap: var(--mrr-space-2); padding: 0; border: 0; }
  .date-controls :deep(.el-button-group .el-button) { padding-inline: var(--mrr-space-2); }
  .track-labels span:nth-child(2) { display: none; }
  .day-detail .section-heading { gap: var(--mrr-space-2); }
}

@media (max-width: 480px) {
  .incident-row { grid-template-columns: auto minmax(0, 1fr); }
  .incident-duration { grid-column: 2; padding: 0; }
}

@media (max-width: 400px) {
  .date-context { display: none; }
}

@media (prefers-reduced-motion: reduce) {
  .spinning,
  .loading-dot {
    animation: none;
  }
}
</style>
