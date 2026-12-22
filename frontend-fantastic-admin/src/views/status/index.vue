<script setup lang="ts">
import { formatDurationSeconds as formatDuration } from '@/utils/display-format'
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
  historyExpanded,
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
              <span v-if="summary?.currentStatusSince && !summaryStale">{{ currentDurationText }}</span>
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
              <div class="legend" aria-label="状态图例">
                <span><i class="up" />正常</span>
                <span><i class="down" />异常</span>
                <span><i class="no-data" />未采样</span>
              </div>
            </div>
            <div class="history-body">
              <div class="section-heading">
                <h3>MRR 病案系统</h3>
                <div class="summary-card uptime">
                  <span>可用率</span><strong>{{ uptimeText }}</strong>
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
                    @blur="hideDay"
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
                  <span>已监控</span><strong>{{ formatDuration(hasCoverage ? summary?.monitoredSeconds : undefined) }}</strong>
                </div>
                <div class="summary-card">
                  <span>累计异常</span><strong>{{ formatDuration(hasCoverage ? summary?.downtimeSeconds : undefined) }}</strong>
                </div>
              </div>
            </div>
          </section>

          <section class="day-detail" aria-label="分时明细" :aria-busy="minuteLoading">
            <div class="section-heading">
              <h2>{{ detailDate }} · {{ selectedDate ? '所选日期' : '今日' }}</h2>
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
          </section>
        </div>

        <div class="history-action">
          <el-button :aria-expanded="historyExpanded" aria-controls="status-incidents" @click="historyExpanded = !historyExpanded">
            <i class="i-lucide:calendar-days" aria-hidden="true" />
            {{ historyExpanded ? '收起事件记录' : '查看历史事件' }}
          </el-button>
        </div>
        <section v-show="historyExpanded" id="status-incidents" class="incidents-card linked-incidents" aria-label="异常运行区间">
          <div class="section-heading">
            <h2>{{ selectedDate ? `${selectedDate} 异常运行区间` : '最近 90 天异常事件' }}</h2>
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
      </template>

      <footer class="status-footer">
        <span>每 60 秒自动刷新当前状态</span>
        <p>可用率按已监控时长计算，未采样时段不计入。异常时长包含重启后根据心跳缺口补录的区间。</p>
        <a :href="homeHref">返回系统 <i class="i-lucide:arrow-up-right" aria-hidden="true" /></a>
      </footer>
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
.incident-row,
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
.durations,
.status-footer a {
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
.refresh-button.el-button.is-disabled { cursor: wait; opacity: 0.65; }
.spinning { animation: spin var(--mrr-motion-loop) linear infinite; }

.state-panel,
.service-panel,
.incidents-card {
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: 10px;
  box-shadow: var(--mrr-shadow-xs);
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
.panel-heading span,
.durations,
.uptime,
.no-records,
.day-preview,
.status-footer,
.event-count {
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
.day-detail,
.incidents-card {
  padding: var(--inset);
}

.panel-heading,
.history-body {
  border-bottom: 1px solid var(--mrr-border);
}

.section-heading,
.durations,
.legend,
.day-preview { flex-wrap: wrap; }

.panel-heading { justify-content: flex-start; }
.legend { gap: var(--mrr-space-3); margin-inline-start: auto; }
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

.track-UP { fill: var(--healthy); }
.track-DOWN { cursor: pointer; fill: var(--outage); }
.track-NO_DATA { fill: var(--mrr-border); }
.key-up { background: var(--healthy); }
.key-down { background: var(--outage); }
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
  background: var(--outage);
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
  color: var(--outage);
  background: var(--mrr-tone-danger-soft);
  border-radius: var(--mrr-radius-pill);
}

.incident-duration {
  flex: none;
}

.history-action { align-self: center; }
.history-action i { margin-inline-end: var(--mrr-space-2); }

.status-footer {
  display: grid;
  gap: var(--mrr-space-2);
  justify-items: center;
  padding-top: var(--mrr-space-8);
  margin-top: auto;
  text-align: center;
}

.status-footer p { margin: 0; line-height: 1.7; }
.status-footer a { color: inherit; text-decoration: none; }
.status-footer a:hover { text-decoration: underline; }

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
  .legend { margin: 0; }
  .track-labels span:nth-child(2) { display: none; }
  .day-detail .section-heading { gap: var(--mrr-space-2); }
  .incident-row { display: grid; grid-template-columns: 9px minmax(0, 1fr); align-items: start; }
  .incident-marker { margin-top: 5px; }

  .incident-duration,
  .incident-locate {
    grid-column: 2;
  }
  .incident-copy > div { flex-wrap: wrap; }
}

@media (max-width: 560px) {
  .hour-tick:not(.is-major) > span { display: none; }
}

@media (prefers-reduced-motion: reduce) {
  .spinning,
  .loading-dot {
    animation: none;
  }
}
</style>
