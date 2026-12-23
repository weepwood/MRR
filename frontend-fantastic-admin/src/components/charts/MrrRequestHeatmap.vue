<script setup lang="ts">
import type { MrrRequestHeatmapItem } from '@/types/chart'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { formatNumber } from '@/utils/display-format'

defineOptions({ name: 'MrrRequestHeatmap' })

const props = withDefaults(defineProps<{
  data: MrrRequestHeatmapItem[]
  days?: number
  cellSize?: number
  cellGap?: number
  fitWidth?: boolean
  emptyDescription?: string
}>(), {
  days: 365,
  cellSize: 11,
  cellGap: 3,
  fitWidth: false,
  emptyDescription: '近一年暂无请求数据',
})

interface HeatmapDay extends MrrRequestHeatmapItem {
  date: string
  total: number
  error: number
  inRange: boolean
  level: number
}

interface MonthLabel {
  key: string
  label: string
  weekIndex: number
}

const TOOLTIP_WIDTH = 236
const TOOLTIP_HEIGHT = 140
const TOOLTIP_OFFSET = 4
const VIEWPORT_PADDING = 8

const activeDay = ref<HeatmapDay | null>(null)
const tooltipPosition = ref({ x: 0, y: 0 })
let pendingTooltipUpdate: { day: HeatmapDay, target: HTMLElement } | null = null
let tooltipAnimationFrame: number | null = null

const normalizedData = computed(() => {
  const map = new Map<string, MrrRequestHeatmapItem>()
  for (const item of props.data) {
    const date = normalizeDateKey(item.date)
    if (!date) {
      continue
    }
    map.set(date, {
      ...item,
      date,
      total: normalizeNumber(item.total),
      error: normalizeNumber(item.error),
    })
  }
  return map
})

const rangeEnd = computed(() => startOfDay(new Date()))
const lastDate = computed(() => toDateKey(rangeEnd.value))
const rangeStart = computed(() => addDays(rangeEnd.value, -(Math.max(1, props.days) - 1)))
const calendarStart = computed(() => addDays(rangeStart.value, -rangeStart.value.getDay()))
const calendarEnd = computed(() => addDays(rangeEnd.value, 6 - rangeEnd.value.getDay()))

const maxRequestCount = computed(() => Math.max(
  0,
  ...Array.from(normalizedData.value.values()).map(item => normalizeNumber(item.total)),
))

const calendarDays = computed<HeatmapDay[]>(() => {
  const days: HeatmapDay[] = []
  for (let cursor = calendarStart.value; cursor <= calendarEnd.value; cursor = addDays(cursor, 1)) {
    const date = toDateKey(cursor)
    const inRange = cursor >= rangeStart.value && cursor <= rangeEnd.value
    const source = normalizedData.value.get(date)
    const total = inRange ? normalizeNumber(source?.total) : 0
    const error = inRange ? Math.min(total, normalizeNumber(source?.error)) : 0

    days.push({
      date,
      total,
      error,
      avgClientDurationMs: inRange ? source?.avgClientDurationMs : undefined,
      avgServerDurationMs: total > 0 ? source?.avgServerDurationMs : undefined,
      inRange,
      level: inRange ? intensityLevel(total, maxRequestCount.value) : 0,
    })
  }
  return days
})

const weekCount = computed(() => Math.ceil(calendarDays.value.length / 7))
const gridWidth = computed(() => (
  weekCount.value * props.cellSize + Math.max(0, weekCount.value - 1) * props.cellGap
))
const chartStyle = computed(() => ({
  '--heatmap-cell-size': `${props.cellSize}px`,
  '--heatmap-cell-gap': `${props.cellGap}px`,
  '--heatmap-grid-width': `${gridWidth.value}px`,
  '--heatmap-week-count': weekCount.value,
}))

const monthLabels = computed<MonthLabel[]>(() => {
  const labels: MonthLabel[] = []
  const seen = new Set<string>()

  calendarDays.value.forEach((day, index) => {
    if (!day.inRange) {
      return
    }
    const monthKey = day.date.slice(0, 7)
    if (seen.has(monthKey)) {
      return
    }
    seen.add(monthKey)
    labels.push({
      key: monthKey,
      label: formatMonth(day.date),
      weekIndex: Math.floor(index / 7),
    })
  })

  if (labels.length > 1 && (labels[1].weekIndex - labels[0].weekIndex) * (props.cellSize + props.cellGap) < 36) {
    labels.shift()
  }

  return labels
})

const totalRequests = computed(() => calendarDays.value.reduce(
  (sum, day) => sum + (day.inRange ? day.total : 0),
  0,
))
const activeDays = computed(() => calendarDays.value.filter(day => day.inRange && day.total > 0).length)
const hasData = computed(() => totalRequests.value > 0)
const tooltipStyle = computed(() => ({
  transform: `translate3d(${tooltipPosition.value.x}px, ${tooltipPosition.value.y}px, 0)`,
}))

function normalizeDateKey(value: string) {
  const match = String(value || '').match(/^(\d{4})-(\d{2})-(\d{2})/)
  return match ? `${match[1]}-${match[2]}-${match[3]}` : ''
}

function normalizeNumber(value: unknown) {
  const number = Number(value)
  return Number.isFinite(number) && number > 0 ? number : 0
}

function startOfDay(value: Date) {
  return new Date(value.getFullYear(), value.getMonth(), value.getDate())
}

function addDays(value: Date, amount: number) {
  const result = new Date(value)
  result.setDate(result.getDate() + amount)
  return result
}

function toDateKey(value: Date) {
  const year = value.getFullYear()
  const month = String(value.getMonth() + 1).padStart(2, '0')
  const day = String(value.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

function intensityLevel(value: number, maximum: number) {
  if (value <= 0 || maximum <= 0) {
    return 0
  }
  if (maximum === value) {
    return 4
  }
  const ratio = Math.log1p(value) / Math.log1p(maximum)
  return Math.max(1, Math.min(4, Math.ceil(ratio * 4)))
}

function formatMonth(value: string) {
  const month = Number(value.slice(5, 7))
  return `${month}月`
}

function formatDate(value: string) {
  const date = new Date(`${value}T00:00:00`)
  if (Number.isNaN(date.getTime())) {
    return value
  }
  return date.toLocaleDateString('zh-CN', {
    year: 'numeric',
    month: 'long',
    day: 'numeric',
    weekday: 'short',
  })
}

function formatDuration(value?: number) {
  if (value == null || !Number.isFinite(value) || value < 0) { return '—' }
  if (value >= 1000) {
    return `${formatNumber(value / 1000, 2)} s`
  }
  return `${formatNumber(value, 1)} ms`
}

function formatErrorRate(day: HeatmapDay) {
  return day.total > 0 ? `${(day.error / day.total * 100).toFixed(2)}%` : '—'
}

function dayAriaLabel(day: HeatmapDay) {
  return `${formatDate(day.date)}，请求 ${formatNumber(day.total)} 次，错误 ${formatNumber(day.error)} 次`
}

function monthLabelStyle(label: MonthLabel) {
  return {
    gridColumnStart: label.weekIndex + 1,
    justifySelf: label.weekIndex === weekCount.value - 1 ? 'end' : 'start',
    gridRowStart: 1,
  }
}

function clamp(value: number, minimum: number, maximum: number) {
  return Math.min(Math.max(value, minimum), maximum)
}

function showTooltip(day: HeatmapDay, event: PointerEvent | FocusEvent) {
  if (!day.inRange) {
    return
  }

  const target = event.currentTarget instanceof HTMLElement ? event.currentTarget : null
  if (!target) {
    return
  }

  pendingTooltipUpdate = { day, target }
  if (tooltipAnimationFrame !== null) {
    return
  }

  tooltipAnimationFrame = window.requestAnimationFrame(() => {
    tooltipAnimationFrame = null
    const pendingUpdate = pendingTooltipUpdate
    pendingTooltipUpdate = null
    if (!pendingUpdate) {
      return
    }

    const targetRect = pendingUpdate.target.getBoundingClientRect()
    const viewportWidth = window.innerWidth
    const viewportHeight = window.innerHeight
    const maxX = Math.max(VIEWPORT_PADDING, viewportWidth - TOOLTIP_WIDTH - VIEWPORT_PADDING)
    const maxY = Math.max(VIEWPORT_PADDING, viewportHeight - TOOLTIP_HEIGHT - VIEWPORT_PADDING)
    const preferredTop = targetRect.top - TOOLTIP_HEIGHT - TOOLTIP_OFFSET
    const fallbackTop = targetRect.bottom + TOOLTIP_OFFSET

    activeDay.value = pendingUpdate.day
    tooltipPosition.value = {
      x: clamp(
        targetRect.left + targetRect.width / 2 - TOOLTIP_WIDTH / 2,
        VIEWPORT_PADDING,
        maxX,
      ),
      y: clamp(
        preferredTop >= VIEWPORT_PADDING ? preferredTop : fallbackTop,
        VIEWPORT_PADDING,
        maxY,
      ),
    }
  })
}

function hideTooltip() {
  pendingTooltipUpdate = null
  if (tooltipAnimationFrame !== null) {
    window.cancelAnimationFrame(tooltipAnimationFrame)
    tooltipAnimationFrame = null
  }
  activeDay.value = null
}

const scroller = ref<HTMLElement>()
let resize: ResizeObserver | undefined

// 缩窄时保持最新一周可见，主动向前翻阅或键盘定位后不抢回滚动位置。
let previousLimit = 0
function alignRecent() {
  const el = scroller.value
  if (!el?.clientWidth) { return }
  const atEnd = el.scrollLeft >= previousLimit - 1
  previousLimit = Math.max(0, el.scrollWidth - el.clientWidth)
  if (atEnd && !el.contains(document.activeElement)) { el.scrollLeft = previousLimit }
}

onMounted(() => {
  if (!props.fitWidth || !scroller.value) { return }
  if (typeof ResizeObserver !== 'undefined') {
    resize = new ResizeObserver(alignRecent)
    resize.observe(scroller.value)
  }
  alignRecent()
})

function moveDate(event: KeyboardEvent) {
  const cell = event.target
  if (!(cell instanceof HTMLButtonElement)) { return }
  const buttons = scroller.value?.querySelectorAll<HTMLButtonElement>('button.heatmap-cell')
  if (!buttons?.length) { return }
  const index = Array.prototype.indexOf.call(buttons, cell)
  const targets: Record<string, number> = {
    ArrowLeft: index - 7,
    ArrowRight: index + 7,
    ArrowUp: index - 1,
    ArrowDown: index + 1,
    Home: 0,
    End: buttons.length - 1,
  }
  const target = targets[event.key]
  if (typeof target !== 'number') { return }
  event.preventDefault()
  buttons[Math.min(buttons.length - 1, Math.max(0, target))]?.focus()
}

watch(calendarDays, hideTooltip)
onBeforeUnmount(() => {
  resize?.disconnect()
  hideTooltip()
})
</script>

<template>
  <section class="request-heatmap" :style="chartStyle" aria-label="最近一年每日请求量热力图">
    <header class="heatmap-header">
      <div class="heatmap-summary">
        <strong>{{ formatNumber(totalRequests) }} 次请求</strong>
        <span>最近 {{ days }} 天 · {{ activeDays }} 天有请求记录</span>
      </div>
      <div class="heatmap-legend" aria-label="请求量颜色图例">
        <span>少</span>
        <i class="level-0" />
        <i class="level-1" />
        <i class="level-2" />
        <i class="level-3" />
        <i class="level-4" />
        <span>多</span>
      </div>
    </header>

    <div class="heatmap-viewport" @pointerleave="hideTooltip">
      <div ref="scroller" class="heatmap-scroll" @keydown="moveDate" @scroll.passive="hideTooltip" @wheel.passive="hideTooltip">
        <div class="heatmap-content" :class="{ 'is-fluid': fitWidth }">
          <div class="month-labels" aria-hidden="true">
            <span
              v-for="label in monthLabels"
              :key="label.key"
              :style="monthLabelStyle(label)"
            >
              {{ label.label }}
            </span>
          </div>

          <div class="heatmap-body">
            <div class="weekday-labels" aria-hidden="true">
              <span />
              <span>一</span>
              <span />
              <span>三</span>
              <span />
              <span>五</span>
              <span />
            </div>

            <!-- 浮层移动只更新浮层；数据或日期范围变化才重建日历与读屏标签。 -->
            <div v-memo="[calendarDays]" class="heatmap-grid">
              <template v-for="day in calendarDays" :key="day.date">
                <button
                  v-if="day.inRange"
                  type="button"
                  class="heatmap-cell"
                  :class="`level-${day.level}`"
                  :aria-label="dayAriaLabel(day)"
                  :tabindex="day.date === lastDate ? 0 : -1"
                  @pointerenter="showTooltip(day, $event)"
                  @focus="showTooltip(day, $event)"
                  @blur="hideTooltip"
                />
                <span v-else class="heatmap-cell is-outside" aria-hidden="true" />
              </template>
            </div>
          </div>
        </div>
      </div>
    </div>

    <div v-if="!hasData" class="empty-hint">
      {{ emptyDescription }}，灰色方块仍表示对应日期。
    </div>

    <Teleport to="body">
      <div v-if="activeDay" class="heatmap-tooltip" :style="tooltipStyle">
        <span>{{ formatDate(activeDay.date) }}</span>
        <strong>{{ formatNumber(activeDay.total) }} 次请求</strong>
        <dl>
          <div>
            <dt>错误请求</dt>
            <dd :class="{ 'is-error': activeDay.error > 0 }">
              {{ formatNumber(activeDay.error) }} · {{ formatErrorRate(activeDay) }}
            </dd>
          </div>
          <div>
            <dt>客户端平均</dt>
            <dd>{{ formatDuration(activeDay.avgClientDurationMs) }}</dd>
          </div>
          <div>
            <dt>服务端平均</dt>
            <dd>{{ formatDuration(activeDay.avgServerDurationMs) }}</dd>
          </div>
        </dl>
      </div>
    </Teleport>
  </section>
</template>

<style scoped>
.request-heatmap {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.heatmap-header {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: end;
  justify-content: space-between;
}

.heatmap-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 4px var(--mrr-space-3);
  align-items: baseline;
  min-width: 0;
}

.heatmap-header strong {
  font-size: var(--mrr-font-size-lg);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  color: var(--el-text-color-primary);
}

.heatmap-header span {
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.heatmap-legend {
  display: flex;
  gap: 4px;
  align-items: center;
}

.heatmap-legend span {
  padding: 0 var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.heatmap-legend i {
  width: var(--heatmap-cell-size);
  height: var(--heatmap-cell-size);
  border-radius: 2px;
}

.heatmap-viewport {
  min-width: 0;
}

.heatmap-scroll {
  padding: 3px 0 8px;
  overflow: auto hidden;

  /* 仅横向滚动，预留纵向滚动条槽会使最后一周偏离容器右边缘。 */
  scrollbar-gutter: auto;
  scrollbar-width: thin;
}

.heatmap-content {
  --weekday-inset: calc(28px + var(--mrr-space-2));
  --day-height: var(--heatmap-cell-size);

  width: calc(var(--weekday-inset) + var(--heatmap-grid-width));
}

.heatmap-content.is-fluid {
  --day-height: max(var(--heatmap-cell-size), var(--mrr-space-4));

  min-width: 100%;
}

/* 月份与日期共享周轨道，容器不够宽时按最小格宽在图内滚动。 */
.month-labels,
.heatmap-grid {
  display: grid;
  grid-template-columns: repeat(var(--heatmap-week-count), minmax(0, 1fr));
  column-gap: var(--heatmap-cell-gap);
}

.month-labels {
  height: 20px;
  margin-left: var(--weekday-inset);
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.month-labels span {
  overflow: visible;
  white-space: nowrap;
}

.heatmap-body {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: flex-start;
}

.weekday-labels {
  display: grid;
  flex: none;
  grid-template-rows: repeat(7, var(--day-height));
  row-gap: var(--heatmap-cell-gap);
  width: 28px;

  /* 只在一、三、五行出现，相邻标签之间隔一行，12px 字形不会互相挤压。 */
  font-size: var(--mrr-font-size-xs);
  line-height: var(--day-height);
  color: var(--mrr-muted-foreground);
  text-align: right;
}

.heatmap-grid {
  flex: 1;
  grid-template-rows: repeat(7, var(--day-height));
  grid-auto-flow: column;
  row-gap: var(--heatmap-cell-gap);
  min-width: 0;
}

.heatmap-cell {
  box-sizing: border-box;
  width: 100%;
  height: var(--day-height);
  padding: 0;
  appearance: none;
  cursor: pointer;
  outline: none;
  border-radius: 2px;
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out), filter var(--mrr-motion-feedback) var(--mrr-ease-out), transform var(--mrr-motion-press) var(--mrr-ease-out);
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .heatmap-cell {
    border: 1px solid color-mix(in srgb, var(--el-border-color-lighter) 82%, transparent);
  }
}

.heatmap-cell:hover,
.heatmap-cell:focus-visible {
  position: relative;
  z-index: 2;
  border-color: var(--el-text-color-primary);
  filter: saturate(1.08);
  transform: var(--mrr-motion-decor, scale(1.06));
}

.heatmap-cell:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.heatmap-cell.is-outside {
  visibility: hidden;
  pointer-events: none;
}

/*
 * 热力图色阶靠 background 编码数据强度，属于「信息」而非「装饰」：整条声明一旦失效，
 * 除最高档外的格子都会变透明，图表在 Chrome 86 上失去意义。
 * 回退写在文件末尾的 @supports not 块里，取 Element Plus 的 light-3/5/8 色阶——
 * 这套色阶由 applyThemeColor() 以 hex 同步写入，主色变化时依然正确。
 * 不用「先静态值再 color-mix」的双声明：含 var() 的 color-mix 在 86 上会把属性打成
 * unset，前一条静态声明不会回来。其余纯装饰性混色不做回退，见 DESIGN.md「color-mix 降级边界」。
 */

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .level-0 {
    background: color-mix(in srgb, var(--el-fill-color-light) 88%, transparent);
  }
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .level-1 {
    background: color-mix(in srgb, var(--color-primary) 24%, var(--el-bg-color));
    border-color: color-mix(in srgb, var(--color-primary) 16%, var(--el-border-color-lighter));
  }
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .level-2 {
    background: color-mix(in srgb, var(--color-primary) 45%, var(--el-bg-color));
    border-color: color-mix(in srgb, var(--color-primary) 30%, transparent);
  }
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .level-3 {
    background: color-mix(in srgb, var(--color-primary) 70%, var(--el-bg-color));
    border-color: color-mix(in srgb, var(--color-primary) 48%, transparent);
  }
}

.level-4 {
  background: var(--color-primary);
  border-color: var(--color-primary-hover);
}

.heatmap-tooltip {
  position: fixed;
  top: 0;
  left: 0;
  z-index: var(--mrr-z-overlay-top);
  box-sizing: border-box;
  width: 236px;
  padding: var(--mrr-space-3) var(--mrr-space-3);
  color: var(--el-text-color-primary);
  pointer-events: none;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--mrr-radius-lg);
  box-shadow: var(--mrr-shadow-md);
  transition: transform var(--mrr-motion-press) var(--mrr-ease-out);
  will-change: transform;
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .heatmap-tooltip {
    background: color-mix(in srgb, var(--el-bg-color-overlay) 97%, transparent);
  }
}

.heatmap-tooltip > span {
  display: block;
  margin-bottom: var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.heatmap-tooltip > strong {
  display: block;
  margin-bottom: var(--mrr-space-3);
  font-size: var(--mrr-font-size-lg);
  font-variant-numeric: tabular-nums;
  line-height: 1.25;
}

.heatmap-tooltip dl {
  display: grid;
  gap: var(--mrr-space-2);
  margin: 0;
}

.heatmap-tooltip dl div {
  display: flex;
  gap: var(--mrr-space-3);
  justify-content: space-between;
  font-size: var(--mrr-font-size-xs);
}

.heatmap-tooltip dt {
  color: var(--el-text-color-secondary);
}

.heatmap-tooltip dd {
  margin: 0;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.heatmap-tooltip dd.is-error {
  color: var(--mrr-tone-danger);
}

.empty-hint {
  padding: var(--mrr-space-2) var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-extra-light);
  border: 1px dashed var(--el-border-color-lighter);
  border-radius: var(--mrr-radius-md);
}

@media (max-width: 600px) {
  .heatmap-header {
    align-items: flex-start;
  }

  .heatmap-legend {
    justify-content: flex-end;
    width: 100%;
  }
}

/*
 * Chrome 86 回退：颜色在这里就是数据。
 * 四档取 Element Plus 的 light-8 / light-5 / light-3 / primary 阶梯，档位差等于数据差；
 * 格子描边与浮层底色一并给出静态值，避免整屏格子只剩最高档可辨。
 */
@supports not (color: color-mix(in srgb, #000 50%, #fff)) {
  .heatmap-cell {
    border: 1px solid var(--el-border-color-lighter);
  }

  .level-0 {
    background: var(--el-fill-color-light);
  }

  .level-1 {
    background: var(--el-color-primary-light-8);
    border-color: var(--el-color-primary-light-5);
  }

  .level-2 {
    background: var(--el-color-primary-light-5);
    border-color: var(--el-color-primary-light-5);
  }

  .level-3 {
    background: var(--el-color-primary-light-3);
    border-color: var(--el-color-primary-light-3);
  }

  .heatmap-tooltip {
    background: var(--el-bg-color-overlay);
  }
}
</style>
