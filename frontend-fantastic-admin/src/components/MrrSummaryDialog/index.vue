<script setup lang="ts">
import { ChartColumn } from 'lucide-vue-next'
import MrrDialog from '@/components/MrrDialog/index.vue'

defineProps<{
  title: string
  description: string
  busy?: boolean
  message?: string
}>()

const open = ref(false)
const trigger = ref<HTMLButtonElement>()
const pageActive = ref(true)
defineExpose({ trigger })

onDeactivated(() => {
  pageActive.value = false
  open.value = false
})
onActivated(() => { pageActive.value = true })

function restoreFocus() {
  // 等待弹窗焦点锁释放后，再恢复键盘位置。
  requestAnimationFrame(() => {
    if (pageActive.value && !open.value && trigger.value?.isConnected) {
      trigger.value.focus({ preventScroll: true })
    }
  })
}
</script>

<template>
  <button
    ref="trigger"
    type="button"
    class="mrr-summary-trigger"
    aria-haspopup="dialog"
    :aria-label="`查看${title}`"
    :aria-expanded="open"
    @click="open = true"
  >
    <ChartColumn :size="18" aria-hidden="true" />
    <span aria-hidden="true">查看{{ title }}</span>
  </button>
  <MrrDialog
    v-model="open"
    :title="title"
    :description="description"
    width="720px"
    :footer="false"
    @closed="restoreFocus"
  >
    <div class="mrr-summary-content" :aria-busy="busy">
      <p v-if="busy || message" role="status">
        {{ busy ? '正在更新数据…' : message }}
      </p>
      <div class="mrr-metric-grid mrr-summary-cards">
        <slot />
      </div>
      <p v-if="$slots.note" class="mrr-summary-note">
        <slot name="note" />
      </p>
    </div>
  </MrrDialog>
</template>

<style scoped>
.mrr-summary-trigger {
  position: relative;
  display: inline-grid;
  flex: none;
  place-items: center;
  width: 32px;
  height: 32px;
  padding: 0;
  color: var(--mrr-tone-primary-ink);
  cursor: pointer;
  background: var(--mrr-tone-primary-soft);
  border: 1px solid transparent;
  border-radius: var(--mrr-radius-md);
}

.mrr-summary-trigger:hover {
  border-color: currentcolor;
}

.mrr-summary-trigger:focus-visible {
  outline: 2px solid var(--mrr-primary);
  outline-offset: 2px;
}

.mrr-summary-trigger span {
  position: absolute;
  top: calc(100% + 6px);
  left: 50%;
  z-index: 5;
  display: none;
  width: max-content;
  padding: 4px 8px;
  font-size: 12px;
  color: var(--mrr-card);
  pointer-events: none;
  background: var(--mrr-card-foreground);
  border-radius: var(--mrr-radius-sm);
  transform: translateX(-50%);
}

.mrr-summary-trigger[aria-expanded="false"]:hover span,
.mrr-summary-trigger[aria-expanded="false"]:focus-visible span {
  display: block;
}

.mrr-summary-cards {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.mrr-summary-content p {
  margin: 0 0 var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.mrr-summary-content .mrr-summary-note {
  padding-top: var(--mrr-space-3);
  margin: var(--mrr-space-4) 0 0;
  border-top: 1px solid var(--mrr-border);
}

@media (max-width: 600px) {
  .mrr-summary-cards {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--mrr-space-2);
  }

  .mrr-summary-cards :deep(.mrr-metric-card),
  .mrr-summary-cards :deep(.mrr-metric-card .el-card__body) {
    min-height: 0;
  }

  .mrr-summary-cards :deep(.mrr-metric-card .el-card__body) {
    grid-template-columns: 36px minmax(0, 1fr);
    padding-block: var(--mrr-space-2);
  }

  .mrr-summary-cards :deep(.mrr-metric-card__icon) {
    width: 36px;
    height: 36px;
    font-size: 20px;
  }
}
</style>
