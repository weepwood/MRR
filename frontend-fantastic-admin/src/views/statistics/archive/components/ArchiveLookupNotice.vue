<script setup lang="ts">
import { CircleAlert, Clock3, Undo2 } from 'lucide-vue-next'

defineProps<{ pending: boolean, changed: boolean }>()
defineEmits<{ restore: [] }>()
</script>

<template>
  <div v-if="pending || changed" class="archive-lookup-notice" :class="{ 'is-pending': pending }">
    <component :is="pending ? Clock3 : CircleAlert" :size="16" aria-hidden="true" />
    <span role="status">{{ pending ? '正在核对病案，完成后可选页和导出' : '仍显示上次结果，请重新查询' }}</span>
    <button v-if="!pending" type="button" class="restore-lookup" @click="$emit('restore')">
      <Undo2 :size="14" aria-hidden="true" />恢复条件
    </button>
  </div>
</template>

<style scoped>
.archive-lookup-notice {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  grid-column: 1 / -1;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  padding: var(--mrr-space-1) var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-tone-warning-ink);
  background: var(--mrr-tone-warning-soft);
  border: 1px solid var(--mrr-tone-warning-border);
  border-radius: var(--mrr-radius-md);
}

.archive-lookup-notice.is-pending {
  grid-template-columns: auto minmax(0, 1fr);
  min-height: var(--mrr-control-height);
  color: var(--mrr-tone-info-ink);
  background: var(--mrr-tone-info-soft);
  border-color: var(--mrr-tone-info-border);
}

.restore-lookup {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
  min-height: var(--mrr-space-6);
  padding: 0 var(--mrr-space-1);
  font-weight: 600;
  color: inherit;
  white-space: nowrap;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-tone-warning-border);
  border-radius: var(--mrr-radius-sm);
}

.restore-lookup:hover {
  border-color: currentcolor;
}

.restore-lookup:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}
</style>
