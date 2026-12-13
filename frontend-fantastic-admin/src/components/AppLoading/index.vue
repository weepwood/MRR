<script setup lang="ts">
defineOptions({ name: 'AppLoading' })

withDefaults(defineProps<{
  type?: 'table' | 'card' | 'stats' | 'text'
  rows?: number
  cols?: number
}>(), {
  type: 'table',
  rows: 5,
  cols: 4,
})
</script>

<template>
  <div
    class="app-loading mrr-fade-enter"
    role="status"
    aria-live="polite"
    aria-busy="true"
    aria-label="内容加载中"
  >
    <div v-if="type === 'table'" class="skeleton-table" aria-hidden="true">
      <!-- 表头单独一行、颜色更浅，骨架的轮廓与真实表格一致，结果到达时不跳版。 -->
      <div class="skeleton-head">
        <div v-for="j in cols" :key="j" class="skeleton-cell" />
      </div>
      <div v-for="i in rows" :key="i" class="skeleton-row" :style="{ '--skeleton-index': i - 1 }">
        <div v-for="j in cols" :key="j" class="skeleton-cell" />
      </div>
    </div>
    <template v-else-if="type === 'card'">
      <div class="skeleton-cards" aria-hidden="true">
        <div v-for="i in cols" :key="i" class="skeleton-card" :style="{ '--skeleton-index': i - 1 }">
          <div class="skeleton-card-img" />
          <div class="skeleton-card-line skeleton-card-line--short" />
          <div class="skeleton-card-line" />
        </div>
      </div>
    </template>
    <div v-else-if="type === 'text'" class="skeleton-text" aria-hidden="true">
      <div v-for="i in rows + 1" :key="i" class="skeleton-text-line" />
    </div>
    <template v-else-if="type === 'stats'">
      <div class="skeleton-stats" aria-hidden="true">
        <div v-for="i in cols" :key="i" class="skeleton-stat" :style="{ '--skeleton-index': i - 1 }">
          <div class="skeleton-stat-label" />
          <div class="skeleton-stat-value" />
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
/*
 * 骨架只用令牌：间距 --mrr-space-*、圆角跟随全局圆角滑块（--mrr-radius-sm），
 * 扫光底色采用 MRR 中性表面与 Element Plus 中性填充。
 * 行 / 卡依次淡入（stagger，最多 6 档），关闭动效时由 motion.css 统一清零。
 */
.app-loading {
  --skeleton-base: var(--mrr-muted);
  --skeleton-highlight: var(--el-fill-color);
  --skeleton-shimmer: linear-gradient(90deg, var(--skeleton-base) 25%, var(--skeleton-highlight) 50%, var(--skeleton-base) 75%);

  width: 100%;
  min-width: 0;
}

.skeleton-cell,
.skeleton-card-img,
.skeleton-card-line,
.skeleton-stat-label,
.skeleton-stat-value,
.skeleton-text-line {
  background: var(--skeleton-shimmer);
  background-size: 200% 100%;
  border-radius: var(--mrr-radius-sm);
  animation: shimmer var(--mrr-motion-loop-soft) linear infinite;
}

/* Match the final table silhouette; quiet panels override this inherited
 * contract rather than adding a separate loading component. */
.skeleton-table {
  overflow: hidden;
  border-radius: var(--mrr-panel-table-radius, var(--mrr-radius-md));
}

.skeleton-head,
.skeleton-row {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
}

.skeleton-head {
  box-sizing: border-box;
  height: var(--mrr-panel-table-header-height, var(--mrr-table-header-height));
  padding-inline: var(--mrr-panel-table-cell-inset, var(--mrr-space-3));
  background: var(--mrr-panel-table-header-bg, var(--mrr-section-heading-bg));
  border-top: var(--mrr-panel-table-header-border, 0) solid var(--mrr-shell-divider);
}

.skeleton-head .skeleton-cell {
  height: 10px;
  opacity: 0.7;
}

.skeleton-row {
  box-sizing: border-box;
  height: var(--mrr-panel-table-row-height, var(--mrr-table-row-height));
  padding-inline: var(--mrr-panel-table-cell-inset, var(--mrr-space-3));
  border-bottom: 1px solid var(--mrr-shell-divider);
}

.skeleton-row,
.skeleton-card,
.skeleton-stat {
  animation: mrr-content-enter var(--mrr-motion-move) var(--mrr-ease-out) backwards;
  animation-delay: calc(var(--mrr-motion-stagger) * min(var(--skeleton-index, 0), 6));
}

.skeleton-cell {
  flex: 1 1 0;
  min-width: 0;
  height: 12px;
}

/* 列宽与行长轻微错落，读起来像文字而不是一张网格。 */
.skeleton-head .skeleton-cell:first-child,
.skeleton-row .skeleton-cell:first-child {
  flex-grow: 1.4;
}

.skeleton-row:nth-child(3n) .skeleton-cell:last-child {
  flex-grow: 0.55;
}

.skeleton-row:nth-child(3n + 1) .skeleton-cell:nth-child(2) {
  flex-grow: 0.75;
}

.skeleton-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 240px), 1fr));
  gap: var(--mrr-space-4);
}

.skeleton-card {
  padding: var(--mrr-space-4);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--mrr-radius-card);
}

.skeleton-card-img {
  height: 120px;
  margin-bottom: var(--mrr-space-3);
  border-radius: var(--mrr-radius-md);
}

.skeleton-card-line {
  height: 14px;
  margin-bottom: var(--mrr-space-2);
}

.skeleton-card-line--short {
  width: 60%;
}

.skeleton-stats {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 180px), 1fr));
  gap: var(--mrr-space-4);
}

.skeleton-stat {
  padding: var(--mrr-space-4);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--mrr-radius-card);
}

.skeleton-stat-label {
  width: 50%;
  height: 12px;
  margin-bottom: var(--mrr-space-2);
}

.skeleton-stat-value {
  width: 70%;
  height: 24px;
}

/* The native paragraph skeleton rendered a lead line plus rows, each
 * with a 16px height and 16px preceding gap. Preserve that silhouette. */
.skeleton-text {
  display: grid;
  gap: var(--mrr-space-4);
  padding-top: var(--mrr-space-4);
}

.skeleton-text-line {
  height: 16px;
}

.skeleton-text-line:first-child {
  width: 33%;
}

.skeleton-text-line:last-child {
  width: 61%;
}

@keyframes shimmer {
  0% { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}
</style>
