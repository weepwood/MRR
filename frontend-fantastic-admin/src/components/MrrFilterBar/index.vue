<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onDeactivated, onMounted, ref, useId } from 'vue'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { advanceDisclosureSpring } from '@/utils/disclosure-spring'
import { isMotionEnabled } from '@/utils/motion-preference'

defineOptions({ name: 'MrrFilterBar' })

const props = withDefaults(defineProps<{
  compact?: boolean
  /** 仅密集的行内筛选栏指定，按可用宽度收紧间距，进入手机分栏后恢复。 */
  tightBelow?: number
  embedded?: boolean
  focusRing?: boolean
  /**
   * 字段上方显示可见标签（`.mrr-filter-field > label + 控件`），操作按钮与控件底边对齐。
   * 此前只能靠页面手写 `class="mrr-filter-bar--labelled"` 开启，
   * 记录、用户、运行错误等页面因此各自复制了一套 label 样式。
   */
  labelled?: boolean
  layout?: 'inline' | 'grid'
  /** Number of filled advanced fields; never implies a successful query. */
  advancedCount?: number
  /** Count of advanced fields in the last successfully returned list, not draft values. */
  appliedAdvancedCount?: number
  advancedDirty?: boolean
  /** 查询前保留草稿，列表导航仍沿用上次提交的条件。 */
  draftChanged?: boolean
}>(), {
  compact: false,
  tightBelow: 0,
  embedded: false,
  focusRing: true,
  labelled: false,
  layout: 'inline',
  advancedCount: 0,
})

const slots = useSlots()
const root = ref<HTMLElement>()
const rootWidth = useLayoutWidth(root)
const narrow = computed(() => rootWidth.value > 0 && rootWidth.value < 560)
const tight = computed(() => rootWidth.value > 0 && !narrow.value && rootWidth.value < props.tightBelow)
const tiny = computed(() => rootWidth.value > 0 && rootWidth.value < 280)
const fields = ref<HTMLElement>()
const fieldsWidth = useLayoutWidth(computed(() => props.layout === 'grid' ? fields.value : undefined))
const advancedExpanded = ref(false)
const advancedId = useId()
const advancedVisible = ref(false)
const advancedViewport = ref<HTMLElement>()
const advancedContent = ref<HTMLElement>()
let frame: number | undefined
let generation = 0
let last = 0
let target = 0
let state = { x: 0, v: 0 }
/**
 * 折叠面板上方的行间距（原本由父级 flex 的 row-gap 提供）现在放在面板子元素的
 * margin-top 里，随高度一起被裁掉：高度归零时这一块对布局的贡献恰好为 0，
 * 收起结束再切 `display:none` 就不会再跳 12px。测量目标高度要把它算进来。
 */
let inset = 0

function cancelFrame() {
  if (frame !== undefined) { cancelAnimationFrame(frame) }
  frame = undefined
}

function measureInset() {
  const content = advancedContent.value
  inset = content ? Number.parseFloat(getComputedStyle(content).marginTop) || 0 : 0
}

/** Natural (fully expanded) viewport height, including the panel's own top margin. */
function naturalHeight() {
  return advancedContent.value ? advancedContent.value.getBoundingClientRect().height + inset : 0
}

function settleAdvanced() {
  cancelFrame()
  generation++
  measureInset()
  advancedVisible.value = advancedExpanded.value
  state = { x: advancedExpanded.value ? naturalHeight() : 0, v: 0 }
  advancedViewport.value?.style.removeProperty('height')
  advancedViewport.value?.style.removeProperty('overflow')
}

function drawAdvanced() {
  if (advancedViewport.value) { advancedViewport.value.style.height = `${Math.max(0, state.x)}px` }
}

function tickAdvanced(time: number) {
  frame = undefined
  if (!advancedViewport.value || !isMotionEnabled()) {
    settleAdvanced()
    return
  }
  // A responsive reflow can change the natural target while opening.
  if (advancedExpanded.value) { target = naturalHeight() || target }
  state = advanceDisclosureSpring(state, target, Math.max(0, time - last) / 1000)
  last = time
  drawAdvanced()
  // Critically damped springs only *approach* the target; chasing the last
  // fraction of a pixel stretched the collapse by ~150ms while nothing moved,
  // which reads as a stall right before the panel vanishes. Close out as soon
  // as the remaining distance is sub-pixel-ish.
  if (Math.abs(state.x - target) <= 1 && Math.abs(state.v) <= 45) {
    settleAdvanced()
    return
  }
  frame = requestAnimationFrame(tickAdvanced)
}

async function toggleAdvanced() {
  const viewport = advancedViewport.value
  measureInset()
  const now = performance.now()
  if (frame !== undefined) {
    state = advanceDisclosureSpring(state, target, Math.max(0, now - last) / 1000)
    // Start from the last painted height, inheriting the current analytic velocity.
    state.x = viewport?.getBoundingClientRect().height ?? state.x
  }
  else {
    state = { x: advancedVisible.value ? viewport?.getBoundingClientRect().height ?? 0 : 0, v: 0 }
  }
  cancelFrame()
  const revision = ++generation
  advancedExpanded.value = !advancedExpanded.value
  if (!isMotionEnabled() || typeof requestAnimationFrame !== 'function') {
    settleAdvanced()
    return
  }
  advancedVisible.value = true
  if (viewport) {
    viewport.style.overflow = 'hidden'
    drawAdvanced()
  }
  await nextTick()
  if (revision !== generation || !advancedViewport.value || !advancedContent.value) { return }
  target = advancedExpanded.value ? naturalHeight() : 0
  advancedViewport.value.style.overflow = 'hidden'
  drawAdvanced()
  last = performance.now()
  frame = requestAnimationFrame(tickAdvanced)
}

// Stop on navigation/unmount, pagehide and preference changes (checked in each frame).
onMounted(() => window.addEventListener('pagehide', settleAdvanced))
onDeactivated(settleAdvanced)
onBeforeUnmount(() => {
  generation++
  cancelFrame()
  window.removeEventListener('pagehide', settleAdvanced)
})

// Chrome 86 supports ResizeObserver, but not CSS container queries. Use actual
// available width (sidebar/inspector included), not the browser viewport.
const columns = computed(() => {
  if (props.layout !== 'grid' || fieldsWidth.value <= 0) { return undefined }
  return fieldsWidth.value >= 760 ? 3 : fieldsWidth.value >= 480 ? 2 : 1
})

/**
 * 「列表已应用 N 项高级条件」是折叠区下方的一行正文。它出现时筛选栏需要自己补一段
 * 下边距：表格面板会把 `--mrr-embedded-filter-bottom-space` 清零（那 12px 由面板的
 * 内容内边距提供），若不补，这行字会直接压在筛选栏的下边框上。
 */
const showSummary = computed(() => Boolean(slots.advanced) && props.appliedAdvancedCount !== undefined && (props.appliedAdvancedCount > 0 || Boolean(props.advancedDirty)))
</script>

<template>
  <div
    ref="root"
    class="mrr-filter-bar"
    :class="{
      'mrr-filter-bar--narrow': narrow,
      'mrr-filter-bar--tiny': tiny,
      'mrr-filter-bar--adaptive': props.tightBelow > 0,
      'mrr-filter-bar--tight': tight,
      'mrr-filter-bar--compact': props.compact,
      'mrr-filter-bar--embedded': props.embedded,
      'mrr-filter-bar--focus-ring': props.focusRing,
      'mrr-filter-bar--labelled': props.labelled,
      'mrr-filter-bar--grid': props.layout === 'grid',
      'mrr-filter-bar--has-summary': showSummary || props.draftChanged,
    }"
  >
    <div class="mrr-filter-bar__row">
      <div ref="fields" class="mrr-filter-bar__fields" :data-grid-columns="columns">
        <slot />
      </div>
      <div v-if="slots.actions || slots.advanced || slots.business" class="mrr-filter-bar__commands">
        <div v-if="slots.actions || slots.advanced" class="mrr-filter-bar__actions">
          <slot name="actions" :width="rootWidth" />
          <el-button v-if="slots.advanced" class="mrr-filter-bar__disclosure" native-type="button" :aria-controls="advancedId" :aria-expanded="advancedExpanded" @click="toggleAdvanced">
            高级筛选<span v-if="props.advancedCount > 0">（已填写 {{ props.advancedCount }} 项）</span>
            <FaIcon :name="advancedExpanded ? 'i-lucide:chevron-up' : 'i-lucide:chevron-down'" aria-hidden="true" />
          </el-button>
        </div>
        <div v-if="slots.business" class="mrr-filter-bar__business">
          <slot name="business" />
        </div>
      </div>
    </div>
    <div v-if="slots.advanced" v-show="advancedVisible" ref="advancedViewport" class="mrr-filter-bar__advanced-viewport">
      <div :id="advancedId" ref="advancedContent" class="mrr-filter-bar__advanced" :class="{ 'is-collapsing': !advancedExpanded }" :aria-hidden="!advancedExpanded">
        <slot name="advanced" />
      </div>
    </div>
    <p v-if="showSummary || props.draftChanged" class="mrr-filter-bar__summary" role="status">
      <template v-if="showSummary">
        列表已应用 {{ props.appliedAdvancedCount }} 项高级条件<slot name="summary" /><span v-if="props.advancedDirty"> · 当前高级条件与列表结果不同</span>
      </template>
      <span v-if="props.draftChanged">筛选条件已修改，点击“查询”后生效。</span>
    </p>
  </div>
</template>

<style scoped>
.mrr-filter-bar {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  min-width: 0;
  padding: var(--mrr-space-3) var(--mrr-card-inset);
  color: var(--mrr-card-foreground);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out), box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out);
}

/* 主行：条件与命令按钮共用一条换行流。高级筛选面板不进这条流——它与主行的
 * 间距写在面板自己的内容里，收起时随高度一起被裁掉，避免末尾 12px 突然消失。 */
.mrr-filter-bar__row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3) var(--mrr-space-2);
  align-items: center;
  justify-content: flex-start;
  min-width: 0;
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .mrr-filter-bar--focus-ring:focus-within {
    border-color: color-mix(in srgb, var(--mrr-ring) 46%, var(--mrr-border));
    box-shadow: var(--mrr-shadow-xs), 0 0 0 3px color-mix(in srgb, var(--mrr-ring) 10%, transparent);
  }
}

.mrr-filter-bar--compact {
  padding: var(--mrr-space-2) var(--mrr-card-inset-compact);
  border-radius: var(--mrr-radius-md);
}

/* 给常驻滚动条留出空间，避免访问时间的秒数被截断。内嵌模式仍由面板提供留白。 */
@media (max-width: 360px) {
  .mrr-filter-bar {
    padding-inline: var(--mrr-space-2);
  }
}

.mrr-filter-bar.mrr-filter-bar--embedded {
  padding: 0 0 var(--mrr-embedded-filter-bottom-space, var(--mrr-space-3));
  background: transparent;
  border: 0;
  border-bottom: var(--mrr-embedded-filter-divider-width, 1px) solid var(--mrr-shell-divider);
  border-radius: 0;
  box-shadow: none;
}

/* Shared semantic field widths. Native controls still own height, colors and focus. */
.mrr-filter-bar__fields,
.mrr-filter-bar__advanced {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-3) var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: 100%;
}

/* On wide/medium containers, individual fields and the query pair share one
 * wrapping flow. This avoids stranding the query pair on a third row. */
.mrr-filter-bar:not(.mrr-filter-bar--narrow):not(.mrr-filter-bar--grid) .mrr-filter-bar__fields {
  display: contents;
}

.mrr-filter-bar__fields > :deep(*),
.mrr-filter-bar__advanced > :deep(*) {
  flex: 0 1 144px;
  width: 144px;
  min-width: 0;
  max-width: 100%;
  margin: 0;
}

.mrr-filter-bar :deep(.mrr-filter-field--code) {
  flex: 0 1 160px;
  width: 160px;
}

.mrr-filter-bar :deep(.mrr-filter-field--keyword) {
  flex: 1 1 280px;
  width: 280px;
  max-width: 360px;
}

/* 空框不为隐藏的清除按钮保留宽度。输入后交回 Element Plus，保留其他后缀。 */
.mrr-filter-bar :deep(.el-input__inner:placeholder-shown + .el-input__suffix .el-input__clear) {
  display: none;
}

.mrr-filter-bar :deep(.mrr-filter-field--range) {
  flex: 1 1 300px;
  width: 300px;
  max-width: 360px;
}

.mrr-filter-bar :deep(.mrr-filter-field--datetime) {
  flex: 1 1 380px;
  width: 380px;
  max-width: 100%;
}

/* Form-item labels have their own width; don't steal from usable input space. */
.mrr-filter-bar:not(.mrr-filter-bar--narrow) :deep(.el-form-item:not(.mrr-filter-field--keyword):not(.mrr-filter-field--range):not(.mrr-filter-field--datetime)) {
  flex-basis: 200px;
  width: 200px;
}

.mrr-filter-bar :deep(.el-form-item.mrr-filter-field--datetime) {
  flex-basis: 420px;
  width: 420px;
}

/* 请求检索和用户筛选配合时间范围。1280px 起给请求格式多留 20px，
 * 三个字段总基准仍为 656px，保留查询、重置和高级筛选在同一行。 */
@media (min-width: 1280px) {
  .mrr-filter-bar :deep(.el-form-item.mrr-filter-field--request) {
    flex-basis: 168px;
    width: 168px;
  }

  .mrr-filter-bar :deep(.el-form-item.mrr-filter-field--username) {
    flex-basis: 128px;
    width: 128px;
  }

  .mrr-filter-bar :deep(.el-form-item.mrr-filter-field--datetime) {
    flex: 2 1 360px;
    width: 360px;
    max-width: 460px;
  }
}

.mrr-filter-bar__summary {
  width: 100%;
  margin: var(--mrr-space-3) 0 0;
  font-size: var(--mrr-font-size-xs);
  line-height: var(--mrr-line-height-label);
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

/*
 * 这行摘要出现时，筛选栏自己补回一段下边距。表格面板会把
 * `--mrr-embedded-filter-bottom-space` 归零（那 12px 由面板的内容内边距提供），
 * 不补的话摘要会直接压在筛选栏的下边框上，读起来像被裁掉了半行。
 * 非 embedded 的筛选栏本来就有 12px padding-bottom，这里不再叠加。
 */
.mrr-filter-bar--has-summary.mrr-filter-bar--embedded {
  --mrr-embedded-filter-bottom-space: var(--mrr-space-3);
}

.mrr-filter-bar :deep(.mrr-filter-field--option) {
  flex: 0 1 auto;
  width: auto;
}

.mrr-filter-bar :deep(.mrr-filter-field > .el-input),
.mrr-filter-bar :deep(.mrr-filter-field > .el-select),
.mrr-filter-bar :deep(.el-form-item__content > .el-input),
.mrr-filter-bar :deep(.el-form-item__content > .el-select),
.mrr-filter-bar :deep(.el-form-item__content > .el-date-editor),
.mrr-filter-bar :deep(.el-form-item__content > .el-input-number) {
  width: 100%;
  min-width: 0;
}

.mrr-filter-bar :deep(.mrr-filter-prefix) {
  flex: none;
  font-size: var(--mrr-font-size-xs);
  font-weight: var(--mrr-font-weight-label);
  color: var(--mrr-muted-foreground);
  white-space: nowrap;
}

/* 日期框使用文字前缀代替日历图标，保留完整日期及清除按钮。 */
.mrr-filter-bar :deep(.mrr-filter-field--range .el-range__icon) {
  display: none;
}

.mrr-filter-bar :deep(.mrr-filter-field--range .mrr-filter-prefix) {
  order: -1;
  margin-right: var(--mrr-space-1);
}

.mrr-filter-bar :deep(.el-range-editor .el-range-input) {
  flex: 1 1 0;
}

.mrr-filter-bar :deep(.el-range-editor .el-range-separator) {
  flex: none;
  width: var(--mrr-space-4);
  padding: 0;
}

.mrr-filter-bar--tiny :deep(.el-range-editor) {
  padding-inline: var(--mrr-space-1);
}

/* 访问时间精确到秒。小容器已选中区间时分两行显示，空值沿用原有单行高度。 */
.mrr-filter-bar--narrow :deep(.has-time-range.el-range-editor) {
  display: grid;
  grid-template-rows: repeat(2, var(--mrr-input-height));
  grid-template-columns: var(--mrr-space-4) minmax(0, 1fr) var(--mrr-space-4);
  grid-auto-flow: column;
  height: auto;
  padding: 0 var(--mrr-space-1);
}

.mrr-filter-bar--narrow :deep(.has-time-range .el-range-input) {
  grid-column: 2;
  width: 100%;
}

.mrr-filter-bar--narrow :deep(.has-time-range .el-range__close-icon) {
  grid-row: 1 / -1;
  grid-column: 3;
}

.mrr-filter-bar :deep(.el-form-item) {
  display: flex;
  flex-direction: row;
  align-items: center;
  margin: 0;
}

.mrr-filter-bar :deep(.el-form-item__content) {
  min-width: 0;
}

/* 表单的顶部标签在这里改为行内排列，不保留上下两行之间的空隙。 */
.mrr-filter-bar :deep(.el-form-item__label) {
  flex: none;
  height: auto;
  padding: 0 var(--mrr-space-2) 0 0;
  margin-bottom: 0;
  font-size: var(--mrr-font-size-xs);
  font-weight: var(--mrr-font-weight-label);
  line-height: var(--mrr-line-height-label);
  color: var(--mrr-muted-foreground);
}

/*
 * 条件与命令是两种语境，但「命令」本身是一个整体：查询、重置、高级筛选与行尾的
 * 业务按钮（已选 N 条、批量下载）不该互相拆散。
 *
 * 这里原先是 display: contents，两个命令组各自成为主行的独立 flex 项，于是空间不足
 * 时只有业务组一个人掉到第二行、左半行留空——看起来像界面丢了一块。改成一个能撑满
 * 剩余宽度的整体后：主行放得下时业务组仍贴行尾（与改前完全一致），放不下时整组落到
 * 第二行，查询在左、业务在右，两排都有意义。
 *
 * flex-wrap: nowrap 是关键——组内一旦允许换行，「已选 N 条」与按钮就会被拆到两行。
 */
.mrr-filter-bar__commands {
  display: flex;
  flex: 1 1 auto;
  flex-wrap: nowrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.mrr-filter-bar__actions,
.mrr-filter-bar__business {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: 100%;
}

.mrr-filter-bar__actions :deep(.el-button),
.mrr-filter-bar__business :deep(.el-button) {
  box-sizing: border-box;
  flex: none;
  min-width: 72px;
  height: var(--mrr-control-height);
  min-height: var(--mrr-control-height);
  padding: 0 var(--mrr-button-padding-x);
  margin: 0;
  font-size: var(--mrr-button-font-size);
  font-weight: 500;
  line-height: 1;
  border-radius: var(--mrr-control-radius);
}

.mrr-filter-bar__business {
  margin-inline-start: auto;
}

/* 按页面指定的临界宽度切换密度，其他页面保留默认规格。 */
.mrr-filter-bar--adaptive .mrr-filter-bar__commands {
  --mrr-button-padding-x: var(--mrr-space-2);
}

.mrr-filter-bar--adaptive:not(.mrr-filter-bar--narrow) .mrr-filter-bar__fields {
  --mrr-field-padding-x: var(--mrr-field-icon-gap);
}

.mrr-filter-bar--adaptive:not(.mrr-filter-bar--narrow) :deep(.mrr-filter-field--keyword) {
  max-width: 192px;
}

/* 仅缩小主行留白。保留图标、文字和控件高度，放不下时命令仍整组换行。 */
.mrr-filter-bar--tight .mrr-filter-bar__row,
.mrr-filter-bar--tight .mrr-filter-bar__commands,
.mrr-filter-bar--tight .mrr-filter-bar__actions,
.mrr-filter-bar--tight .mrr-filter-bar__business {
  column-gap: var(--mrr-space-1);
}

.mrr-filter-bar--adaptive.mrr-filter-bar--tight .mrr-filter-bar__fields {
  --mrr-field-padding-x: var(--mrr-space-1);
}

.mrr-filter-bar--tight .mrr-filter-bar__commands {
  --mrr-button-padding-x: var(--mrr-field-icon-gap);
  --mrr-button-icon-gap: var(--mrr-space-1);
}

.mrr-filter-bar--tight .mrr-filter-bar__actions :deep(.el-button) {
  min-width: 0;
}

/* Toolbar primary actions use readable semantic ink, not the saturated fill.
 * Keep native focus and disabled states; do not recolor dialog confirmations. */
.mrr-filter-bar__business :deep(.el-button--primary.is-plain:not(.is-disabled)) {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-button-outline-bg);
  border-color: var(--mrr-border);
  box-shadow: var(--mrr-shadow-xs);
}

.mrr-filter-bar__business :deep(.el-button--primary.is-plain:not(.is-disabled):hover) {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-tone-primary-soft);
  border-color: var(--mrr-tone-primary-border);
}

/*
 * 展开/收起的间距写成面板子元素自己的 margin-top，属于被裁剪的内容：viewport 自身
 * 没有 padding，高度可以一路归零，折叠态对布局的贡献严格为 0，切 display:none 时不会跳动。
 */
.mrr-filter-bar__advanced-viewport {
  width: 100%;
  min-width: 0;
  max-width: 100%;
}

.mrr-filter-bar__advanced.is-collapsing {
  visibility: hidden;
}

/*
 * 展开区与主行之间只留间距，不画分隔线：这一块仍是同一张筛选卡里的第二排字段，
 * 一条横线会把它切成一独立区块，视觉上比它承载的信息更重。
 *
 * 间距只取一个 space-3（12px）：上（到主行）与下（到卡片边界，animation 之外的
 * 内边距也是 12px）相等，也与主行字段自己折行时的 row-gap 相同。此前这里是
 * margin 12 + padding 12 = 24，比下方宽出一倍，看着像两组不属于同一张卡的字段。
 */
.mrr-filter-bar__advanced {
  margin-top: var(--mrr-space-3);
}

/* Labelled inline fields and their actions share the input baseline, not
 * the center of the label+input stack. Grid mode keeps its own alignment. */
.mrr-filter-bar--labelled:not(.mrr-filter-bar--grid):not(.mrr-filter-bar--narrow) .mrr-filter-bar__row {
  align-items: flex-end;
}

/* Explicit grid stays available for schema-driven or complex labelled fields. */
.mrr-filter-bar--labelled :deep(.mrr-filter-field) {
  display: grid;
  gap: var(--mrr-space-1);
  min-width: 0;
}

.mrr-filter-bar--labelled :deep(.mrr-filter-field > label),
.mrr-filter-bar--labelled :deep(.mrr-filter-field__label) {
  font-size: var(--mrr-font-size-xs);
  font-weight: var(--mrr-font-weight-label);
  line-height: var(--mrr-line-height-label);
  color: var(--mrr-card-foreground);
}

.mrr-filter-bar--grid .mrr-filter-bar__fields {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--mrr-space-3) var(--mrr-space-4);
  align-items: end;
  width: 100%;
}

.mrr-filter-bar--grid .mrr-filter-bar__fields > :deep(*) {
  width: 100%;
  max-width: 100%;
}

.mrr-filter-bar--grid .mrr-filter-bar__fields[data-grid-columns="2"] {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.mrr-filter-bar--grid .mrr-filter-bar__fields[data-grid-columns="1"] {
  grid-template-columns: minmax(0, 1fr);
}

.mrr-filter-bar--grid .mrr-filter-bar__actions {
  justify-content: flex-end;
}

.mrr-filter-bar--narrow .mrr-filter-bar__row {
  flex-direction: column;
  align-items: stretch;
}

.mrr-filter-bar--narrow:not(.mrr-filter-bar--grid) .mrr-filter-bar__fields,
.mrr-filter-bar--narrow .mrr-filter-bar__advanced {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  width: 100%;
}

.mrr-filter-bar--tiny:not(.mrr-filter-bar--grid) .mrr-filter-bar__fields,
.mrr-filter-bar--tiny .mrr-filter-bar__advanced {
  grid-template-columns: minmax(0, 1fr);
}

.mrr-filter-bar--narrow .mrr-filter-bar__fields > :deep(*),
.mrr-filter-bar--narrow .mrr-filter-bar__advanced > :deep(*) {
  width: 100%;
  max-width: 100%;
}

/* 单列对齐主筛选和高级筛选，为「客户端 IP」等中英文标签保留相同的起始列宽。 */
.mrr-filter-bar--narrow :deep(.el-form-item__label) {
  justify-content: flex-start;
  min-width: calc(4.5em + var(--mrr-space-2));
}

.mrr-filter-bar--narrow .mrr-filter-bar__advanced > :deep(.el-form-item),
.mrr-filter-bar--narrow .mrr-filter-bar__fields > :deep(.el-form-item) {
  width: 100%;
}

.mrr-filter-bar--narrow :deep(.mrr-filter-field--keyword),
.mrr-filter-bar--narrow :deep(.mrr-filter-field--range),
.mrr-filter-bar--narrow :deep(.mrr-filter-field--datetime),
.mrr-filter-bar--narrow :deep(.mrr-filter-field--option),
.mrr-filter-bar--narrow :deep(.el-form-item) {
  grid-column: 1 / -1;
}

.mrr-filter-bar--narrow .mrr-filter-bar__commands,
.mrr-filter-bar--grid .mrr-filter-bar__commands {
  /* 纵向/网格布局里主行不再是「条件 + 命令」的换行流，这里不让命令组抢剩余高度。 */
  display: flex;
  flex: none;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: flex-end;
  width: 100%;
  min-width: 0;
}

.mrr-filter-bar--narrow .mrr-filter-bar__actions,
.mrr-filter-bar--narrow .mrr-filter-bar__business {
  justify-content: flex-end;
}

/*
 * Chrome 86 回退：焦点态必须保留焦点环——这里原本只有一条含 color-mix 的 box-shadow，
 * 失效后连卡片自身的阴影都会一起消失，聚焦与失焦完全无从分辨。
 * （控件底色的回退已随全局令牌移至 browser-compatibility.css。）
 */
@supports not (color: color-mix(in srgb, #000 50%, #fff)) {
  .mrr-filter-bar--focus-ring:focus-within {
    border-color: var(--mrr-primary);
    box-shadow: var(--mrr-shadow-xs), var(--mrr-focus-ring);
  }
}
</style>
