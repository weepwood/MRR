<script setup lang="ts">
import { formatDurationSeconds as formatDuration } from '@/utils/display-format'
import StatusCampus from './StatusCampus.vue'
import { DAY_MINUTES, minuteLabel } from './timeline'
import { usePublicStatus } from './use-public-status'

defineOptions({ name: 'PublicSystemStatusPage' })

const eventList = useTemplateRef<HTMLElement>('eventList')
const trackRegion = useTemplateRef<HTMLElement>('trackRegion')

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
  hasCoverage,
  hintX,
  hintY,
  previewDay,
  hideDay,
  dismissDay,
  detailDate,
  timeline,
  stateLabels,
  tickMinutes,
  currentState,
  eventRows,
  anomalyCount,
  selectedEventKey,
  selectedTrackEvent,
  selectedEventTitle,
  canLocate,
  selectTrackEvent,
  revealSelectedEvent,
  selectRun,
  eventDay,
  revealEventDay,
  statusCopy,
  uptimeText,
  currentDurationText,
  formatDateTime,
  dailyTitle,
  dailyCellStyle,
  months,
  selectDay,
  moveDay,
  refreshCurrentStatus,
} = usePublicStatus({ eventList, trackRegion })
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
        <span class="refresh-cycle">每 60 秒自动刷新</span>
        <el-button class="refresh-button mrr-button-flow" :auto-insert-space="false" :disabled="refreshing || loading" :aria-busy="refreshing" @click="refreshCurrentStatus(true)">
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
          <h1>暂时无法读取服务状态</h1>
          <p>请点击“刷新状态”重试。当前无法判断服务是否正常。</p>
        </div>
      </section>

      <template v-else>
        <section
          class="state-panel"
          :class="summaryStale ? 'is-stale' : `is-${currentState.toLowerCase().replace('_', '-')}`"
        >
          <div class="state-copy" aria-live="polite">
            <span class="eyebrow">
              <i v-if="summaryStale" class="i-lucide:clock" aria-hidden="true" />
              <i v-else-if="currentState === 'UP'" class="i-lucide:circle-check" aria-hidden="true" />
              <i v-else-if="currentState === 'DOWN'" class="i-lucide:triangle-alert" aria-hidden="true" />
              <i v-else class="i-lucide:clock" aria-hidden="true" />
              {{ summaryStale ? '上次读取的服务状态' : '当前服务状态' }}
            </span>
            <h1>{{ statusCopy.title }}</h1>
            <p>{{ statusCopy.description }}</p>
            <div class="state-meta">
              <span>最近检查 <strong>{{ formatDateTime(summary?.lastCheckedAt) }}</strong></span>
              <span v-if="summary?.currentStatusSince && !summaryStale">{{ currentDurationText }}</span>
            </div>
          </div>
          <StatusCampus class="campus" />
        </section>

        <p v-if="summaryStale" class="inline-warning" role="alert">
          服务状态摘要刷新失败，显示上次检查结果。
        </p>

        <section class="history-card">
          <div class="section-heading">
            <h2><i class="i-lucide:calendar-days" aria-hidden="true" />最近 {{ HISTORY_DAYS }} 天运行记录</h2>
            <div class="legend" aria-label="状态图例">
              <span><i class="up" />正常</span>
              <span><i class="down" />存在异常</span>
              <span><i class="no-data" />暂无数据</span>
            </div>
          </div>
          <div class="history-body">
            <section class="summary-grid" aria-label="服务可用率汇总">
              <article class="summary-card">
                <span>服务可用率</span>
                <strong>{{ uptimeText }}</strong>
                <small>按已记录运行区间的实际时长计算</small>
              </article>
              <article class="summary-card">
                <span>已监控时长</span>
                <strong>{{ formatDuration(hasCoverage ? summary?.monitoredSeconds : undefined) }}</strong>
                <small>仅统计此窗口内实际监控的时长</small>
              </article>
              <article class="summary-card">
                <span>累计异常时长</span>
                <strong>{{ formatDuration(hasCoverage ? summary?.downtimeSeconds : undefined) }}</strong>
                <small>包含重启后根据心跳缺口补录的区间</small>
              </article>
            </section>

            <div class="calendar">
              <p v-if="dailyStale" role="alert" class="inline-warning">
                {{ daily.length ? '运行日历刷新失败，显示上次记录。' : '运行日历暂时无法读取，请刷新重试。' }}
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
                  :style="dailyCellStyle(item)"
                  @mouseenter="previewDay(item, $event)"
                  @pointerdown="previewDay(item, $event)"
                  @focus="previewDay(item, $event)"
                  @blur="hideDay"
                  @keydown.esc="dismissDay(item.date)"
                  @keydown="moveDay($event, index)"
                  @click="selectDay(selectedDate === item.date ? null : item.date)"
                >
                  <span class="day-number" :class="{ 'first-day': item.date.endsWith('-01') }">{{ Number(item.date.slice(-2)) }}</span>
                  <span v-if="item.date.endsWith('-01')" class="month-start">{{ Number(item.date.slice(5, 7)) }}月</span>
                </button>
                <span v-for="(month, row) in months" :key="month" class="month-label" aria-hidden="true" :style="{ gridRow: row + 1 }">{{ Number(month.slice(-2)) }}月</span>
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
          </div>
        </section>

        <section class="day-detail" aria-label="分时明细" :aria-busy="minuteLoading">
          <div class="section-heading">
            <h2><i class="i-lucide:clock-3" aria-hidden="true" />{{ detailDate }} · {{ selectedDate ? '所选日期' : '今日' }}</h2>
            <div v-if="daily.length || selectedDate" class="date-controls" role="group" aria-label="切换分时日期">
              <el-button-group>
                <el-button aria-label="前一天" :disabled="!previousDay" @click="previousDay && selectDay(previousDay)">
                  <i class="i-lucide:chevron-left" aria-hidden="true" />
                </el-button>
                <el-button aria-label="后一天" :disabled="!nextDay" @click="nextDay && selectDay(nextDay)">
                  <i class="i-lucide:chevron-right" aria-hidden="true" />
                </el-button>
              </el-button-group>
              <el-button v-if="selectedDate" type="primary" plain :auto-insert-space="false" class="clear-date-filter" @click="selectDay(null)">
                查看全部
              </el-button>
            </div>
          </div>
          <p v-if="minuteLoading" role="status" class="no-records">
            正在读取当天运行记录…
          </p>
          <div v-else-if="minuteFailed" role="alert" class="day-preview">
            <span>当天分钟记录读取失败</span>
            <el-button @click="selectDay(selectedDate)">
              重试
            </el-button>
          </div>
          <template v-else>
            <p v-if="minuteStale" class="inline-warning" role="alert">
              {{ selectedDate ? '所选日期' : '今日' }}分钟记录刷新失败，时间轴显示上次读取的记录。
            </p>
            <section ref="trackRegion" class="availability-track" aria-label="全天运行时间轴" tabindex="-1">
              <div class="track-key">
                <span><i class="key-up" />正常 {{ timeline.counts.UP }} 分钟</span>
                <span><i class="key-down" />异常 {{ timeline.counts.DOWN }} 分钟</span>
                <span><i class="key-empty" />未采样 {{ timeline.counts.NO_DATA }} 分钟</span>
              </div>
              <svg viewBox="0 0 1440 1" preserveAspectRatio="none" role="img" :aria-label="`${detailDate} 全天运行时间轴，${anomalyCount} 段异常，${timeline.counts.NO_DATA} 分钟未采样`">
                <rect
                  v-for="run in timeline.runs"
                  :key="run.start"
                  :x="run.start"
                  :width="run.end - run.start"
                  height="1"
                  :class="`track-${run.status}`"
                  @click="run.status === 'DOWN' && selectRun(run.start, run.end)"
                >
                  <title>{{ minuteLabel(run.start) }}–{{ minuteLabel(run.end) }} · {{ stateLabels[run.status] }}</title>
                </rect>
                <rect
                  v-if="selectedTrackEvent"
                  class="track-selected"
                  :x="selectedTrackEvent.range.start"
                  :width="selectedTrackEvent.range.end - selectedTrackEvent.range.start"
                  height="1"
                  vector-effect="non-scaling-stroke"
                  aria-hidden="true"
                />
              </svg>
              <div class="track-axis" aria-hidden="true">
                <span
                  v-for="tick in tickMinutes"
                  :key="tick"
                  class="hour-tick"
                  :class="{ 'is-major': tick % 360 === 0 }"
                  :style="{ left: `${tick * 100 / DAY_MINUTES}%` }"
                >
                  <span v-if="tick % 180 === 0">{{ minuteLabel(tick) }}</span>
                </span>
              </div>
              <div v-if="selectedTrackEvent" class="track-selection">
                <span role="status">已定位：{{ selectedEventTitle }}</span>
                <el-button text type="primary" @click="revealSelectedEvent">
                  查看下方事件
                </el-button>
                <el-button text @click="selectedEventKey = undefined">
                  取消定位
                </el-button>
              </div>
              <p v-if="timeline.counts.NO_DATA === DAY_MINUTES" class="track-hint">
                当天暂无有效采样。
              </p>
            </section>
          </template>

          <section class="incidents-card linked-incidents" aria-label="异常运行区间">
            <div class="section-heading">
              <h2><i class="i-lucide:alert-circle" aria-hidden="true" />{{ selectedDate ? `${selectedDate} 异常运行区间` : '异常运行区间' }}</h2>
              <span class="event-count">{{ incidentsStale ? '事件未更新' : `${eventRows.length} 条` }}</span>
            </div>
            <p v-if="incidentsStale" class="inline-warning" role="alert">
              异常事件读取失败，当前列表可能不完整。
            </p>
            <div v-if="eventRows.length" ref="eventList" class="incident-list">
              <article v-for="row in eventRows" :key="row.key" class="incident-row" :class="{ 'is-located': selectedTrackEvent?.key === row.key }" :data-source="row.source">
                <span class="incident-marker" aria-hidden="true" />
                <template v-if="row.source === 'record'">
                  <div class="incident-copy">
                    <div>
                      <strong>{{ row.incident.reason }}</strong>
                      <span v-if="row.incident.ongoing" class="ongoing-tag">处理中</span>
                    </div>
                    <p>
                      {{ formatDateTime(row.incident.startedAt) }}
                      <span>至</span>
                      {{ row.incident.ongoing ? '仍在持续' : formatDateTime(row.incident.endedAt) }}
                    </p>
                  </div>
                  <strong class="incident-duration">{{ formatDuration(row.incident.durationSeconds) }}</strong>
                </template>
                <template v-else>
                  <div class="incident-copy">
                    <strong>分钟采样异常</strong>
                    <p>{{ detailDate }} {{ minuteLabel(row.start) }}–{{ minuteLabel(row.end) }} · 暂无对应事件，实际中断时长未知</p>
                  </div>
                  <strong class="incident-duration">{{ row.end - row.start }} 个异常分钟</strong>
                </template>
                <el-button
                  v-if="canLocate(row)" class="incident-locate" text type="primary"
                  :data-event-key="row.key" :aria-pressed="selectedTrackEvent?.key === row.key" @click="selectTrackEvent(row)"
                >
                  在时间轴定位
                </el-button>
                <el-button v-else-if="eventDay(row)" class="incident-locate" text type="primary" @click="revealEventDay(row)">
                  查看当天
                </el-button>
              </article>
            </div>
            <p v-else-if="!incidentsStale" class="no-records">
              {{ minuteFailed || minuteLoading ? '暂无事件记录，分钟数据尚未取得。' : '没有异常事件记录' }}
            </p>
          </section>
        </section>
      </template>

      <footer class="status-footer">
        <span>MRR · 病案管理系统</span>
        <a :href="homeHref">返回系统 <i class="i-lucide:arrow-up-right" aria-hidden="true" /></a>
      </footer>
    </div>
  </main>
</template>

<style scoped>
.status-page {
  min-height: 100vh;
  padding: var(--mrr-space-8) var(--mrr-space-5) var(--mrr-space-6);
  color: var(--mrr-foreground);
  background: var(--mrr-app-shell-bg);
}

.status-shell {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
  width: min(1112px, 100%);
  margin: 0 auto;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.status-header,
.section-heading,
.state-panel,
.incident-row,
.status-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.status-header {
  gap: var(--mrr-space-4);
  padding-block-end: var(--mrr-space-1);
}

.brand,
.status-footer a,
.section-heading h2,
.eyebrow {
  display: inline-flex;
  gap: var(--mrr-space-2);
  align-items: center;
  text-decoration: none;
}

.brand {
  margin-inline-end: auto;
  color: var(--mrr-foreground);
}

.brand-mark {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  font-size: 22px;
  color: var(--el-color-white);
  background: var(--mrr-primary);
  border-radius: var(--mrr-radius-lg);
}

.brand strong {
  font-size: 21px;
  font-weight: 750;
  letter-spacing: -0.04em;
}

.brand-title {
  padding-inline-start: var(--mrr-space-3);
  margin-inline-start: var(--mrr-space-1);
  font-size: var(--mrr-font-size-lg);
  font-weight: 600;
  border-inline-start: 1px solid var(--mrr-border);
}

.refresh-cycle,
.summary-card small,
.status-footer,
.track-labels {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.status-footer a,
.section-heading h2 i {
  color: var(--mrr-primary);
}

.section-heading h2 i {
  flex: none;
  font-size: 18px;
}

.refresh-button.el-button {
  padding: 0 var(--mrr-space-3);
  background: var(--mrr-card);
  border-radius: var(--mrr-radius-lg);
  box-shadow: var(--mrr-shadow-xs);
}

.refresh-button.el-button.is-disabled {
  cursor: wait;
  opacity: 0.65;
}

.spinning {
  animation: spin var(--mrr-motion-loop) linear infinite;
}

.state-panel,
.history-card,
.day-detail,
.incidents-card {
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
}

.state-panel {
  position: relative;
  min-height: 190px;
  padding: var(--mrr-space-6) var(--mrr-space-8);
  overflow: hidden;
  color: var(--mrr-primary);
  background-image: linear-gradient(105deg, transparent 30%, var(--state-tint, var(--mrr-tone-primary-soft)));
}

.state-panel.is-up {
  --state-tint: var(--mrr-tone-success-soft);

  color: var(--mrr-tone-success-ink);
}

.state-panel.is-down {
  --state-tint: var(--mrr-tone-danger-soft);

  color: var(--mrr-tone-danger-ink);
}

.campus {
  position: absolute;
  right: 2%;
  bottom: 0;
  width: 44%;
  max-height: 98%;
  pointer-events: none;
}

.state-copy {
  position: relative;
  z-index: 1;
  max-width: 56%;
}

.eyebrow {
  margin-bottom: var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
}

.eyebrow i {
  font-size: 18px;
}

.state-copy h1,
.section-heading h2 {
  margin: 0;
  font-weight: 650;
  color: var(--mrr-foreground);
  letter-spacing: -0.015em;
}

.state-copy h1 {
  font-size: clamp(23px, 3vw, 32px);
}

.state-copy p,
.section-heading p {
  margin: var(--mrr-space-2) 0 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.65;
  color: var(--mrr-muted-foreground);
}

.state-meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-4);
  margin-top: var(--mrr-space-4);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.state-meta strong {
  margin-inline-start: var(--mrr-space-1);
  font-weight: 500;
  color: var(--mrr-foreground);
}

.loading-panel {
  justify-content: flex-start;
  color: var(--mrr-primary);
}

.loading-dot {
  width: 16px;
  height: 16px;
  background: currentcolor;
  border-radius: 50%;
  box-shadow: 0 0 0 8px var(--mrr-tone-primary-soft);
  animation: pulse var(--mrr-motion-loop-soft) ease-in-out infinite;
}

.loading-panel p {
  margin: 5px 0 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.inline-warning {
  padding: var(--mrr-space-3);
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-tone-warning-ink);
  background: var(--mrr-tone-warning-soft);
  border: 1px solid var(--mrr-tone-warning-border);
  border-radius: var(--mrr-radius-lg);
}

.history-body {
  display: grid;
  grid-template-columns: minmax(220px, 25%) minmax(0, 1fr);
  gap: var(--mrr-space-6);
  align-items: center;
  margin-top: var(--mrr-space-5);
}

.summary-grid {
  display: grid;
  gap: var(--mrr-space-3);
  padding-inline-end: var(--mrr-space-5);
  border-inline-end: 1px solid var(--mrr-border);
}

.summary-card {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-2);
  align-items: baseline;
  justify-content: space-between;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.summary-card small {
  flex-basis: 100%;
}

.summary-card strong {
  font-size: var(--mrr-font-size-md);
  font-weight: 600;
  color: var(--mrr-foreground);
}

.summary-card:first-child strong {
  font-size: var(--mrr-font-size-title-compact);
}

.calendar {
  min-width: 0;
}

.calendar .inline-warning {
  margin-bottom: var(--mrr-space-3);
}

.history-card,
.day-detail,
.incidents-card {
  padding: var(--mrr-card-inset);
}

.no-records,
.day-preview,
.event-count {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.event-count {
  flex: none;
}

.no-records {
  padding: var(--mrr-space-5) 0;
  text-align: center;
}

.day-preview {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-space-3);
  margin-top: var(--mrr-space-3);
  background: var(--mrr-workspace-bg);
  border-radius: var(--mrr-radius-md);
}

.day-preview > :first-child {
  font-weight: 550;
  color: var(--mrr-foreground);
}

.section-heading {
  gap: var(--mrr-space-3);
  align-items: center;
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

.section-heading h2 {
  font-size: var(--mrr-font-size-lg);
}

.legend {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  justify-content: flex-end;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.legend span {
  display: inline-flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.legend i {
  width: 9px;
  height: 9px;
  border-radius: 3px;
}

.legend .up { background: var(--mrr-tone-success); }
.legend .down { background: var(--mrr-tone-danger); }
.legend .no-data { background: var(--mrr-border); }

.day-cell.is-up {
  color: var(--mrr-tone-success-ink);
  background: var(--mrr-tone-success-soft);
  box-shadow: inset 0 -2px var(--mrr-tone-success);
}

.day-cell.is-down {
  font-weight: 700;
  color: var(--mrr-tone-danger-ink);
  background: var(--mrr-tone-danger-soft);
  box-shadow: inset 0 -3px var(--mrr-tone-danger);
}

.day-cell.is-no-data {
  color: var(--mrr-muted-foreground);
  background: var(--mrr-workspace-bg);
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
  pointer-events: none;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  box-shadow: var(--mrr-shadow-sm);
}

.daily-track {
  position: relative;
  display: grid;
  grid-template-columns: 32px repeat(31, minmax(0, 1fr));
  gap: 4px;
}

.month-label {
  grid-column: 1;
  align-self: center;
  font-size: var(--mrr-font-size-xs);
  font-weight: 600;
  color: var(--mrr-muted-foreground);
}

.day-cell {
  position: relative;
  grid-row: var(--calendar-row);
  grid-column: var(--calendar-column);
  width: 100%;
  min-width: 0;
  height: 0;
  padding: 0 0 100%;
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  border: 0;
  border-radius: 4px;
  transition: box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.day-cell span {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  line-height: 1;
}

.day-cell .month-start {
  display: none;
  font-weight: 700;
  white-space: nowrap;
}

.state-panel.is-stale {
  --state-tint: var(--mrr-tone-warning-soft);

  color: var(--mrr-tone-warning-ink);
}

:global(html.dark .status-page .state-panel.is-no-data) {
  color: var(--el-color-primary-light-3);
}

@supports (aspect-ratio: 1) {
  .day-cell {
    height: auto;
    aspect-ratio: 1;
    padding-bottom: 0;
  }
}

.day-cell.is-selected,
.day-cell:focus-visible {
  z-index: 1;
  outline: 2px solid var(--mrr-primary);
  outline-offset: 1px;
  opacity: 1;
}

.day-cell:hover {
  box-shadow: inset 0 0 0 2px var(--mrr-foreground);
}

.availability-track {
  margin-top: var(--mrr-space-4);
}

.availability-track svg {
  display: block;
  width: 100%;
  height: 16px;
  margin-block: var(--mrr-space-3) var(--mrr-space-2);
  overflow: hidden;
  border-radius: var(--mrr-radius-sm);
}

.track-UP { fill: var(--mrr-tone-success); }
.track-DOWN { cursor: pointer; fill: var(--mrr-tone-danger); }
.track-NO_DATA { fill: var(--mrr-border); }
.key-up { background: var(--mrr-tone-success); }
.key-down { background: var(--mrr-tone-danger); }
.key-empty { background: var(--mrr-border); }

.track-key {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) var(--mrr-space-3);
}

.track-key span {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
}

.track-key i {
  width: 9px;
  height: 9px;
  border-radius: 3px;
}

.track-key,
.track-axis,
.track-hint {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.track-axis {
  position: relative;
  height: 28px;
}

.hour-tick {
  position: absolute;
  top: 0;
  width: 0;
  height: 4px;
  border-left: 1px solid var(--mrr-muted-foreground);
}

.hour-tick.is-major {
  height: 8px;
}

.hour-tick > span {
  position: absolute;
  top: 10px;
  width: max-content;
  white-space: nowrap;
  transform: translateX(-50%);
}

.hour-tick:first-child > span {
  transform: none;
}

.hour-tick:last-child > span {
  transform: translateX(calc(-100% - 1px));
}

.track-selected {
  pointer-events: none;
  fill: none;
  stroke: var(--mrr-foreground);
  stroke-width: 2px;
}

.track-selection {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-sm);
}

.linked-incidents {
  padding: var(--mrr-space-4) 0 0;
  margin-top: var(--mrr-space-4);
  border: 0;
  border-top: 1px solid var(--mrr-border);
  border-radius: 0;
  box-shadow: none;
}

.incident-row.is-located {
  background: var(--mrr-workspace-bg);
}

.track-hint {
  margin: var(--mrr-space-2) 0 0;
}

.track-labels {
  display: flex;
  justify-content: space-between;
  margin-top: var(--mrr-space-2);
}

.clear-date-filter.el-button {
  flex: none;
  padding-inline: var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  border-radius: var(--mrr-radius-sm);
}

.incident-list {
  margin-top: var(--mrr-space-5);
  border-top: 1px solid var(--mrr-border);
}

.incident-row {
  gap: var(--mrr-space-3);
  padding: 17px 2px;
  border-bottom: 1px solid var(--mrr-border);
}

.incident-marker {
  flex: 0 0 9px;
  width: 9px;
  height: 9px;
  background: var(--mrr-tone-danger);
  border-radius: 50%;
  box-shadow: 0 0 0 5px var(--mrr-tone-danger-soft);
}

.incident-copy {
  flex: 1;
  min-width: 0;
}

.incident-copy > div {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.incident-copy strong,
.incident-duration {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-foreground);
}

.incident-copy p {
  margin: 5px 0 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.incident-copy p span {
  margin: 0 5px;
}

.ongoing-tag {
  padding: 2px var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-tone-danger);
  background: var(--mrr-tone-danger-soft);
  border-radius: var(--mrr-radius-pill);
}

.incident-duration {
  flex: none;
}

.status-footer {
  gap: var(--mrr-space-3);
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

@keyframes pulse {
  50% { opacity: 0.65; transform: scale(0.8); }
}

@media (max-width: 1050px) {
  .daily-track { grid-template-columns: repeat(15, minmax(0, 1fr)); }
  .month-label { display: none; }
  .day-cell { grid-row: auto; grid-column: auto; }
  .day-cell .first-day { display: none; }
  .day-cell .month-start { display: grid; font-size: 11px; }
  .day-cell.is-no-data .month-start { color: var(--mrr-tone-primary-ink); }
}

@media (max-width: 820px) {
  .history-body { grid-template-columns: minmax(0, 1fr); }

  .summary-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: var(--mrr-space-3);
    padding: 0;
    border: 0;
  }

  .summary-card {
    display: grid;
    align-content: start;
  }

  .summary-card strong,
  .summary-card:first-child strong { font-size: var(--mrr-font-size-lg); }

  .summary-card small { display: none; }

  .state-panel {
    min-height: 168px;
    padding: var(--mrr-space-5);
  }

  .state-copy { max-width: 62%; }
  .campus { right: 0; width: 39%; }
}

@media (max-width: 660px) {
  .status-page { padding: var(--mrr-space-4) var(--mrr-space-3); }
  .refresh-cycle { display: none; }
  .section-heading { flex-wrap: wrap; }
  .status-header { gap: var(--mrr-space-2); }
  .legend { justify-content: flex-start; }

  .history-card,
  .day-detail { padding: var(--mrr-card-inset-compact); }
  .history-body { gap: var(--mrr-space-4); margin-top: var(--mrr-space-4); }
  .daily-track { grid-template-columns: repeat(10, minmax(0, 1fr)); }
  .state-copy { max-width: 100%; }
  .campus { top: 0; right: -4%; width: 34%; }
  .state-copy h1 { font-size: var(--mrr-font-size-title-compact); }

  .summary-card,
  .summary-card strong,
  .summary-card:first-child strong { font-size: var(--mrr-font-size-sm); }
}

@media (max-width: 560px) {
  .hour-tick:not(.is-major) > span { display: none; }
  .track-labels span:nth-child(2) { display: none; }
  .status-shell { gap: var(--mrr-space-3); }
  .campus { top: 4px; right: 0; width: 30%; }
  .day-cell .month-start { font-size: 10px; }

  .incident-row {
    display: grid;
    grid-template-columns: 9px minmax(0, 1fr);
    align-items: start;
  }

  .incident-marker {
    margin-top: 5px;
  }

  .incident-duration,
  .incident-locate {
    grid-column: 2;
  }

  .linked-incidents {
    padding: var(--mrr-space-4) 0 0;
  }

  .incident-copy > div,
  .status-footer {
    flex-wrap: wrap;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spinning,
  .loading-dot {
    animation: none;
  }

  .day-cell {
    transition: none;
  }
}
</style>
