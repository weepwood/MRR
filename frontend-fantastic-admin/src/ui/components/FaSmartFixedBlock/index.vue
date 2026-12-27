<script setup lang="ts">
defineOptions({
  name: 'FaSmartFixedBlock',
})

defineProps<{
  position: 'top' | 'bottom'
}>()
</script>

<template>
  <div class="smart-fixed-block" :class="{ [`${position}`]: position }">
    <slot />
  </div>
</template>

<style scoped>
.smart-fixed-block {
  position: fixed;
  right: 0;
  left: 50%;
  z-index: var(--mrr-z-sticky);
  width: calc(100% - var(--g-main-sidebar-actual-width) - var(--g-sub-sidebar-actual-width));
  padding-right: var(--scrollbar-width, 0);
  transform: translateX(-50%) translateX(calc(var(--g-main-sidebar-actual-width) / 2)) translateX(calc(var(--g-sub-sidebar-actual-width) / 2));

  /* 与侧栏收起/展开（layouts/index.vue，move 档）同节奏，否则顶栏宽度会比侧栏慢半拍。 */
  transition:
    width var(--mrr-motion-move) var(--mrr-ease-switch),
    max-width var(--mrr-motion-move) var(--mrr-ease-switch),
    transform var(--mrr-motion-move) var(--mrr-ease-switch),
    top var(--mrr-motion-move) var(--mrr-ease-out);

  &.top {
    top: var(--g-header-actual-height);
  }

  &.bottom {
    bottom: 0;
  }

  [data-mode="mobile"] & {
    width: 100% !important;
    transform: translateX(-50%) !important;
  }
}
</style>
