<script setup lang="ts">
import { computed, provide } from 'vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { mrrDataTablePanelLoadingKey } from './context'

defineOptions({ name: 'MrrDataTablePanel' })

const props = defineProps<{
  title?: string
  description?: string
  icon?: string
  count?: number
  countLabel?: string
  appearance?: 'quiet' | 'default'
  /**
   * 已有结果上的再次查询（刷新、翻页、改条件）。保留表格，200ms 后在表格上方显示进度条并把结果变暗。
   * 首次加载请继续在默认插槽里放 AppLoading 骨架；两者可以同时为真。
   */
  loading?: boolean
  /**
   * 结果标识：每次「用户发起的查询」返回后换一个值（请求代次或结果数组本身），
   * 前 6 行依次淡入，提示「这是新结果」。静默轮询不要换值，否则每次轮询都会闪一遍。
   */
  resultKey?: unknown
}>()

provide(mrrDataTablePanelLoadingKey, computed(() => Boolean(props.loading)))

const slots = useSlots()
// 父页面可在异步查询后才提供动作插槽。插槽集合不是响应式依赖，随渲染读取。
function hasActions() {
  return props.count !== undefined || Boolean(slots.actions)
}
const countText = computed(() => Number(props.count ?? 0).toLocaleString('zh-CN'))

function blockClickWhileLoading(event: Event) {
  if (!props.loading) { return }
  event.preventDefault()
  event.stopPropagation()
}

function blockKeyboardActivationWhileLoading(event: KeyboardEvent) {
  if (props.loading && ['Enter', ' ', 'Spacebar'].includes(event.key)) {
    event.preventDefault()
    event.stopPropagation()
  }
}

// a / b 轮换：两份同内容关键帧，名字一变就重新播放（见 motion.css 的 mrr-row-enter-*）。
const resultPass = ref<'a' | 'b'>()
watch(() => props.resultKey, (next, previous) => {
  if (next !== previous) {
    resultPass.value = resultPass.value === 'a' ? 'b' : 'a'
  }
})
</script>

<template>
  <MrrSectionCard
    :class="{
      'mrr-data-table-panel--quiet': props.appearance === 'quiet',
      'mrr-data-table-panel--headerless': !props.title && !props.description && !props.icon && !hasActions(),
      'mrr-data-table-panel--paginated': Boolean(slots.pagination),
    }"
    :title="props.title"
    :description="props.description"
    :icon="props.icon"
    body-padding="none"
  >
    <template #title-suffix>
      <slot name="title-suffix" />
    </template>

    <template v-if="hasActions()" #actions>
      <el-tag
        v-if="props.count !== undefined"
        size="small"
        type="info"
        effect="plain"
        class="mrr-data-table-panel__count"
      >
        {{ props.countLabel || '共' }} {{ countText }} 条
      </el-tag>
      <slot name="actions" />
    </template>

    <div v-if="slots.filters" class="mrr-data-table-panel__filters">
      <slot name="filters" />
    </div>

    <div v-if="slots.toolbar" class="mrr-data-table-panel__toolbar">
      <slot name="toolbar" />
    </div>

    <div
      class="mrr-data-table-panel__content"
      :class="{ 'is-refreshing': props.loading }"
      :aria-busy="props.loading ? 'true' : undefined"
      :aria-disabled="props.loading ? 'true' : undefined"
      :data-result-pass="resultPass"
      @click.capture="blockClickWhileLoading"
      @keydown.capture="blockKeyboardActivationWhileLoading"
    >
      <div v-if="props.loading" class="mrr-busy-bar mrr-data-table-panel__progress" aria-hidden="true" />
      <slot />
    </div>

    <div v-if="slots.pagination" class="mrr-data-table-panel__pagination">
      <slot name="pagination" />
    </div>
  </MrrSectionCard>
</template>

<style scoped>
.mrr-data-table-panel__count {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

/* 所有分区共用 --mrr-card-inset，卡头标题、筛选字段、表格外沿、分页落在同一条竖线上。 */
.mrr-data-table-panel__filters {
  /* Inherited contract avoids cross-component scoped selector/cascade differences. */
  --mrr-embedded-filter-bottom-space: 0px;
  --mrr-embedded-filter-divider-width: 0px;

  padding: var(--mrr-space-4) var(--mrr-card-inset) 0;
}

.mrr-data-table-panel__toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  padding: var(--mrr-space-3) var(--mrr-card-inset);
  border-bottom: 1px solid var(--mrr-shell-divider);
}

.mrr-data-table-panel__toolbar > :deep(*) {
  min-width: 0;
  max-width: 100%;
}

.mrr-data-table-panel__content {
  --busy-inset: var(--mrr-card-inset);

  position: relative;
  min-width: 0;

  /* 表格自带圆角边框（元素自身 border 绘制），与卡片外框之间留出呼吸间隙。 */
  padding: var(--mrr-space-3) var(--mrr-card-inset) var(--mrr-card-inset);
  overflow: hidden;
}

/* 进度条放在表格上方 12px 留白的正中，左右与表格外沿对齐，不压表格的圆角边框。 */
.mrr-data-table-panel__progress {
  position: absolute;
  top: calc(var(--mrr-space-3) / 2 - 1px);
  right: var(--busy-inset);
  left: var(--busy-inset);
  animation:
    mrr-busy-bar var(--mrr-motion-loop-soft) ease-in-out infinite,
    mrr-fade-enter var(--mrr-motion-feedback) var(--mrr-ease-out) var(--mrr-motion-busy-delay) backwards;
}

/*
 * 刷新中：结果变暗并暂停交互（避免对即将被替换的旧行执行操作）。
 * 变暗同样延迟 busy-delay；恢复不延迟，新结果到达立即全亮。
 */
.mrr-data-table-panel__content > :deep(*) {
  transition: opacity var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.mrr-data-table-panel__content.is-refreshing > :deep(:not(.mrr-data-table-panel__progress)) {
  pointer-events: none;
  opacity: 0.55;
  transition-delay: var(--mrr-motion-busy-delay);
}

/* 新结果：前 6 行依次淡入（stagger × 0..5，最长 150ms 延迟 + 180ms = 330ms ≤ 350ms）。 */
.mrr-data-table-panel__content[data-result-pass="a"] :deep(.el-table__body tr) {
  animation: mrr-row-enter-a var(--mrr-motion-move) var(--mrr-ease-out) backwards;
  animation-delay: calc(var(--mrr-motion-stagger) * var(--row-index, 5));
}

.mrr-data-table-panel__content[data-result-pass="b"] :deep(.el-table__body tr) {
  animation: mrr-row-enter-b var(--mrr-motion-move) var(--mrr-ease-out) backwards;
  animation-delay: calc(var(--mrr-motion-stagger) * var(--row-index, 5));
}

.mrr-data-table-panel__content :deep(.el-table__body tr:nth-child(1)) {
  --row-index: 0;
}

.mrr-data-table-panel__content :deep(.el-table__body tr:nth-child(2)) {
  --row-index: 1;
}

.mrr-data-table-panel__content :deep(.el-table__body tr:nth-child(3)) {
  --row-index: 2;
}

.mrr-data-table-panel__content :deep(.el-table__body tr:nth-child(4)) {
  --row-index: 3;
}

.mrr-data-table-panel__content :deep(.el-table__body tr:nth-child(5)) {
  --row-index: 4;
}

.mrr-data-table-panel__pagination {
  display: flex;
  justify-content: flex-end;
  padding: var(--mrr-space-3) var(--mrr-card-inset);
  border-top: 1px solid var(--mrr-shell-divider);
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .mrr-data-table-panel__pagination {
    background: color-mix(in srgb, var(--mrr-muted) 18%, var(--mrr-card));
  }
}

.mrr-data-table-panel__content :deep(.el-table__body-wrapper .el-scrollbar__wrap[tabindex="0"]:focus-visible) {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.mrr-data-table-panel__content :deep(.el-table) {
  --el-table-border-color: var(--mrr-border);

  width: 100%;
}

@media (max-width: 760px) {
  .mrr-data-table-panel__filters {
    padding: var(--mrr-space-3) var(--mrr-card-inset-compact) 0;
  }

  .mrr-data-table-panel__toolbar {
    padding-right: var(--mrr-card-inset-compact);
    padding-left: var(--mrr-card-inset-compact);
  }

  .mrr-data-table-panel__content {
    --busy-inset: var(--mrr-card-inset-compact);

    padding: var(--mrr-card-inset-compact);
  }

  .mrr-data-table-panel__pagination {
    justify-content: flex-start;
    padding-inline: var(--mrr-card-inset-compact);
  }

  /* 滚到页尾前，悬浮的回到顶部按钮也会经过条数选择器和跳页输入。 */
  .mrr-page-shell > .mrr-data-table-panel--paginated:last-child .mrr-data-table-panel__pagination {
    padding-inline-end: calc(var(--mrr-card-inset-compact) + var(--mrr-space-6));
  }
}

/* Quiet: a single surface with aligned content, not a card inside a card.
 * Opt-in until visual and business acceptance; shared interaction stays intact. */
.mrr-data-table-panel--quiet :deep(.el-card__header) {
  padding-block: var(--mrr-space-3);
  background: var(--mrr-card);
  border-bottom: 0;
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__filters {
  --mrr-embedded-filter-bottom-space: var(--mrr-space-3);

  padding-top: 0;
}

/* A titleless panel has no header to provide clearance for the first row's
 * external focus ring. Keep the rounded clipping boundary, reserve actual space. */
.mrr-data-table-panel--quiet.mrr-data-table-panel--headerless .mrr-data-table-panel__filters {
  padding-top: var(--mrr-space-4);
}

@media (max-width: 760px) {
  .mrr-data-table-panel--quiet.mrr-data-table-panel--headerless .mrr-data-table-panel__filters {
    padding-top: var(--mrr-space-3);
  }
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content {
  --mrr-panel-table-radius: 0px;
  --mrr-panel-table-header-height: 36px;
  --mrr-panel-table-row-height: 52px;
  --mrr-panel-table-cell-inset: var(--mrr-card-inset);
  --mrr-panel-table-header-bg: var(--mrr-table-heading);
  --mrr-panel-table-header-border: 1px;

  padding-block: 0;
  padding-inline: 0;
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content :deep(.el-table) {
  --el-table-header-bg-color: var(--mrr-table-heading);
  --el-table-border-color: var(--mrr-shell-divider);

  border-radius: var(--mrr-panel-table-radius);
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content :deep(.el-table th.el-table__cell) {
  height: var(--mrr-panel-table-header-height);
  padding-block: 5px;
  background: var(--mrr-panel-table-header-bg);
  border-top: var(--mrr-panel-table-header-border) solid var(--mrr-shell-divider);
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content :deep(.el-table td.el-table__cell) {
  height: var(--mrr-panel-table-row-height);
}

/* A row owns one opaque surface, including sticky operation cells. Element
 * Plus otherwise paints ordinary cells from transparent and fixed cells from
 * an inherited opaque background, with independent 250ms transitions.
 * Keep the sticky mask opaque and switch the row surface in the same frame. */
.mrr-data-table-panel__content :deep(.el-table__body tr) {
  --mrr-table-row-surface: var(--el-table-tr-bg-color);
}

.mrr-data-table-panel__content :deep(.el-table--striped .el-table__body tr.el-table__row--striped) {
  --mrr-table-row-surface: var(--el-fill-color-lighter);
}

.mrr-data-table-panel__content :deep(.el-table--enable-row-hover .el-table__body tr:hover),
.mrr-data-table-panel__content :deep(.el-table .el-table__body tr.hover-row) {
  --mrr-table-row-surface: var(--el-table-row-hover-bg-color);
}

.mrr-data-table-panel__content :deep(.el-table .el-table__body tr.current-row) {
  --mrr-table-row-surface: var(--el-table-current-row-bg-color);
}

.mrr-data-table-panel__content :deep(.el-table .el-table__body tr > td.el-table__cell) {
  background-color: var(--mrr-table-row-surface);
  transition: none;
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content :deep(.el-table tr > .el-table__cell:first-child:not(.is-center) > .cell) {
  padding-left: var(--mrr-panel-table-cell-inset);
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content :deep(.el-table__inner-wrapper::before) {
  display: none;
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__content :deep(.el-table__body tr:last-child > td.el-table__cell) {
  border-bottom: 0;
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__progress {
  top: 0;
  z-index: 4;
}

.mrr-data-table-panel--quiet .mrr-data-table-panel__pagination {
  background: var(--mrr-card);
}

@media (max-width: 760px) {
  .mrr-data-table-panel--quiet .mrr-data-table-panel__content {
    --mrr-panel-table-cell-inset: var(--mrr-card-inset-compact);
  }
}

/* Chrome 86 回退：分页条与表体之间的浅色分界靠底色承载，缺了会与最后一行粘在一起。 */
@supports not (color: color-mix(in srgb, #000 50%, #fff)) {
  .mrr-data-table-panel__pagination {
    background: var(--mrr-card);
  }
}
</style>
